package cz.hladina.app

import android.annotation.TargetApi
import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.AggregateRecordsGroupedByPeriodResponse
import android.health.connect.AggregateRecordsRequest
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.LocalTimeRangeFilter
import android.health.connect.datatypes.StepsRecord
import android.os.Build
import android.os.OutcomeReceiver
import android.os.ext.SdkExtensions
import org.json.JSONObject
import java.time.LocalDate
import java.time.Period

/**
 * Denní součty kroků z Health Connect, který je součástí Androidu 14 a novějšího. Kroky počítá sám telefon, i když aplikace neběží,
 * a přidá i kroky z hodinek, když je tam ukládají. Aplikace jen čte, nic nezapisuje.
 */
object Steps {
    const val PERMISSION = "android.permission.health.READ_STEPS"
    /** Čtení se zavřenou aplikací kvůli widgetu. Má ho Android 15 a novější, čtrnáctka jen po aktualizaci systému. */
    const val BACKGROUND = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    /** none = telefon to neumí, ask = chybí povolení, on = lze číst. */
    fun state(ctx: Context) = when {
        Build.VERSION.SDK_INT < 34 || ctx.getSystemService(Context.HEALTHCONNECT_SERVICE) == null -> "none"
        ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED -> "on"
        else -> "ask"
    }

    /** Čtení se zavřenou aplikací: none = telefon to neumí, ask = chybí povolení, on = lze číst. */
    fun background(ctx: Context) = when {
        state(ctx) == "none" || runCatching { ctx.packageManager.getPermissionInfo(BACKGROUND, 0) }.isFailure -> "none"
        ctx.checkSelfPermission(BACKGROUND) == PackageManager.PERMISSION_GRANTED -> "on"
        else -> "ask"
    }

    /** Telefon kroky do Health Connect zapisuje sám. Bez toho je tam musí ukládat jiná aplikace. */
    fun counts() = Build.VERSION.SDK_INT >= 34 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 20

    /** Povolení, která ještě chybí a telefon je zná. */
    fun missing(ctx: Context) = listOfNotNull(PERMISSION.takeIf { state(ctx) == "ask" }, BACKGROUND.takeIf { background(ctx) == "ask" }).toTypedArray()

    /** Posledních [days] dní včetně dneška. Výsledek: {t: steps, days: {RRRR-MM-DD: počet}}, dny bez údaje chybí. */
    fun read(ctx: Context, days: Int, done: (JSONObject) -> Unit) {
        if (state(ctx) != "on") { Widget.redraw(ctx); return done(event().put("state", state(ctx))) }
        runCatching { query(ctx, days.coerceIn(1, 400), done) }.onFailure { failed(ctx, it, done) }
    }

    private fun failed(ctx: Context, e: Throwable, done: (JSONObject) -> Unit) {
        Widget.redraw(ctx)
        done(event().put("state", state(ctx)).put("error", "${e.message ?: e.javaClass.simpleName}"))
    }

    private fun event() = JSONObject().put("t", "steps")

    @TargetApi(34)
    private fun query(ctx: Context, days: Int, done: (JSONObject) -> Unit) {
        val end = LocalDate.now().plusDays(1)
        val range = LocalTimeRangeFilter.Builder().setStartTime(end.minusDays(days.toLong()).atStartOfDay()).setEndTime(end.atStartOfDay()).build()
        val request = AggregateRecordsRequest.Builder<Long>(range).addAggregationType(StepsRecord.STEPS_COUNT_TOTAL).build()
        ctx.getSystemService(HealthConnectManager::class.java).aggregateGroupByPeriod(request, Period.ofDays(1), ctx.mainExecutor,
            object : OutcomeReceiver<List<AggregateRecordsGroupedByPeriodResponse<Long>>, HealthConnectException> {
                override fun onResult(result: List<AggregateRecordsGroupedByPeriodResponse<Long>>) {
                    val out = JSONObject()
                    for (r in result) r.get(StepsRecord.STEPS_COUNT_TOTAL)?.let { out.put(r.startTime.toLocalDate().toString(), it) }
                    Widget.steps(ctx, out.optLong(LocalDate.now().toString(), -1).takeIf { it >= 0 })
                    done(event().put("state", "on").put("days", out))
                }
                override fun onError(e: HealthConnectException) = failed(ctx, e, done)
            })
    }
}
