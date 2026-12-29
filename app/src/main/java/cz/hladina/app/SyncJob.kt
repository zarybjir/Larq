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
    private var synced = false
    private var prompted = false
    private val end = Runnable { finish() }

    override fun onStartJob(p: JobParameters): Boolean {
        if (p.jobId == RESUME) { Presence.resume(this, true); return false }
        if (Presence.rest(this)) return false
        Widget.plan(this)
        Widget.refresh(this)
        // Otevřená aplikace si láhev čte sama a data smí měnit jen jedna stránka.
        if (running != null || MainActivity.busy() || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return false
        params = p
        synced = false
        prompted = p.jobId == NOW
        Presence.pause(this, Presence.minutes(this)) // vlastní připojení nesmí spustit další načtení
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

    override fun onStopJob(p: JobParameters): Boolean { if (p.jobId == params?.jobId) { params = null; finish() }; return false }

    private fun finish() {
        main.removeCallbacks(end)
        ble?.close()
        ble = null
        page?.destroy()
        page = null
        if (running === this) running = null else return
        // Bez načtení se čeká dál. Po nezdařeném spojení s odstupem, aby se pokusy neopakovaly stále dokola.
        if (!synced) Presence.pause(this, if (prompted) Presence.RETRY else 0)
        params?.let { params = null; jobFinished(it, false) }
    }

    inner class Quiet(ctx: Context, link: Ble, record: Record) : Bridge(ctx, link, record) {
        @JavascriptInterface override fun background() = true
        @JavascriptInterface fun notify(id: Int, title: String, text: String, quiet: Boolean) = ui { Notices.show(this@SyncJob, id, title, text, quiet) }
        @JavascriptInterface fun done(ok: Boolean) = ui { synced = ok; finish() }
    }

    companion object {
        private const val ID = 1
        private const val NOW = 2
        private const val RESUME = 3
        private var running: SyncJob? = null

        /** Volá obrazovka, když se otevře. */
        fun stop() { running?.finish() }

        private fun jobs(ctx: Context) = ctx.getSystemService(JobScheduler::class.java)
        private fun job(ctx: Context, id: Int) = JobInfo.Builder(id, ComponentName(ctx, SyncJob::class.java))

        /** Načte hned: láhev se právě ozvala a brzy zase usne. */
        fun now(ctx: Context) {
            // Přednostní spuštění má denní limit, po jeho vyčerpání se použije běžné.
            if (jobs(ctx).schedule(job(ctx, NOW).setExpedited(true).build()) != JobScheduler.RESULT_SUCCESS)
                jobs(ctx).schedule(job(ctx, NOW).setOverrideDeadline(0).build())
        }

        fun resumeLater(ctx: Context, minutes: Int) { jobs(ctx).schedule(job(ctx, RESUME).setMinimumLatency(minutes * 60_000L).build()) }
        fun cancelResume(ctx: Context) = jobs(ctx).cancel(RESUME)

        fun schedule(ctx: Context, minutes: Int) {
            val jobs = jobs(ctx)
            if (minutes <= 0) return jobs.cancel(ID)
            val period = minutes * 60_000L
            if (jobs.getPendingJob(ID)?.intervalMillis == period) return
            jobs.schedule(job(ctx, ID).setPeriodic(period).setPersisted(true).build())
        }
    }
}
