package cz.hladina.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Aktualizace z posledního vydání (Release) repozitáře, ze kterého byla appka sestavena. */
object Updater {
    @Volatile var listener: ((String) -> Unit)? = null
    private val busy = AtomicBoolean(false)

    fun say(text: String) { listener?.invoke(text) }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        if (c.responseCode != 200) throw IllegalStateException("server odpověděl ${c.responseCode}")
        if (c.url.protocol != "https") throw IllegalStateException("spojení není šifrované")
        return c
    }

    fun run(ctx: Context) {
        if (BuildConfig.REPO.isEmpty()) return say("Sestavení bez repozitáře, aktualizace není dostupná.")
        if (!busy.compareAndSet(false, true)) return
        thread {
            var sessionId = -1
            val installer = ctx.packageManager.packageInstaller
            try {
                say("Kontrola nové verze…")
                val release = JSONObject(open("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest")
                    .inputStream.bufferedReader().use { it.readText() })
                val latest = release.getString("tag_name").removePrefix("v").toInt()
                if (latest <= BuildConfig.VERSION_CODE) { say("Appka je aktuální."); return@thread }
                val assets = release.getJSONArray("assets")
                val url = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .first { it.getString("name") == BuildConfig.APK_NAME }.getString("browser_download_url")
                say("Stahování verze $latest…")
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(ctx.packageName)
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { s ->
                    val c = open(url)
                    s.openWrite("app.apk", 0, -1).use { out ->
                        val size = c.inputStream.use { it.copyTo(out) }
                        if (c.contentLengthLong > 0 && size != c.contentLengthLong) throw IllegalStateException("stahování se přerušilo")
                        s.fsync(out)
                    }
                    val result = PendingIntent.getBroadcast(ctx, sessionId, Intent(ctx, InstallResult::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    s.commit(result.intentSender)
                }
                sessionId = -1
                say("Staženo, potvrďte instalaci.")
            } catch (e: Exception) {
                if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
                say("Aktualizace se nezdařila: ${e.message}")
            } finally {
                busy.set(false)
            }
        }
    }
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.say("Nainstalováno.")
            else -> Updater.say("Instalace neproběhla.")
        }
    }
}
