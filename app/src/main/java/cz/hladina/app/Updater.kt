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

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("aktualizace", Context.MODE_PRIVATE)
    /** Přístup k soukromému repozitáři osobní verze, jen ke čtení. Nejde do zálohy ani do diagnostiky. */
    private fun token(ctx: Context) = if (BuildConfig.SAMSUNG) prefs(ctx).getString("token", "")!! else ""
    fun saveToken(ctx: Context, token: String) = prefs(ctx).edit().putString("token", token.trim()).apply()
    /** none = veřejná verze token nepotřebuje, ask = chybí, on = uložený. */
    fun access(ctx: Context) = if (!BuildConfig.SAMSUNG) "none" else if (token(ctx).isEmpty()) "ask" else "on"

    private fun open(url: String, token: String = "", file: Boolean = false): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        if (file) c.setRequestProperty("Accept", "application/octet-stream")
        if (token.isNotEmpty()) {
            c.setRequestProperty("Authorization", "Bearer $token")
            // Soubor leží na jiném serveru, token tam nesmí odejít.
            c.instanceFollowRedirects = false
        }
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        if (token.isNotEmpty() && c.responseCode in 301..308) {
            val next = c.getHeaderField("Location") ?: throw IllegalStateException("server neuvedl adresu souboru")
            c.disconnect()
            return open(next)
        }
        if (token.isNotEmpty() && c.responseCode in listOf(401, 403, 404)) throw IllegalStateException("přístupový token neplatí nebo nemá přístup k repozitáři (${c.responseCode})")
        if (c.responseCode != 200) throw IllegalStateException("server odpověděl ${c.responseCode}")
        if (c.url.protocol != "https") throw IllegalStateException("spojení není šifrované")
        return c
    }

    fun run(ctx: Context) {
        if (BuildConfig.REPO.isEmpty()) return say("Sestavení bez repozitáře, aktualizace není dostupná.")
        val token = token(ctx)
        if (BuildConfig.SAMSUNG && token.isEmpty()) return say("Nejdřív uložte přístupový token.")
        if (!busy.compareAndSet(false, true)) return
        thread {
            var sessionId = -1
            val installer = ctx.packageManager.packageInstaller
            try {
                say("Kontrola nové verze…")
                val release = JSONObject(open("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest", token)
                    .inputStream.bufferedReader().use { it.readText() })
                val latest = release.getString("tag_name").removePrefix("v").toInt()
                if (latest <= BuildConfig.VERSION_CODE) { say("Appka je aktuální."); return@thread }
                val assets = release.getJSONArray("assets")
                val asset = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .first { it.getString("name") == BuildConfig.APK_NAME }
                val url = asset.getString(if (token.isEmpty()) "browser_download_url" else "url")
                say("Stahování verze $latest…")
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(ctx.packageName)
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { s ->
                    val c = open(url, token, true)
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
