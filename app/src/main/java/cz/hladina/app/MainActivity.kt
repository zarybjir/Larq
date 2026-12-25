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

class MainActivity : Activity() {
    private lateinit var ui: WebView
    private lateinit var ble: Ble
    private lateinit var record: Record
    private var report = ""
    private var withLarq = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        record = Record(filesDir)
        record.add(JSONObject().put("t", "start").put("verze", BuildConfig.VERSION_NAME).put("android", Build.VERSION.SDK_INT).put("telefon", Build.MODEL))
        ble = Ble(this) { record.add(it); send(it) }
        ui = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            }
            addJavascriptInterface(Bridge(), "Android")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(ui)
        Updater.listener = { say(it) }
    }

    override fun onDestroy() {
        Updater.listener = null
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

    private fun scan() {
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) ble.startScan()
        else requestPermissions(permissions, ASK_BLUETOOTH)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        if (code != ASK_BLUETOOTH) return
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) ble.startScan()
        else say("Bez oprávnění Zařízení v okolí nelze láhev najít.")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data
        if (code == SAVE_REPORT && result == RESULT_OK && uri != null) thread { writeReport(uri) }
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

    inner class Bridge {
        @JavascriptInterface fun scan() = runOnUiThread { this@MainActivity.scan() }
        @JavascriptInterface fun stopScan() = runOnUiThread { ble.stopScan() }
        @JavascriptInterface fun connect(address: String) = runOnUiThread { ble.connect(address) }
        @JavascriptInterface fun disconnect() = runOnUiThread { ble.disconnect() }
        @JavascriptInterface fun ask(hex: String) = runOnUiThread { ble.ask(hex) }
        /** Značka do záznamu: co se s láhví právě děje. */
        @JavascriptInterface fun mark(text: String) = runOnUiThread { record.add(JSONObject().put("t", "mark").put("text", text)) }
        @JavascriptInterface fun update() = Updater.run(this@MainActivity)
        @JavascriptInterface fun version(): String = BuildConfig.VERSION_NAME
        @JavascriptInterface fun save(text: String, larq: Boolean) = runOnUiThread {
            report = text
            withLarq = larq
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "hladina-diagnostika.zip"), SAVE_REPORT)
        }
    }
}
