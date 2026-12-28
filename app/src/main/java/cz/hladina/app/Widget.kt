package cz.hladina.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Widget s láhví a dnešním pitím. Nic nepočítá: čísla mu při každém uložení předá stránka (Core.summary).
 * Pravidelná obnova je jen kvůli půlnoci, kdy se součet vynuluje i bez spuštění stránky.
 * Velikost jde měnit, podtřídy se liší jen výchozí velikostí v nabídce widgetů.
 */
open class Widget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) = manager.updateAppWidget(ids, views(ctx))

    companion object {
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE)
        private val sizes = mapOf("2x1" to Widget21::class.java, "2x2" to Widget22::class.java, "3x2" to Widget::class.java, "4x1" to Widget41::class.java)
        private fun number(n: Double) = String.format(Locale.forLanguageTag("cs-CZ"), "%,d", Math.round(n))

        fun show(ctx: Context, data: String) {
            if (prefs(ctx).getString("data", "") == data) return
            prefs(ctx).edit().putString("data", data).apply()
            for (type in sizes.values) AppWidgetManager.getInstance(ctx).updateAppWidget(ComponentName(ctx, type), views(ctx))
        }

        /** Nabídne umístění na plochu, false = plocha to neumí. */
        fun pin(ctx: Context, size: String) = AppWidgetManager.getInstance(ctx).let { it.isRequestPinAppWidgetSupported && it.requestPinAppWidget(ComponentName(ctx, sizes[size] ?: Widget::class.java), null, null) }

        fun views(ctx: Context): RemoteViews = RemoteViews(mapOf(
            SizeF(100f, 40f) to one(ctx, 0), SizeF(100f, 56f) to one(ctx, 1), SizeF(120f, 150f) to one(ctx, 2), SizeF(165f, 116f) to one(ctx, 3)))

        /** size: 0 jen číslo, 1 číslo a cíl, 2 vše v úzkém, 3 vše. */
        private fun one(ctx: Context, size: Int): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            val full = size >= 2
            if (size == 2) {
                v.setInt(R.id.level, "setMaxLines", 3)
                v.setViewLayoutWidth(R.id.bottle, 40f, TypedValue.COMPLEX_UNIT_DIP)
                v.setTextViewTextSize(R.id.goal, TypedValue.COMPLEX_UNIT_DIP, 12f)
            }
            v.setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            if (!full) {
                val p = (8 * ctx.resources.displayMetrics.density).toInt()
                v.setViewPadding(android.R.id.background, p * 2, p, p * 2, p)
                v.setViewLayoutWidth(R.id.bottle, 24f, TypedValue.COMPLEX_UNIT_DIP)
                v.setViewLayoutHeight(R.id.drunk, 24f, TypedValue.COMPLEX_UNIT_DIP)
                v.setTextViewTextSize(R.id.goal, TypedValue.COMPLEX_UNIT_DIP, 12f)
                if (size == 0) v.setViewVisibility(R.id.goal, View.GONE)
            }
            val d = runCatching { JSONObject(prefs(ctx).getString("data", "")!!) }.getOrNull()
            val today = LocalDate.now()
            val drunk = if (d != null && d.optString("day") == today.toString()) d.optDouble("ml", 0.0) else 0.0
            val goal = d?.optDouble("goal", 0.0) ?: 0.0
            v.setTextViewText(R.id.drunk, if (d == null) "–" else number(drunk))
            v.setTextViewText(R.id.goal, if (d == null) "Otevřete aplikaci" else "z ${number(goal)}\u00a0ml")
            v.setProgressBar(R.id.bar, 1000, if (goal > 0) (drunk / goal * 1000).toInt().coerceIn(0, 1000) else 0, false)
            v.setViewVisibility(R.id.bar, if (full && d != null) View.VISIBLE else View.GONE)
            val level = d?.optDouble("level") ?: Double.NaN // bez kalibrace hladina chybí
            val part = if (level.isNaN()) 0.0 else (level / d!!.optDouble("capacity", 1.0)).coerceIn(0.0, 1.0)
            // Obrázek je vysoký 166 dílků, voda v něm sahá 6 až 130 dílků nad spodní okraj.
            // Prázdná je 1, ne 0: nově vytvořený obrázek má úroveň 0 a nastavení téže hodnoty by nic nepřekreslilo.
            v.setInt(R.id.bottle, "setImageLevel", if (part > 0) ((6 + 124 * part) / 166 * 10000).toInt() else 1)
            var text = ""
            if (!level.isNaN()) {
                val at = Instant.ofEpochMilli(d!!.optLong("at")).atZone(ZoneId.systemDefault())
                text = "V láhvi ${number(level)}\u00a0ml" + (if (size == 2) "\n" else ", ") + at.format(DateTimeFormatter.ofPattern(if (at.toLocalDate() == today) "H:mm" else "d. M."))
            }
            v.setTextViewText(R.id.level, text)
            v.setViewVisibility(R.id.level, if (full && text != "") View.VISIBLE else View.GONE)
            v.setContentDescription(R.id.bottle, if (level.isNaN()) "Hladina není známá" else "V láhvi ${number(level)} ml")
            return v
        }
    }
}

class Widget21 : Widget()
class Widget22 : Widget()
class Widget41 : Widget()
