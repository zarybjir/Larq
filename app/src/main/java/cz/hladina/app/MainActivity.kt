package cz.hladina.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

private const val ASK_BLUETOOTH = 1
private const val SAVE_REPORT = 2
private const val SAVE_DATA = 3
private const val OPEN_DATA = 4
private const val ASK_NOTICES = 5
private const val ASK_STEPS = 6
private const val ASK_COUNT = 7

class MainActivity : Activity() {
    private lateinit var ui: WebView
    private lateinit var ble: Ble
    private lateinit var record: Record
    private var report = ""
    private var withLarq = false
    private var visible = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        record = Record.of(this)
        record.add(JSONObject().put("t", "start").put("verze", BuildConfig.VERSION_NAME).put("android", Build.VERSION.SDK_INT).put("telefon", Build.MODEL))
        ble = Ble(this) { record.add(it); send(it) }
        ui = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            }
            addJavascriptInterface(Screen(), "Android")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(ui)
        Updater.listener = { say(it) }
        open = this
    }

    override fun onStart() {
        super.onStart()
        visible = true
        SyncJob.stop()
        Notices.clear(this)
    }

    override fun onResume() {
        super.onResume()
        readSteps(30) // povolení se mohlo změnit v nastavení telefonu
    }

    override fun onStop() {
        visible = false
        // Právě načtená láhev se znovu načte až po odstupu, jinak by se hned po zavření připojilo načtení na pozadí.
        if (ble.online) Presence.pause(this, Presence.minutes(this)) else Presence.resume(this)
        super.onStop()
    }

    override fun onDestroy() {
        Updater.listener = null
        if (open === this) open = null
        ble.stopScan()
        ble.close()
        super.onDestroy()
    }

    private fun send(e: JSONObject) = runOnUiThread {
        if (e.optString("t") == "state") {
            if (e.optString("s") == "on") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        ui.evaluateJavascript("window.event_&&event_($e)", null)
    }

    private fun say(text: String) = send(JSONObject().put("t", "say").put("text", text))

    private val permissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    private var allowed: () -> Unit = {}
    /** Spustí run hned, nebo po povolení Bluetooth. */
    private fun withBluetooth(run: () -> Unit) {
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return run()
        allowed = run
        requestPermissions(permissions, ASK_BLUETOOTH)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        if (code == ASK_NOTICES) return send(JSONObject().put("t", "notices").put("on", Notices.enabled(this)))
        if (code == ASK_STEPS) return readSteps(30)
        if (code == ASK_COUNT) return if (checkSelfPermission(Counter.PERMISSION) == PackageManager.PERMISSION_GRANTED) count() else send(JSONObject().put("t", "steps").put("state", Steps.state(this)).put("denied", true))
        if (code != ASK_BLUETOOTH) return
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) allowed()
        else send(JSONObject().put("t", "state").put("s", "off").put("stop", true).put("error", "Bez oprávnění Zařízení v okolí nelze láhev najít."))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data
        if (result != RESULT_OK || uri == null) return
        when (code) {
            SAVE_REPORT -> thread { writeReport(uri) }
            SAVE_DATA -> thread {
                say(runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(report.toByteArray()) } }
                    .fold({ "Záloha uložena." }, { "Uložení se nezdařilo: ${it.message}" }))
            }
            OPEN_DATA -> thread {
                val text = runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes() }.toString(Charsets.UTF_8) }.getOrDefault("")
                send(JSONObject().put("t", "restore").put("text", text))
            }
        }
    }

    private fun readSteps(days: Int) = Steps.read(this, days) { send(it); Widget.plan(this) }.also { Steps.exercises(this, days) { e -> send(e) } }
    private fun count() = Counter.start(this) { e ->
        if (e != null) say("Počítání kroků se nepodařilo zapnout: ${e.message}")
        readSteps(30)
    }

    private fun larqApks(): List<String> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.applicationInfo }
            .firstOrNull { it.packageName != packageName && (it.packageName.contains("larq", true) || packageManager.getApplicationLabel(it).toString().equals("LARQ", true)) }
            ?.let { listOf(it.publicSourceDir) + (it.splitPublicSourceDirs ?: emptyArray()) } ?: emptyList()
    }

    /** ZIP se záznamem. Na přání i s částmi nainstalované aplikace LARQ, ve kterých je popis protokolu. */
    private fun writeReport(uri: Uri) {
        try {
            var parts = 0
            val out = contentResolver.openOutputStream(uri, "wt") ?: error("soubor nelze otevřít")
            ZipOutputStream(out.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("zaznam.json"))
                zip.write(report.toByteArray())
                zip.closeEntry()
                record.copyTo(zip)
                if (withLarq) {
                    say("Ukládání, může trvat i minutu…")
                    for (path in larqApks()) ZipFile(File(path)).use { apk ->
                        for (e in apk.entries()) {
                            if (!isCode(e.name)) continue
                            zip.putNextEntry(ZipEntry("larq/${File(path).name}/${e.name}"))
                            apk.getInputStream(e).use { it.copyTo(zip) }
                            zip.closeEntry()
                            parts++
                        }
                    }
                }
            }
            val size = contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0
            say((if (withLarq && parts == 0) "Uloženo jen se záznamem. Aplikace LARQ v telefonu není." else "Diagnostika uložena.") +
                if (size > 0) " Velikost %.1f MB.".format(size / 1e6) else "")
        } catch (e: Exception) {
            say("Uložení se nezdařilo: ${e.message}")
        }
    }

    private fun isCode(name: String) = name.matches(Regex("classes\\d*\\.dex")) || name.endsWith(".proto") ||
        name.endsWith("index.android.bundle") || name.endsWith("arm64-v8a/libapp.so")

    inner class Screen : Bridge(this, ble, record) {
        @JavascriptInterface fun scan() = runOnUiThread { withBluetooth { ble.startScan() } }
        @JavascriptInterface override fun waitFor(address: String, name: String) = runOnUiThread { withBluetooth { ble.waitFor(address, name) } }
        @JavascriptInterface fun stopScan() = runOnUiThread { ble.stopScan() }
        /** Zdroje kroků a jejich povolení, viz [Steps.info]. */
        @JavascriptInterface fun stepsInfo(): String = Steps.info(this@MainActivity).toString()
        /** Zapne nebo vypne počítání senzorem telefonu. */
        @JavascriptInterface fun countSteps(on: Boolean) = runOnUiThread {
            if (!on) { Counter.stop(this@MainActivity); readSteps(30) }
            else if (checkSelfPermission(Counter.PERMISSION) == PackageManager.PERMISSION_GRANTED) count()
            else requestPermissions(arrayOf(Counter.PERMISSION), ASK_COUNT)
        }
        /** Po druhém odmítnutí Android dotaz neukáže, povolit jde jen v nastavení aplikace. */
        @JavascriptInterface fun appSettings() = runOnUiThread { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }
        @JavascriptInterface fun steps(days: Int) = runOnUiThread { readSteps(days) }
        /** Vyžádá čtení kroků, výsledek přijde jako událost steps. */
        @JavascriptInterface fun allowSteps() = runOnUiThread { Steps.missing(this@MainActivity).let { if (it.isEmpty()) readSteps(30) else requestPermissions(it, ASK_STEPS) } }
        /** Připojí nebo odpojí Samsung Health, výsledek přijde jako událost steps. */
        @JavascriptInterface fun samsung(on: Boolean) = runOnUiThread {
            if (!on) { Samsung.disconnect(this@MainActivity); readSteps(30) }
            else Samsung.connect(this@MainActivity) { e -> if (e != null) say(e); readSteps(30) }
        }
        /** Po odmítnutí Android dotaz znovu neukáže, povolit jde jen v jeho nastavení. */
        @JavascriptInterface fun stepsSettings() = runOnUiThread {
            runCatching { startActivity(Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)) }
                .onFailure { say("Povolení je v nastavení telefonu, část Health Connect.") }
        }
        @JavascriptInterface fun openHealth() = runOnUiThread {
            runCatching { startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")) }.onFailure { say("Health Connect je v nastavení telefonu.") }
        }
        @Suppress("DEPRECATION")
        @JavascriptInterface fun stepsDiag() = runOnUiThread {
            say("Načítám kroky z Health Connect…")
            Steps.diagnose(this@MainActivity, 14) { text ->
                runOnUiThread {
                    report = text
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "kondice-kroky.txt"), SAVE_DATA)
                }
            }
        }
        /** Token pro aktualizace osobní verze, viz [Updater.access]. */
        @JavascriptInterface fun updateAccess(): String = Updater.access(this@MainActivity)
        @JavascriptInterface fun saveToken(token: String) = Updater.saveToken(this@MainActivity, token)
        @JavascriptInterface fun update() = Updater.run(this@MainActivity)
        @JavascriptInterface fun save(text: String, larq: Boolean) = runOnUiThread {
            report = text
            withLarq = larq
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "kondice-diagnostika.zip"), SAVE_REPORT)
        }
        @Suppress("DEPRECATION")
        @JavascriptInterface fun saveData(text: String, name: String) = runOnUiThread {
            report = text
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, name), SAVE_DATA)
        }
        @Suppress("DEPRECATION")
        @JavascriptInterface fun openData() = runOnUiThread {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN_DATA)
        }
        @JavascriptInterface fun pinWidget(size: String) = runOnUiThread { if (!Widget.pin(this@MainActivity, size)) say("Widget se přidává podržením prstu na ploše.") }
        /** Vyžádá povolení oznámení, výsledek přijde jako událost notices. */
        @JavascriptInterface fun allowNotices() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= 33 && !Notices.enabled(this@MainActivity)) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), ASK_NOTICES)
            else send(JSONObject().put("t", "notices").put("on", Notices.enabled(this@MainActivity)))
        }
    }

    companion object {
        private var open: MainActivity? = null
        /** Aplikace je vidět nebo drží spojení s láhví. */
        fun shown() = open?.visible ?: false
        fun busy() = open?.let { it.visible || it.ble.connected } ?: false
    }
}
