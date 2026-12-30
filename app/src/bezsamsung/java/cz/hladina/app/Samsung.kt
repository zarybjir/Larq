package cz.hladina.app

import android.app.Activity
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Sestavení bez Samsung Health Data SDK. Skutečné čtení je v app/src/samsung, obě verze musí mít stejné funkce. */
object Samsung {
    fun info(ctx: Context) = JSONObject().put("state", "none").put("steps", false).put("moves", false)
    fun steps(ctx: Context) = false
    fun moves(ctx: Context) = false
    fun connect(activity: Activity, done: (String?) -> Unit) = done("Tato verze čtení ze Samsung Health neobsahuje.")
    fun disconnect(ctx: Context) {}
    fun readSteps(ctx: Context, days: Int, done: (Map<String, Long>, Throwable?) -> Unit) = done(emptyMap(), null)
    fun readMoves(ctx: Context, from: Instant, done: (JSONArray, Throwable?) -> Unit) = done(JSONArray(), null)
}
