package cz.hladina.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.io.File

/** Uložená data aplikace v jednom souboru. Jen tento soubor jde do zálohy telefonu (res/xml/zaloha.xml). */
object Store {
    @Synchronized fun read(ctx: Context): String = runCatching { File(ctx.filesDir, "data.json").readText() }.getOrDefault("")
    /** Nejdřív do vedlejšího souboru, aby přerušený zápis nezničil data. */
    @Synchronized fun write(ctx: Context, text: String): Boolean = runCatching {
        val next = File(ctx.filesDir, "data.tmp")
        next.writeText(text)
        next.renameTo(File(ctx.filesDir, "data.json"))
    }.getOrDefault(false)
}

object Notices {
    private const val CHANNEL = "pripominky"
    private const val SILENT = "tiche"
    private fun manager(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    @SuppressLint("MissingPermission")
    fun show(ctx: Context, id: Int, title: String, text: String, quiet: Boolean) {
        // Zvuk určuje kanál, uživatel ho může změnit v nastavení telefonu.
        if (quiet) manager(ctx).createNotificationChannel(NotificationChannel(SILENT, "Tiché připomínky", NotificationManager.IMPORTANCE_LOW))
        else manager(ctx).createNotificationChannel(NotificationChannel(CHANNEL, "Připomínky a stav láhve", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager(ctx).notify(id, Notification.Builder(ctx, if (quiet) SILENT else CHANNEL).setSmallIcon(R.drawable.notice).setContentTitle(title)
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
    }
    fun clear(ctx: Context) = manager(ctx).cancelAll()
    fun enabled(ctx: Context) = manager(ctx).areNotificationsEnabled()
}

/** Funkce `Android.*` pro stránku, společné pro obrazovku ([MainActivity]) a načtení na pozadí ([SyncJob]). */
open class Bridge(private val ctx: Context, private val ble: Ble, private val record: Record) {
    private val main = Handler(Looper.getMainLooper())
    protected fun ui(run: () -> Unit) { main.post(run) }

    @JavascriptInterface open fun background() = false
    @JavascriptInterface fun connect(address: String) = ui { ble.connect(address) }
    /** Připojí láhev, jakmile se ozve, viz [Ble.waitFor]. */
    @JavascriptInterface open fun waitFor(address: String, name: String) = ui { ble.waitFor(address, name) }
    @JavascriptInterface fun disconnect() = ui { ble.disconnect() }
    @JavascriptInterface fun ask(hex: String) = ui { ble.ask(hex) }
    /** Značka do záznamu: co se s láhví právě děje. */
    @JavascriptInterface fun mark(text: String) = ui { record.add(JSONObject().put("t", "mark").put("text", text)) }
    @JavascriptInterface fun version(): String = BuildConfig.VERSION_NAME
    @JavascriptInterface fun load(): String = Store.read(ctx)
    @JavascriptInterface fun store(text: String): Boolean = Store.write(ctx, text)
    @JavascriptInterface fun widget(data: String) = ui { Widget.show(ctx, data) }
    /** Načítání na pozadí po tolika minutách, 0 = vypnuto. name = láhev, na kterou se má čekat, from a to = noční klid v sekundách dne, viz [Presence]. */
    @JavascriptInterface fun schedule(minutes: Int, name: String, from: Int, to: Int) = ui { SyncJob.schedule(ctx, minutes); Presence.configure(ctx, minutes, name, from, to) }
}
