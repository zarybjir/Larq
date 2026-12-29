package cz.hladina.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Widgety s dnešním pitím, kroky nebo obojím. Pití nepočítají: čísla jim při každém uložení předá stránka (Core.summary).
 * Kroky dodá [Steps]. Obnovu kroků a vynulování o půlnoci řídí budík, viz [plan].
 * Velikost jde měnit, podtřídy se liší obsahem a výchozí velikostí v nabídce widgetů.
 */
open class Widget : AppWidgetProvider() {
    enum class Kind { WATER, STEPS, BOTH }
    open val kind = Kind.WATER

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(ctx, kind))
        wake(this, ctx)
    }

    override fun onDisabled(ctx: Context) = plan(ctx)

    companion object {
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE)
        private val types = mapOf("2x1" to Widget21(), "2x2" to Widget22(), "3x2" to Widget(), "4x1" to Widget41(), "kroky-2x1" to StepsWidget21(), "kroky-2x2" to StepsWidget22(),
            "oboji-2x1" to BothWidget21(), "oboji-3x2" to BothWidget32(), "oboji-4x1" to BothWidget41())
        private fun number(n: Double) = String.format(Locale.forLanguageTag("cs-CZ"), "%,d", Math.round(n))

        /** Čísla umístěných widgetů daného druhu. */
        private fun placed(ctx: Context, kind: Kind) = types.values.filter { it.kind == kind }
            .flatMap { AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, it.javaClass)).toList() }.toIntArray()
        private fun update(ctx: Context, vararg kinds: Kind) {
            for (kind in kinds) placed(ctx, kind).let { if (it.isNotEmpty()) AppWidgetManager.getInstance(ctx).updateAppWidget(it, views(ctx, kind)) }
        }

        fun show(ctx: Context, data: String) {
            if (prefs(ctx).getString("data", "") == data) return
            prefs(ctx).edit().putString("data", data).apply()
            update(ctx, *Kind.values())
        }

        /** Dnešní kroky právě načtené z telefonu, null = není žádný údaj. Během dne se počet nesnižuje, jeden ze zdrojů mohl chybět. */
        fun steps(ctx: Context, count: Long?) {
            val today = LocalDate.now().toString()
            val last = runCatching { JSONObject(prefs(ctx).getString("steps", "")!!) }.getOrNull()?.takeIf { it.optString("day") == today }?.optLong("n")
            if (count != null) prefs(ctx).edit().putString("steps", JSONObject().put("day", today).put("n", maxOf(count, last ?: 0)).put("at", System.currentTimeMillis()).toString()).apply()
            update(ctx, Kind.STEPS, Kind.BOTH)
        }

        /** Odstup obnovy kroků v ms. */
        private const val EVERY = 5 * 60_000L
        /** Bez widgetu stačí ukládat denní počty, senzor je drží 10 dní. */
        private const val RARELY = 6 * 3600_000L
        /** Další pokus, když se telefon probudil se zhasnutým displejem. Po rozsvícení se kroky načtou nejpozději za tuto dobu. */
        private const val DARK = 2 * 60_000L
        private fun dark(ctx: Context) = !ctx.getSystemService(PowerManager::class.java).isInteractive
        private fun shown(ctx: Context) = placed(ctx, Kind.STEPS).isNotEmpty() || placed(ctx, Kind.BOTH).isNotEmpty()
        private fun able(ctx: Context) = Steps.live(ctx) && (shown(ctx) || Counter.state(ctx) == "on")

        /**
         * Naplánuje další obnovu. Budík telefon nebudí: spícímu telefonu počká, až se probudí sám, nejčastěji rozsvícením displeje.
         * Pravidelná obnova od Androidu (updatePeriodMillis) by telefon každou půlhodinu budila, proto je vypnutá.
         * Po restartu telefonu a po aktualizaci volá Android onUpdate, tím se budík zapne znovu.
         */
        fun plan(ctx: Context) {
            val alarms = ctx.getSystemService(AlarmManager::class.java)
            val tick = PendingIntent.getBroadcast(ctx, 2, Intent(ctx, StepsTick::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val able = able(ctx)
            if (!able && Kind.values().all { placed(ctx, it).isEmpty() }) return alarms.cancel(tick)
            val now = ZonedDateTime.now()
            val midnight = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.zone)).toMillis() + 1000
            val night = Presence.left(ctx)
            val next = if (!able) midnight else if (night > 0) (night + 60) * 1000L else if (!shown(ctx)) RARELY else if (dark(ctx)) DARK else EVERY
            alarms.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + minOf(next, midnight), tick)
        }

        /** Obnova kroků z příjemce zprávy. Odpověď nemusí přijít, příjemce ale musí včas skončit. */
        fun wake(from: BroadcastReceiver, ctx: Context) {
            val wait: PendingResult? = from.goAsync()
            val end = Runnable { wait?.finish() }
            val main = Handler(Looper.getMainLooper())
            main.postDelayed(end, 8000)
            plan(ctx)
            // Po půlnoci se vynulují denní součty, i když se nic nenačítá.
            val today = LocalDate.now().toString()
            if (prefs(ctx).getString("drawn", "") != today) { prefs(ctx).edit().putString("drawn", today).apply(); update(ctx, *Kind.values()) }
            refresh(ctx) { if (main.hasCallbacks(end)) { main.removeCallbacks(end); end.run() } }
        }

        /** Načte kroky se zavřenou aplikací, když je widget ukazuje a uživatel to povolil. V nočním klidu a pro widget se zhasnutým displejem nic nenačítá. */
        fun refresh(ctx: Context, done: () -> Unit = {}) {
            if (!able(ctx) || Presence.left(ctx) > 0 || shown(ctx) && dark(ctx)) return done()
            Steps.read(ctx, 1) { done() }
        }

        /** Nabídne umístění na plochu, false = plocha to neumí. */
        fun pin(ctx: Context, size: String) = AppWidgetManager.getInstance(ctx).let { it.isRequestPinAppWidgetSupported && it.requestPinAppWidget(ComponentName(ctx, (types[size] ?: Widget()).javaClass), null, null) }

        /** Rozložení podle místa na ploše, plocha vybere největší, které se vejde. */
        fun views(ctx: Context, kind: Kind = Kind.WATER): RemoteViews = RemoteViews(if (kind == Kind.BOTH) mapOf(
            SizeF(100f, 40f) to both(ctx, R.layout.widget_oboji_maly, tight = true), SizeF(100f, 50f) to both(ctx, R.layout.widget_oboji_maly),
            SizeF(155f, 78f) to both(ctx, R.layout.widget_oboji, tight = true), SizeF(155f, 96f) to both(ctx, R.layout.widget_oboji), SizeF(220f, 122f) to both(ctx, R.layout.widget_oboji, true),
            SizeF(260f, 40f) to both(ctx, R.layout.widget_oboji_siroky), SizeF(260f, 64f) to both(ctx, R.layout.widget_oboji_siroky, true))
        else mapOf(SizeF(100f, 40f) to one(ctx, 0, kind), SizeF(100f, 56f) to one(ctx, 1, kind), SizeF(120f, 150f) to one(ctx, 2, kind), SizeF(165f, 116f) to one(ctx, 3, kind)))

        private fun open(ctx: Context, v: RemoteViews) =
            v.setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        private fun part(value: Double?, goal: Double) = if (value != null && goal > 0) (value / goal * 1000).toInt().coerceIn(0, 1000) else 0

        /** Údaje k zobrazení, null = není známo. */
        private class Values(ctx: Context) {
            private fun read(ctx: Context, key: String) = runCatching { JSONObject(prefs(ctx).getString(key, "")!!) }.getOrNull()
            val today: LocalDate = LocalDate.now()
            val data = read(ctx, "data")
            val drunk = data?.let { if (it.optString("day") == today.toString()) it.optDouble("ml", 0.0) else 0.0 }
            val goal = data?.optDouble("goal", 0.0) ?: 0.0
            val level = data?.optDouble("level")?.takeIf { !it.isNaN() } // bez kalibrace hladina chybí
            private val walk = read(ctx, "steps")?.takeIf { it.optString("day") == today.toString() }
            val steps = walk?.optDouble("n")
            val stepGoal = data?.optDouble("steps", 0.0) ?: 0.0
            private fun clock(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).let { it.format(DateTimeFormatter.ofPattern(if (it.toLocalDate() == today) "H:mm" else "d. M.")) }
            fun levelText(gap: String) = if (level == null) "" else "V láhvi ${number(level)}\u00a0ml$gap${clock(data!!.optLong("at"))}"
            val stepsText = if (walk == null) "" else "Stav v\u00a0${clock(walk.optLong("at"))}"

            fun bottle(v: RemoteViews) {
                val part = if (level == null) 0.0 else (level / data!!.optDouble("capacity", 1.0)).coerceIn(0.0, 1.0)
                // Obrázek je vysoký 166 dílků, voda v něm sahá 6 až 130 dílků nad spodní okraj.
                // Prázdná je 1, ne 0: nově vytvořený obrázek má úroveň 0 a nastavení téže hodnoty by nic nepřekreslilo.
                v.setInt(R.id.bottle, "setImageLevel", if (part > 0) ((6 + 124 * part) / 166 * 10000).toInt() else 1)
                v.setContentDescription(R.id.bottle, if (level == null) "Hladina není známá" else "V láhvi ${number(level)} ml")
            }
        }

        /** Pití i kroky. more = i láhev s hladinou, v širokém rozložení i cíle. tight = menší písmo a mezery pro nízké místo. */
        private fun both(ctx: Context, layout: Int, more: Boolean = false, tight: Boolean = false): RemoteViews {
            val v = RemoteViews(ctx.packageName, layout)
            val d = Values(ctx)
            open(ctx, v)
            v.setTextViewText(R.id.water, d.drunk?.let { number(it) } ?: "–")
            v.setTextViewText(R.id.steps, d.steps?.let { number(it) } ?: "–")
            v.setProgressBar(R.id.water_bar, 1000, part(d.drunk, d.goal), false)
            v.setProgressBar(R.id.steps_bar, 1000, part(d.steps, d.stepGoal), false)
            v.setContentDescription(R.id.water_part, if (d.drunk == null) "Pití není známé" else "Vypito ${number(d.drunk)} z ${number(d.goal)} ml")
            v.setContentDescription(R.id.steps_part, if (d.steps == null) "Kroky nejsou známé" else "Kroky ${number(d.steps)}" + if (d.stepGoal > 0) " z ${number(d.stepGoal)}" else "")
            if (tight) {
                val small = layout == R.layout.widget_oboji_maly
                fun px(dp: Int) = (dp * ctx.resources.displayMetrics.density).toInt()
                v.setViewPadding(android.R.id.background, px(10), px(if (small) 2 else 6), px(10), px(if (small) 2 else 6))
                v.setViewLayoutMargin(R.id.steps_part, RemoteViews.MARGIN_TOP, if (small) 2f else 4f, TypedValue.COMPLEX_UNIT_DIP)
                for (id in listOf(R.id.water, R.id.steps)) v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_DIP, if (small) 13f else 17f)
                if (!small) for (id in listOf(R.id.water_bar, R.id.steps_bar)) v.setViewLayoutMargin(id, RemoteViews.MARGIN_TOP, 3f, TypedValue.COMPLEX_UNIT_DIP)
            }
            if (layout == R.layout.widget_oboji_maly) return v
            v.setTextViewText(R.id.water_goal, if (d.goal > 0) "z ${number(d.goal)}\u00a0ml" else "")
            v.setTextViewText(R.id.steps_goal, if (d.stepGoal > 0) "z ${number(d.stepGoal)}" else "")
            if (layout == R.layout.widget_oboji_siroky) {
                for (id in listOf(R.id.water_goal, R.id.steps_goal)) v.setViewVisibility(id, if (more) View.VISIBLE else View.GONE)
                return v
            }
            v.setViewVisibility(R.id.bottle, if (more) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.level, d.levelText(", "))
            v.setViewVisibility(R.id.level, if (more && d.level != null) View.VISIBLE else View.GONE)
            d.bottle(v)
            return v
        }

        /** Jen pití, nebo jen kroky. size: 0 jen číslo, 1 číslo a cíl, 2 vše v úzkém, 3 vše. */
        private fun one(ctx: Context, size: Int, kind: Kind): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            val d = Values(ctx)
            val walk = kind == Kind.STEPS
            val full = size >= 2
            open(ctx, v)
            if (size == 2) {
                v.setInt(R.id.level, "setMaxLines", 3)
                v.setViewLayoutWidth(R.id.bottle, 40f, TypedValue.COMPLEX_UNIT_DIP)
                v.setTextViewTextSize(R.id.goal, TypedValue.COMPLEX_UNIT_DIP, 12f)
            }
            if (!full) {
                val p = (8 * ctx.resources.displayMetrics.density).toInt()
                val side = if (size == 0) p else p * 2
                v.setViewPadding(android.R.id.background, side, p, side, p)
                v.setViewLayoutWidth(R.id.bottle, 24f, TypedValue.COMPLEX_UNIT_DIP)
                v.setViewLayoutHeight(R.id.drunk, 24f, TypedValue.COMPLEX_UNIT_DIP)
                v.setTextViewTextSize(R.id.goal, TypedValue.COMPLEX_UNIT_DIP, 12f)
                if (size == 0) v.setViewVisibility(R.id.goal, View.GONE)
            }
            val value = if (walk) d.steps else d.drunk
            val goal = if (walk) d.stepGoal else d.goal
            val text = if (walk) d.stepsText else d.levelText(if (size == 2) "\n" else ", ")
            v.setTextViewText(R.id.drunk, value?.let { number(it) } ?: "–")
            v.setTextViewText(R.id.goal, when {
                walk && value == null && Steps.state(ctx) == "none" -> "Kroky nejsou dostupné"
                walk && value == null && Steps.state(ctx) == "ask" -> "Zapněte kroky v\u00a0aplikaci"
                d.data == null -> "Otevřete aplikaci"
                walk -> if (goal > 0) "z ${number(goal)}\u00a0kroků" else "kroků"
                else -> "z ${number(goal)}\u00a0ml"
            })
            v.setProgressBar(R.id.bar, 1000, part(value, goal), false)
            v.setViewVisibility(R.id.bar, if (full && d.data != null) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.level, text)
            v.setViewVisibility(R.id.level, if (full && text != "") View.VISIBLE else View.GONE)
            if (walk) {
                v.setImageViewResource(R.id.bottle, R.drawable.widget_kroky)
                v.setContentDescription(R.id.bottle, "Kroky")
                v.setColorStateList(R.id.bar, "setProgressTintList", R.color.move)
            } else d.bottle(v)
            return v
        }
    }
}

/** Budík pro obnovu kroků, viz [Widget.plan]. */
class StepsTick : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = Widget.wake(this, ctx)
}

class Widget21 : Widget()
class Widget22 : Widget()
class Widget41 : Widget()
open class StepsWidget21 : Widget() { override val kind = Kind.STEPS }
class StepsWidget22 : StepsWidget21()
open class BothWidget21 : Widget() { override val kind = Kind.BOTH }
class BothWidget32 : BothWidget21()
class BothWidget41 : BothWidget21()
