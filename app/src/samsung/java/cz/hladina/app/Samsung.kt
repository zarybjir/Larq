package cz.hladina.app

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.error.ErrorCode
import com.samsung.android.sdk.health.data.error.HealthDataException
import com.samsung.android.sdk.health.data.error.ResolvablePlatformException
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.InstantTimeFilter
import com.samsung.android.sdk.health.data.request.LocalTimeFilter
import com.samsung.android.sdk.health.data.request.LocalTimeGroup
import com.samsung.android.sdk.health.data.request.LocalTimeGroupUnit
import com.samsung.android.sdk.health.data.response.AsyncSingleFuture
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Čtení kroků a cvičení přímo ze Samsung Health přes Samsung Health Data SDK, včetně údajů, které tam poslaly hodinky. Jen čte.
 * Bez partnerství se Samsungem odpovídá jen při zapnutém vývojářském režimu Samsung Health (Developer Mode for Data Read).
 * SDK zjišťuje povolení jen asynchronně, poslední známý stav se proto ukládá. Druhá verze bez SDK je v app/src/bezsamsung.
 */
object Samsung {
    private const val APP = "com.sec.android.app.shealth"
    private const val WAIT = 15_000L
    private val STEPS = Permission.of(DataTypes.STEPS, AccessType.READ)
    private val MOVES = Permission.of(DataTypes.EXERCISE, AccessType.READ)
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("samsung", Context.MODE_PRIVATE)
    private fun store(ctx: Context) = HealthDataService.getStore(ctx.applicationContext)
    private fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(APP, 0) }.isSuccess
    private fun keep(ctx: Context, granted: Set<Permission>) = prefs(ctx).edit().putBoolean("steps", STEPS in granted).putBoolean("moves", MOVES in granted).apply()

    fun steps(ctx: Context) = prefs(ctx).getBoolean("steps", false)
    fun moves(ctx: Context) = prefs(ctx).getBoolean("moves", false)

    /** state: missing = Samsung Health v telefonu není, ask = nepřipojeno, on = lze číst kroky nebo cvičení. */
    fun info(ctx: Context) = JSONObject().put("state", if (!installed(ctx)) "missing" else if (steps(ctx) || moves(ctx)) "on" else "ask").put("steps", steps(ctx)).put("moves", moves(ctx))

    fun disconnect(ctx: Context) = keep(ctx, emptySet())

    /** Vyžádá povolení v okně Samsung Health. done dostane text chyby, nebo null. */
    fun connect(activity: Activity, done: (String?) -> Unit) = ask({ store(activity).requestPermissionsAsync(setOf(STEPS, MOVES), activity) }, 0) { r ->
        r.onSuccess { keep(activity, it); done(if (it.isEmpty()) "Čtení ze Samsung Health není povolené." else null) }
            .onFailure { e ->
                if (e is ResolvablePlatformException && e.hasResolution) runCatching { e.resolve(activity) }
                done(text(e))
            }
    }

    /** Denní součty včetně dneška, klíč RRRR-MM-DD. Samsung Health v nich telefon a hodinky slučuje sám. */
    fun readSteps(ctx: Context, days: Int, done: (Map<String, Long>, Throwable?) -> Unit) {
        val end = LocalDate.now().plusDays(1)
        val range = LocalTimeFilter.of(end.minusDays(days.toLong()).atStartOfDay(), end.atStartOfDay())
        fun page(token: String?, out: Map<String, Long>) {
            val request = DataType.StepsType.TOTAL.requestBuilder.setLocalTimeFilterWithGroup(range, LocalTimeGroup.of(LocalTimeGroupUnit.DAILY, 1)).apply { if (token != null) setPageToken(token) }.build()
            ask({ store(ctx).aggregateDataAsync(request) }) { r ->
                r.onFailure { fail(ctx, it) { e -> done(emptyMap(), e) } }.onSuccess { found ->
                    val all = out + found.dataList.mapNotNull { x -> x.value?.let { x.startTime.atZone(ZoneId.systemDefault()).toLocalDate().toString() to it } }
                    val next = found.pageToken
                    if (next.isNullOrEmpty() || next == token) done(all, null) else page(next, all)
                }
            }
        }
        page(null, emptyMap())
    }

    /** Cvičení od času from ve stejném tvaru jako [Steps.exercises], type je název druhu ze Samsung Health. */
    fun readMoves(ctx: Context, from: Instant, done: (JSONArray, Throwable?) -> Unit) {
        val range = InstantTimeFilter.of(from, Instant.now())
        val list = JSONArray()
        fun page(token: String?) {
            val request = DataTypes.EXERCISE.readDataRequestBuilder.setInstantTimeFilter(range).apply { if (token != null) setPageToken(token) }.build()
            ask({ store(ctx).readDataAsync(request) }) { r ->
                r.onFailure { fail(ctx, it) { e -> done(JSONArray(), e) } }.onSuccess { found ->
                    for (x in found.dataList) {
                        val end = x.endTime ?: continue
                        list.put(JSONObject().put("id", x.uid.replace(Regex("[^\\w-]"), "_").take(64)).put("app", "samsung-sdk").put("ts", x.startTime.toEpochMilli()).put("end", end.toEpochMilli())
                            .put("type", x.getValue(DataType.ExerciseType.EXERCISE_TYPE)?.name ?: "OTHER"))
                    }
                    val next = found.pageToken
                    if (next.isNullOrEmpty() || next == token || list.length() >= 5000) done(list, null) else page(next)
                }
            }
        }
        page(null)
    }

    /** Odpověď přijde na hlavním vlákně právě jednou, i když Samsung Health mlčí. wait 0 = bez omezení, čeká se na uživatele. */
    private fun <T> ask(call: () -> AsyncSingleFuture<T>, wait: Long = WAIT, done: (Result<T>) -> Unit) {
        var answered = false
        lateinit var late: Runnable
        fun got(r: Result<T>) {
            if (answered) return
            answered = true
            main.removeCallbacks(late)
            done(r)
        }
        late = Runnable { got(Result.failure(IllegalStateException("Samsung Health neodpovídá."))) }
        if (wait > 0) main.postDelayed(late, wait)
        runCatching { call().setCallback(Looper.getMainLooper(), { got(Result.success(it)) }, { got(Result.failure(it)) }) }.onFailure { got(Result.failure(it)) }
    }

    /** Odebrané povolení se projeví ve stavu zdroje, aby šlo znovu požádat. */
    private fun fail(ctx: Context, e: Throwable, done: (Throwable) -> Unit) {
        val told = IllegalStateException(text(e), e)
        if ((e as? HealthDataException)?.errorCode != ErrorCode.ERR_NO_USER_PERMISSION) return done(told)
        ask({ store(ctx).getGrantedPermissionsAsync(setOf(STEPS, MOVES)) }) { r -> keep(ctx, r.getOrDefault(emptySet())); done(told) }
    }

    private fun text(e: Throwable): String {
        val code = (e as? HealthDataException)?.errorCode ?: return e.message ?: e.javaClass.simpleName
        return when (code) {
            ErrorCode.ERR_ACCESS_CONTROL, ErrorCode.ERR_INVALID_CALLER -> "Samsung Health čtení odmítl. V jeho nastavení je potřeba zapnout vývojářský režim pro čtení dat."
            ErrorCode.ERR_NO_USER_PERMISSION -> "Povolení ke čtení ze Samsung Health chybí."
            ErrorCode.ERR_PLATFORM_NOT_INSTALLED -> "Samsung Health v telefonu není."
            ErrorCode.ERR_OLD_VERSION_PLATFORM -> "Samsung Health je potřeba aktualizovat."
            ErrorCode.ERR_PLATFORM_DISABLED -> "Samsung Health je v telefonu vypnutý."
            ErrorCode.ERR_PLATFORM_NOT_INITIALIZED -> "Samsung Health je potřeba otevřít a dokončit úvodní nastavení."
            else -> "Samsung Health vrátil chybu."
        } + " (kód $code${e.message?.let { ": $it" } ?: ""})"
    }
}
