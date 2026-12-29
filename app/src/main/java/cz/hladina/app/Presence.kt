package cz.hladina.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import org.json.JSONObject
import java.time.LocalTime

/**
 * Čeká na láhev i se zavřenou aplikací. Láhev většinu času spí a ozve se jen krátce, načtení v pevném intervalu ji proto často mine.
 * Hledání podle názvu a údaje výrobce běží v čipu Bluetooth, aplikaci Android spustí až při nálezu. Po nálezu se hledání vypne
 * a znovu začne za [GAP] minut, jinak by vzhůru jsoucí láhev budila telefon několikrát za sekundu.
 */
class Presence : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION || minutes(ctx) <= 0) return
        val error = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
        Record.of(ctx).add(JSONObject().put("t", "wake").put("error", error))
        if (rest(ctx)) return
        pause(ctx, if (error == 0) minutes(ctx) else RETRY)
        // Otevřená aplikace si láhev čte sama.
        if (error == 0 && !MainActivity.busy()) SyncJob.now(ctx)
    }

    companion object {
        const val ACTION = "cz.hladina.app.WAKE"
        /** Odstup po nezdařeném načtení v minutách. */
        const val RETRY = 5
        /** Nejkratší odstup načtení po ozvání láhve v minutách. */
        const val GAP = 10
        private const val DAY = 86_400
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("presence", Context.MODE_PRIVATE)
        fun minutes(ctx: Context) = prefs(ctx).getInt("minutes", 0).coerceAtMost(GAP)

        /** minutes = zvolený interval načítání, 0 = nečekat. */
        fun configure(ctx: Context, minutes: Int, name: String, from: Int, to: Int) {
            val on = minutes > 0 && name.startsWith("LARQ", true)
            prefs(ctx).edit().putInt("minutes", if (on) minutes else 0).putString("name", name).putInt("from", from).putInt("to", to).apply()
            if (on) return resume(ctx)
            prefs(ctx).edit().remove("until").apply()
            stop(ctx)
            SyncJob.cancelResume(ctx)
        }

        /** Kolik sekund zbývá do konce nočního klidu, 0 = klid není. from a to jsou sekundy místního dne, klid může jít přes půlnoc. */
        fun quiet(from: Int, to: Int, now: Int): Int {
            val inside = if (from <= to) now in from until to else now >= from || now < to
            return if (inside) (to - now + DAY) % DAY else 0
        }

        /** Sekundy do konce nočního klidu, 0 = klid není. */
        fun left(ctx: Context) = quiet(prefs(ctx).getInt("from", 0), prefs(ctx).getInt("to", 0), LocalTime.now().toSecondOfDay())

        /** V nočním klidu odloží čekání až na jeho konec a vrátí true. Noční měření zůstanou v historii láhve, ráno se stáhnou i s časem. */
        fun rest(ctx: Context): Boolean {
            val left = left(ctx)
            if (left > 0) pause(ctx, left / 60 + 1)
            return left > 0
        }

        /** Vypne hledání a po tolika minutách ho zase zapne. */
        fun pause(ctx: Context, minutes: Int) {
            if (minutes(ctx) <= 0) return
            prefs(ctx).edit().putLong("until", System.currentTimeMillis() + minutes * 60_000L).apply()
            stop(ctx)
            SyncJob.resumeLater(ctx, minutes)
        }

        /** Zapne hledání, pokud neběží odstup (rested = právě skončil). Hledání se ztrácí restartem telefonu i vypnutím Bluetooth, volá se proto i při pravidelném načtení. */
        @SuppressLint("MissingPermission")
        fun resume(ctx: Context, rested: Boolean = false) {
            // Otevřená aplikace hledá láhev sama, čekání se zapne při jejím zavření.
            if (MainActivity.shown()) return stop(ctx)
            if (rest(ctx)) return
            val p = prefs(ctx)
            val left = p.getLong("until", 0) - System.currentTimeMillis()
            // Delší zbytek než interval znamená změněné hodiny telefonu nebo zkrácený interval.
            if (minutes(ctx) <= 0 || !rested && left > 0 && left <= minutes(ctx) * 60_000L) return
            stop(ctx)
            runCatching { scanner(ctx)?.startScan(Ble.filters(p.getString("name", "")!!), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), pending(ctx)) }
        }

        @SuppressLint("MissingPermission")
        private fun stop(ctx: Context) { runCatching { scanner(ctx)?.stopScan(pending(ctx)) } }

        private fun scanner(ctx: Context): BluetoothLeScanner? {
            if (ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) return null
            return ctx.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
        }

        /** Měnitelný musí být, Android do něj vkládá výsledek hledání. */
        private fun pending(ctx: Context) = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, Presence::class.java).setAction(ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
    }
}
