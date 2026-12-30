package cz.hladina.app

import android.annotation.TargetApi
import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.AggregateRecordsGroupedByPeriodResponse
import android.health.connect.AggregateRecordsRequest
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.LocalTimeRangeFilter
import android.health.connect.ReadRecordsRequestUsingFilters
import android.health.connect.ReadRecordsResponse
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.StepsRecord
import android.os.Build
import android.os.OutcomeReceiver
import android.os.ext.SdkExtensions
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId

/**
 * Denní součty kroků ze tří zdrojů: senzor telefonu ([Counter]), Samsung Health ([Samsung], jen v osobním sestavení) a Health Connect, který je součástí Androidu 14 a novějšího
 * a obsahuje kroky z jiných aplikací a hodinek. Z Health Connect aplikace jen čte. Zdroje počítají tutéž chůzi, pro každý den proto platí vyšší číslo.
 */
object Steps {
    const val PERMISSION = "android.permission.health.READ_STEPS"
    /** Čtení se zavřenou aplikací kvůli widgetu. Má ho Android 15 a novější, čtrnáctka jen po aktualizaci systému. */
    const val BACKGROUND = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    /** Aktivity z hodinek a jiných aplikací. */
    const val EXERCISE = "android.permission.health.READ_EXERCISE"

    /** Alespoň jeden zdroj funguje = on, žádný není možný = none, jinak ask. */
    fun state(ctx: Context): String {
        val phone = Counter.state(ctx)
        val health = health(ctx)
        return if (phone == "on" || health == "on" || Samsung.steps(ctx)) "on" else if (phone == "none" && health == "none" && !BuildConfig.SAMSUNG) "none" else "ask"
    }

    /** Kroky lze číst i se zavřenou aplikací. */
    fun live(ctx: Context) = Counter.state(ctx) == "on" || Samsung.steps(ctx) || health(ctx) == "on" && background(ctx) == "on"

    /** Stav zdrojů pro stránku. */
    fun info(ctx: Context) = JSONObject().put("phone", Counter.state(ctx)).put("health", health(ctx)).put("always", background(ctx)).put("moves", moves(ctx)).put("counts", counts()).put("samsung", Samsung.info(ctx))

    /** Health Connect: none = telefon to neumí, ask = chybí povolení, on = lze číst. */
    private fun health(ctx: Context) = when {
        Build.VERSION.SDK_INT < 34 || ctx.getSystemService(Context.HEALTHCONNECT_SERVICE) == null -> "none"
        ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED -> "on"
        else -> "ask"
    }

    /** Čtení aktivit: none, ask, on jako u [health]. */
    private fun moves(ctx: Context) = if (health(ctx) == "none") "none" else if (ctx.checkSelfPermission(EXERCISE) == PackageManager.PERMISSION_GRANTED) "on" else "ask"

    /** Čtení se zavřenou aplikací: none = telefon to neumí, ask = chybí povolení, on = lze číst. */
    fun background(ctx: Context) = when {
        health(ctx) == "none" || runCatching { ctx.packageManager.getPermissionInfo(BACKGROUND, 0) }.isFailure -> "none"
        ctx.checkSelfPermission(BACKGROUND) == PackageManager.PERMISSION_GRANTED -> "on"
        else -> "ask"
    }

    /** Telefon kroky do Health Connect zapisuje sám. Bez toho je tam musí ukládat jiná aplikace. */
    fun counts() = Build.VERSION.SDK_INT >= 34 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 20

    /** Povolení, která ještě chybí a telefon je zná. */
    fun missing(ctx: Context) = listOfNotNull(PERMISSION.takeIf { health(ctx) == "ask" }, EXERCISE.takeIf { moves(ctx) == "ask" }, BACKGROUND.takeIf { background(ctx) == "ask" }).toTypedArray()

    /** Posledních [days] dní včetně dneška. Výsledek: {t: steps, days: {RRRR-MM-DD: počet}}, dny bez údaje chybí. */
    fun read(ctx: Context, days: Int, done: (JSONObject) -> Unit) {
        Counter.read(ctx) { phone, wrong ->
            fun rest(health: Map<String, Long>, e: Throwable?) {
                if (!Samsung.steps(ctx)) return finish(ctx, listOf(phone, health), e, done)
                Samsung.readSteps(ctx, days.coerceIn(1, 400)) { samsung, e2 -> finish(ctx, listOf(phone, health, samsung), e ?: e2, done) }
            }
            if (health(ctx) != "on") return@read rest(emptyMap(), wrong)
            runCatching { query(ctx, days.coerceIn(1, 400)) { found, e -> rest(found, wrong ?: e) } }
                .onFailure { rest(emptyMap(), wrong ?: it) }
        }
    }

    private fun finish(ctx: Context, sources: List<Map<String, Long>>, e: Throwable?, done: (JSONObject) -> Unit) {
        val all = sources.flatMap { it.keys }.toSet().associateWith { day -> sources.maxOf { it[day] ?: 0 } }
        Widget.steps(ctx, all[LocalDate.now().toString()])
        done(JSONObject().put("t", "steps").put("state", state(ctx)).put("days", JSONObject(all)).apply {
            // Bez povolení na pozadí selže jen Health Connect, údaj ze senzoru platí.
            if (e != null) put("error", e.message ?: e.javaClass.simpleName)
        })
    }

    /** Aktivity za posledních [days] dní: {t: moves, from, list: [{id, app, ts, end, type}]}, type podle ExerciseSessionType, ze Samsung Health název druhu. Bez povolení nic nevrací.
     * Seznam ve stránce nahradí všechny načtené aktivity, při chybě jednoho zdroje se proto neposílá vůbec. */
    fun exercises(ctx: Context, days: Int, done: (JSONObject) -> Unit) {
        if (moves(ctx) != "on" && !Samsung.moves(ctx)) return
        val from = LocalDate.now().minusDays(days - 1L).atStartOfDay(ZoneId.systemDefault()).toInstant()
        fun wrong(e: Throwable) = done(JSONObject().put("t", "moves").put("error", e.message ?: e.javaClass.simpleName))
        fun connect(list: JSONArray) {
            if (moves(ctx) != "on") return done(JSONObject().put("t", "moves").put("from", from.toEpochMilli()).put("list", list))
            runCatching { page(ctx, from, -1, list, done) }.onFailure { wrong(it) }
        }
        if (Samsung.moves(ctx)) Samsung.readMoves(ctx, from) { list, e -> if (e != null) wrong(e) else connect(list) } else connect(JSONArray())
    }

    @TargetApi(34)
    private fun page(ctx: Context, from: Instant, token: Long, list: JSONArray, done: (JSONObject) -> Unit) {
        val request = ReadRecordsRequestUsingFilters.Builder(ExerciseSessionRecord::class.java).setPageSize(500)
            .setTimeRangeFilter(TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(Instant.now()).build()).apply { if (token != -1L) setPageToken(token) }.build()
        ctx.getSystemService(HealthConnectManager::class.java).readRecords(request, ctx.mainExecutor, object : OutcomeReceiver<ReadRecordsResponse<ExerciseSessionRecord>, HealthConnectException> {
            override fun onResult(r: ReadRecordsResponse<ExerciseSessionRecord>) {
                for (x in r.records) list.put(JSONObject().put("id", x.metadata.id).put("app", x.metadata.dataOrigin.packageName ?: "").put("ts", x.startTime.toEpochMilli()).put("end", x.endTime.toEpochMilli()).put("type", x.exerciseType))
                if (r.nextPageToken != -1L && list.length() < 5000) page(ctx, from, r.nextPageToken, list, done)
                else done(JSONObject().put("t", "moves").put("from", from.toEpochMilli()).put("list", list))
            }
            override fun onError(e: HealthConnectException) = done(JSONObject().put("t", "moves").put("error", e.message ?: "kód ${e.errorCode}"))
        })
    }

    @TargetApi(34)
    private fun query(ctx: Context, days: Int, done: (Map<String, Long>, Throwable?) -> Unit) {
        val end = LocalDate.now().plusDays(1)
        val range = LocalTimeRangeFilter.Builder().setStartTime(end.minusDays(days.toLong()).atStartOfDay()).setEndTime(end.atStartOfDay()).build()
        val request = AggregateRecordsRequest.Builder<Long>(range).addAggregationType(StepsRecord.STEPS_COUNT_TOTAL).build()
        ctx.getSystemService(HealthConnectManager::class.java).aggregateGroupByPeriod(request, Period.ofDays(1), ctx.mainExecutor,
            object : OutcomeReceiver<List<AggregateRecordsGroupedByPeriodResponse<Long>>, HealthConnectException> {
                override fun onResult(result: List<AggregateRecordsGroupedByPeriodResponse<Long>>) {
                    val out = HashMap<String, Long>()
                    for (r in result) r.get(StepsRecord.STEPS_COUNT_TOTAL)?.let { out[r.startTime.toLocalDate().toString()] = it }
                    done(out, null)
                }
                override fun onError(e: HealthConnectException) = done(emptyMap(), e)
            })
    }

    /**
     * Diagnostika do textu: syrové záznamy kroků z Health Connect (čas od–do, počet, zdrojová aplikace, způsob zápisu),
     * cvičení a hodinové počty senzoru. Z toho je vidět, jak jemně hodinky přes Samsung Health data zapisují.
     */
    fun diagnose(ctx: Context, days: Int, done: (String) -> Unit) {
        val root = JSONObject().put("cas", Instant.now().toString()).put("zdroje", info(ctx))
        Counter.readHours(ctx) { phoneHours ->
            root.put("senzorHodiny", JSONObject(phoneHours as Map<*, *>))
            if (health(ctx) != "on") return@readHours done(root.put("health", "bez povolení").toString(2))
            stepRecords(ctx, days) { steps ->
                root.put("hcKroky", steps)
                if (moves(ctx) != "on") return@stepRecords done(root.put("hcCviceni", "bez povolení čtení aktivit").toString(2))
                exercises(ctx, days) { m -> done(root.put("hcCviceni", m.optJSONArray("list") ?: m).toString(2)) }
            }
        }
    }

    @TargetApi(34)
    private fun stepRecords(ctx: Context, days: Int, done: (JSONArray) -> Unit) {
        val from = LocalDate.now().minusDays(days - 1L).atStartOfDay(ZoneId.systemDefault()).toInstant()
        val request = ReadRecordsRequestUsingFilters.Builder(StepsRecord::class.java).setPageSize(1000)
            .setTimeRangeFilter(TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(Instant.now()).build()).build()
        runCatching {
            ctx.getSystemService(HealthConnectManager::class.java).readRecords(request, ctx.mainExecutor,
                object : OutcomeReceiver<ReadRecordsResponse<StepsRecord>, HealthConnectException> {
                    override fun onResult(r: ReadRecordsResponse<StepsRecord>) {
                        val a = JSONArray()
                        for (x in r.records) a.put(JSONObject().put("app", x.metadata.dataOrigin.packageName ?: "")
                            .put("od", x.startTime.atZone(ZoneId.systemDefault()).toString()).put("do", x.endTime.atZone(ZoneId.systemDefault()).toString())
                            .put("kroky", x.count).put("zpusob", x.metadata.recordingMethod))
                        done(a)
                    }
                    override fun onError(e: HealthConnectException) = done(JSONArray().put(JSONObject().put("chyba", e.message ?: "kód ${e.errorCode}")))
                })
        }.onFailure { done(JSONArray().put(JSONObject().put("chyba", it.message ?: it.javaClass.simpleName))) }
    }
}
