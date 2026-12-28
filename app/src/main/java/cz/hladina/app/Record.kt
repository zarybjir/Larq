package cz.hladina.app

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Záznam komunikace v telefonu: jedna událost na řádek (JSON), přežije ukončení aplikace.
 * Drží se aktuální a předchozí soubor, dohromady nejvýš 20 MB.
 */
class Record private constructor(private val dir: File) {
    private val file = File(dir, "scan.jsonl")
    private val older = File(dir, "scan-starsi.jsonl")
    private val worker = Executors.newSingleThreadExecutor()

    fun add(e: JSONObject) {
        // Nalezená zařízení se vynechávají: patří mezi ně i cizí přístroje v okolí.
        if (e.optString("t") == "found") return
        val line = (if (e.has("ts")) e else JSONObject(e.toString()).put("ts", System.currentTimeMillis())).toString() + "\n"
        worker.execute {
            runCatching {
                if (file.length() > 10_000_000) { older.delete(); file.renameTo(older) }
                file.appendText(line)
            }
        }
    }

    fun copyTo(zip: ZipOutputStream) {
        worker.submit {
            for (f in listOf(older, file)) if (f.exists()) {
                zip.putNextEntry(ZipEntry(f.name))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }.get(60, TimeUnit.SECONDS)
    }

    companion object {
        private var one: Record? = null
        /** Jediný záznam pro celou aplikaci, zapisuje do něj obrazovka i načtení na pozadí. */
        @Synchronized fun of(ctx: Context) = one ?: Record(ctx.applicationContext.filesDir).also { one = it }
    }
}
