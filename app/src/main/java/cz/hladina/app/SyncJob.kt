package cz.hladina.app

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView

/**
 * Načtení z láhve na pozadí. Spustí stejnou stránku jako obrazovka, jen neviditelně, takže výpočty jsou na jednom místě.
 * Stránka se připojí, stáhne historii, případně pošle oznámení a zavolá done().
 */
class SyncJob : JobService() {
    private val main = Handler(Looper.getMainLooper())
    private var params: JobParameters? = null
    private var page: WebView? = null
    private var ble: Ble? = null
    private val end = Runnable { finish() }

    override fun onStartJob(p: JobParameters): Boolean {
        // Otevřená aplikace si láhev čte sama a data smí měnit jen jedna stránka.
        if (MainActivity.busy() || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return false
        params = p
        running = this
        val record = Record.of(this)
        val view = WebView(this)
        val link = Ble(this) { e -> record.add(e); main.post { page?.evaluateJavascript("window.event_&&event_($e)", null) } }
        page = view
        ble = link
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.addJavascriptInterface(Quiet(this, link, record), "Android")
        view.loadUrl("file:///android_asset/index.html")
        main.postDelayed(end, 120_000)
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean { params = null; finish(); return false }

    private fun finish() {
        main.removeCallbacks(end)
        ble?.close()
        ble = null
        page?.destroy()
        page = null
        if (running === this) running = null
        params?.let { params = null; jobFinished(it, false) }
    }

    inner class Quiet(ctx: Context, private val link: Ble, record: Record) : Bridge(ctx, link, record) {
        @JavascriptInterface override fun background() = true
        /** Bez hledání: to Android se zhasnutou obrazovkou omezuje. */
        @JavascriptInterface override fun connect(address: String) = ui { link.connect(address, true) }
        @JavascriptInterface fun notify(id: Int, title: String, text: String, quiet: Boolean) = ui { Notices.show(this@SyncJob, id, title, text, quiet) }
        @JavascriptInterface fun done() = ui { finish() }
    }

    companion object {
        private const val ID = 1
        private var running: SyncJob? = null

        /** Volá obrazovka, když se otevře. */
        fun stop() { running?.finish() }

        fun schedule(ctx: Context, minutes: Int) {
            val jobs = ctx.getSystemService(JobScheduler::class.java)
            if (minutes <= 0) return jobs.cancel(ID)
            val period = minutes * 60_000L
            if (jobs.getPendingJob(ID)?.intervalMillis == period) return
            jobs.schedule(JobInfo.Builder(ID, ComponentName(ctx, SyncJob::class.java)).setPeriodic(period).setPersisted(true).build())
        }
    }
}
