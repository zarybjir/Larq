package cz.hladina.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.fitness.FitnessLocal
import com.google.android.gms.fitness.LocalRecordingClient
import com.google.android.gms.fitness.data.LocalDataType
import com.google.android.gms.fitness.data.LocalField
import com.google.android.gms.fitness.request.LocalDataReadRequest
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Zdroj kroků ze senzoru. Časy jsou v sekundách, výsledek je počet kroků, nebo chyba. */
interface Pedometer {
    fun subscribe(done: (Throwable?) -> Unit)
    fun unsubscribe()
    fun read(from: Long, to: Long, done: (Result<Long>) -> Unit)
}

/** Recording API: senzor počítá i se zavřenou aplikací a bez oznámení, data zůstávají v telefonu, bez účtu Google. */
private class PlayPedometer(ctx: Context) : Pedometer {
    private val client: LocalRecordingClient = FitnessLocal.getLocalRecordingClient(ctx)
    override fun subscribe(done: (Throwable?) -> Unit) { client.subscribe(LocalDataType.TYPE_STEP_COUNT_DELTA).addOnSuccessListener { done(null) }.addOnFailureListener { done(it) } }
    override fun unsubscribe() { client.unsubscribe(LocalDataType.TYPE_STEP_COUNT_DELTA) }
    override fun read(from: Long, to: Long, done: (Result<Long>) -> Unit) {
        val request = LocalDataReadRequest.Builder().aggregate(LocalDataType.TYPE_STEP_COUNT_DELTA).bucketByTime(1, TimeUnit.DAYS).setTimeRange(from, to, TimeUnit.SECONDS).build()
        client.readData(request).addOnSuccessListener { r ->
            done(runCatching { r.buckets.flatMap { it.dataSets }.flatMap { it.dataPoints }.sumOf { it.getValue(LocalField.FIELD_STEPS).asInt().toLong() } })
        }.addOnFailureListener { done(Result.failure(it)) }
    }
}

/**
 * Vlastní počítání kroků senzorem telefonu. Služba drží nejvýš 10 dní od přihlášení, denní počty se proto ukládají zde.
 * Nové přihlášení může starší údaje zahodit. Čte se proto jen od posledního přihlášení a přičítá se k počtu, který do té doby vznikl (base).
 */
object Counter {
    const val PERMISSION = Manifest.permission.ACTIVITY_RECOGNITION
    private const val KEEP = 9
    private const val RENEW = 3600_000L
    /** Nahrazuje se v testech. */
    var make: (Context) -> Pedometer? = { ctx ->
        val sensor = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_STEP_COUNTER)
        if (sensor && GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx, LocalRecordingClient.LOCAL_RECORDING_CLIENT_MIN_VERSION_CODE) == ConnectionResult.SUCCESS) PlayPedometer(ctx) else null
    }
    var clock: () -> Long = System::currentTimeMillis

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("krokomer", Context.MODE_PRIVATE)
    private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    private fun JSONObject.map() = keys().asSequence().associateWith { getLong(it) }
    private fun counts(ctx: Context, key: String) = runCatching { JSONObject(prefs(ctx).getString(key, "{}")!!).map() }.getOrDefault(emptyMap())
    private fun allowed(ctx: Context) = ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** none = telefon to neumí, off = vypnuto, ask = chybí povolení, on = počítá. */
    fun state(ctx: Context) = when {
        make(ctx) == null -> "none"
        !prefs(ctx).getBoolean("on", false) -> "off"
        allowed(ctx) -> "on"
        else -> "ask"
    }

    /** Zapne počítání. Volá se až s uděleným povolením. */
    fun start(ctx: Context, done: (Throwable?) -> Unit) {
        val source = make(ctx) ?: return done(IllegalStateException("Krokoměr není dostupný."))
        subscribe(ctx, source) { e -> if (e == null) prefs(ctx).edit().putBoolean("on", true).apply(); done(e) }
    }

    fun stop(ctx: Context) {
        runCatching { make(ctx)?.unsubscribe() }
        prefs(ctx).edit().putBoolean("on", false).apply()
    }

    private fun subscribe(ctx: Context, source: Pedometer, done: (Throwable?) -> Unit) {
        val now = clock()
        runCatching {
            source.subscribe { e ->
                if (e == null) prefs(ctx).edit().putLong("since", now).putString("base", JSONObject(counts(ctx, "days")).toString()).apply()
                done(e)
            }
        }.onFailure(done)
    }

    /** Načte dnešek a dny, které ještě mohly přibýt, a vrátí všechny uložené dny. */
    fun read(ctx: Context, done: (Map<String, Long>, Throwable?) -> Unit) {
        val saved = counts(ctx, "days")
        if (state(ctx) != "on") return done(saved, null)
        val source = make(ctx)!!
        val now = clock()
        val since = prefs(ctx).getLong("since", now)
        val base = counts(ctx, "base")
        val zone = ZoneId.systemDefault()
        val first = maxOf(day(maxOf(since, prefs(ctx).getLong("read", since))), day(now).minusDays(KEEP.toLong()))
        val days = generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(day(now)) }.toList()
        val out = saved.toMutableMap()
        var left = days.size
        var error: Throwable? = null
        if (days.isEmpty()) return done(saved, null) // hodiny telefonu se vrátily
        for (d in days) {
            val from = maxOf(d.atStartOfDay(zone).toEpochSecond(), since / 1000)
            val to = minOf(d.plusDays(1).atStartOfDay(zone).toEpochSecond(), now / 1000)
            var answered = false
            fun got(r: Result<Long>) {
                if (answered) return
                answered = true
                // Uložený počet se nesnižuje, služba může starší údaje zahodit.
                r.onSuccess { n -> val key = "$d"; val sum = (base[key] ?: 0) + n; if (sum > 0 || key in out) out[key] = maxOf(out[key] ?: 0, sum) }.onFailure { error = it }
                if (--left > 0) return
                val kept = out.entries.sortedBy { it.key }.takeLast(40).associate { it.key to it.value }
                prefs(ctx).edit().putString("days", JSONObject(kept).toString()).apply { if (error == null) putLong("read", now) }.apply()
                renew(ctx, source, now, error != null)
                done(kept, error)
            }
            if (to <= from) got(Result.success(0)) else runCatching { source.read(from, to) { got(it) } }.onFailure { got(Result.failure(it)) }
        }
    }

    /** Po chybě čtení nebo po dni bez jediného kroku se počítání přihlásí znovu, nejvýš jednou za hodinu. */
    private fun renew(ctx: Context, source: Pedometer, now: Long, failed: Boolean) {
        val days = counts(ctx, "days")
        val silent = now - prefs(ctx).getLong("since", now) > 48 * 3600_000L && (days["${day(now)}"] ?: 0) == 0L && (days["${day(now).minusDays(1)}"] ?: 0) == 0L
        if (!failed && !silent || now - prefs(ctx).getLong("renewed", 0) < RENEW) return
        prefs(ctx).edit().putLong("renewed", now).apply()
        subscribe(ctx, source) {}
    }
}
