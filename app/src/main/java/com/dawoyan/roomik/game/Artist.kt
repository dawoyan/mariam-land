package com.dawoyan.roomik.game

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One of her drawings: simple shapes on a 100 × 100 sheet. */
class Drawing(val title: String, val shapes: JSONArray, val time: Long, val byAi: Boolean) {
    fun json(): String = JSONObject().put("title", title).put("shapes", shapes).put("time", time).put("ai", byAi).toString()

    companion object {
        fun parse(text: String): Drawing? = runCatching {
            val o = JSONObject(text)
            Drawing(o.optString("title", "Նկար"), o.getJSONArray("shapes"), o.optLong("time"), o.optBoolean("ai"))
        }.getOrNull()
    }
}

/** Draws a [Drawing] on a square, the way a child's crayon picture would look. */
@Composable
fun DrawingView(d: Drawing, modifier: Modifier = Modifier) {
    Canvas(modifier.aspectRatio(1f)) {
        val k = size.width / 100f
        drawRect(Color(0xFFFFFBF2))
        for (i in 0 until d.shapes.length()) {
            val s = d.shapes.optJSONObject(i) ?: continue
            val c = runCatching { Color(android.graphics.Color.parseColor(s.optString("c", "#333333"))) }.getOrDefault(Color.DarkGray)
            fun f(n: String) = s.optDouble(n, 0.0).toFloat() * k
            when (s.optString("t")) {
                "circle" -> drawCircle(c, f("r"), Offset(f("x"), f("y")))
                "rect" -> drawRect(c, Offset(f("x"), f("y")), Size(f("w"), f("h")))
                "line" -> drawLine(c, Offset(f("x1"), f("y1")), Offset(f("x2"), f("y2")), (s.optDouble("w", 1.5) * k).toFloat())
                "tri" -> s.optJSONArray("p")?.takeIf { it.length() >= 6 }?.let { p ->
                    drawPath(Path().apply {
                        moveTo(p.optDouble(0).toFloat() * k, p.optDouble(1).toFloat() * k)
                        lineTo(p.optDouble(2).toFloat() * k, p.optDouble(3).toFloat() * k)
                        lineTo(p.optDouble(4).toFloat() * k, p.optDouble(5).toFloat() * k); close()
                    }, c)
                }
            }
        }
    }
}

/**
 * Her own creative life in the background: now and then she draws a picture of her day and writes a thought in
 * her diary. With the phone's Gemini Nano she composes them herself; without it she still draws, from her own
 * sketchbook of shapes.
 */
object Artist {
    private fun dir(context: Context) = File(context.filesDir, "drawings").apply { mkdirs() }

    fun drawings(context: Context): List<Drawing> =
        dir(context).listFiles()?.sortedByDescending { it.name }?.mapNotNull { runCatching { Drawing.parse(it.readText()) }.getOrNull() }.orEmpty()

    fun thoughts(context: Context): List<String> {
        val prefs = context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE)
        val a = runCatching { JSONArray(prefs.getString("ai_thoughts", "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).map { a.optString(it) }.reversed()
    }

    private fun addThought(context: Context, text: String) {
        val prefs = context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE)
        val a = runCatching { JSONArray(prefs.getString("ai_thoughts", "[]")) }.getOrDefault(JSONArray())
        a.put(text)
        val keep = JSONArray(); for (i in maxOf(0, a.length() - 20) until a.length()) keep.put(a.get(i))
        prefs.edit().putString("ai_thoughts", keep.toString()).apply()
    }

    /** The on-device model's state: [FeatureStatus] AVAILABLE, DOWNLOADABLE, DOWNLOADING or UNAVAILABLE (-1: error). */
    suspend fun aiStatus(context: Context): Int {
        val st = runCatching { Generation.getClient().let { c -> try { c.checkStatus() } finally { c.close() } } }
        val code = st.getOrDefault(-1)
        com.dawoyan.roomik.Diagnostics.record(context, "ai_status=" + when (code) {
            FeatureStatus.AVAILABLE -> "available"; FeatureStatus.DOWNLOADABLE -> "downloadable"; FeatureStatus.DOWNLOADING -> "downloading"
            FeatureStatus.UNAVAILABLE -> "unavailable"; else -> "error ${st.exceptionOrNull()?.javaClass?.simpleName}: ${st.exceptionOrNull()?.message?.take(160)}"
        } + " device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        return code
    }

    /** Asks the phone to download Gemini Nano; true when it is ready afterwards. */
    suspend fun download(): Boolean = runCatching {
        val c = Generation.getClient()
        try { c.download().collect { }; c.checkStatus() == FeatureStatus.AVAILABLE } finally { c.close() }
    }.getOrDefault(false)

    /** Whether she can think with an AI now: Gemini Nano, or the game's own downloaded model. */
    suspend fun aiReady(context: Context): Boolean = Brain.available(context)

    private suspend fun ask(context: Context, prompt: String, maxOut: Int = 300): String? = Brain.ask(context, prompt, maxOut)

    /** What she would draw today: something from her life and her yard. */
    private fun theme(prefs: android.content.SharedPreferences, mind: com.dawoyan.roomik.core.Mind): Pair<String, String> {
        val recent = mind.diary.takeLast(6).joinToString(" ")
        val options = mutableListOf("house" to "Մեր տունը", "sun" to "Արևոտ օր")
        if (prefs.getBoolean("cat", false)) options += "cat" to "Իմ կատուն"
        if (prefs.getBoolean("dog", false)) options += "dog" to "Իմ շունը"
        if ("խնձոր" in recent || "բերք" in recent || prefs.getInt("pantry_apples", 0) > 0) options += "apple" to "Խնձորենին"
        if ("ջրել" in recent || prefs.getInt("pantry_veg", 0) > 0) options += "garden" to "Իմ բանջարանոցը"
        if ("պարել" in recent) options += "dance" to "Ես պարում եմ"
        return options.random()
    }

    /** Draws one picture (and writes one thought) now; returns the picture. */
    suspend fun createNow(context: Context): Drawing? {
        val prefs = context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE)
        val mind = MindStore.load(prefs)
        val name = prefs.getString("name", "")?.ifBlank { null } ?: "Mariam"
        val (theme, title) = theme(prefs, mind)
        val ai = aiReady(context)
        var shapes: JSONArray? = null
        if (ai) {
            val reply = ask(context, """You are $name, a resident who likes to draw simple crayon pictures. Draw: "$theme" (${title}).
Reply with ONLY a JSON array (no text before or after) of 8 to 25 shapes on a 100x100 sheet, y grows downwards, using:
{"t":"rect","x":..,"y":..,"w":..,"h":..,"c":"#rrggbb"}, {"t":"circle","x":..,"y":..,"r":..,"c":"#rrggbb"},
{"t":"tri","p":[x1,y1,x2,y2,x3,y3],"c":"#rrggbb"}, {"t":"line","x1":..,"y1":..,"x2":..,"y2":..,"w":2,"c":"#rrggbb"}.
Start with sky and ground, then the main things, bright colours.""", 700)
            shapes = reply?.let { r -> runCatching { JSONArray(r.substring(r.indexOf('['), r.lastIndexOf(']') + 1)) }.getOrNull() }?.takeIf { it.length() >= 4 }
            val facts = mind.diary.takeLast(8).joinToString("; ")
            ask(context, """You are $name, the resident of a small house in a game. Write ONE short diary thought (one or two sentences) in Armenian, first person, warm and personal, only about these real events of your day: $facts. Mood ${Math.round(mind.mood)} of 100. No other text.""")
                ?.trim()?.lines()?.firstOrNull { it.isNotBlank() }?.take(240)?.let { addThought(context, it) }
        }
        val d = Drawing(title, shapes ?: sketch(theme), System.currentTimeMillis(), shapes != null)
        File(dir(context), "${d.time}.json").writeText(d.json())
        dir(context).listFiles()?.sortedByDescending { it.name }?.drop(30)?.forEach { it.delete() }
        prefs.edit().putLong("last_drawing", d.time).putLong("drawing_unseen", d.time).apply()
        return d
    }

    /** Her own sketchbook: a picture made of shapes, a little different every time. */
    fun sketch(theme: String): JSONArray {
        val r = java.util.Random()
        val a = JSONArray()
        fun rect(x: Number, y: Number, w: Number, h: Number, c: String) = a.put(JSONObject().put("t", "rect").put("x", x).put("y", y).put("w", w).put("h", h).put("c", c))
        fun circle(x: Number, y: Number, rr: Number, c: String) = a.put(JSONObject().put("t", "circle").put("x", x).put("y", y).put("r", rr).put("c", c))
        fun tri(c: String, vararg p: Number) = a.put(JSONObject().put("t", "tri").put("p", JSONArray(p.toList())).put("c", c))
        fun line(x1: Number, y1: Number, x2: Number, y2: Number, c: String, w: Number = 2) = a.put(JSONObject().put("t", "line").put("x1", x1).put("y1", y1).put("x2", x2).put("y2", y2).put("w", w).put("c", c))
        rect(0, 0, 100, 70, "#BFE3F7"); rect(0, 68, 100, 32, "#7CC26A")
        val sx = 12 + r.nextInt(20); circle(sx, 14, 8, "#FFD23F")
        for (i in 0 until 8) { val an = i * Math.PI / 4; line(sx + Math.cos(an) * 10, 14 + Math.sin(an) * 10, sx + Math.cos(an) * 14, 14 + Math.sin(an) * 14, "#FFB703") }
        fun tree(x: Int, apples: Boolean) {
            rect(x - 3, 48, 6, 24, "#7A4E2D"); circle(x, 42, 14, "#3F8F3A")
            if (apples) repeat(6) { circle(x - 9 + r.nextInt(18), 34 + r.nextInt(16), 2.2, "#D62828") }
        }
        fun cat(x: Int, y: Int) {
            circle(x, y, 7, "#8D8D93"); circle(x, y - 9, 5, "#8D8D93")
            tri("#8D8D93", x - 5, y - 12, x - 3, y - 18, x - 1, y - 12); tri("#8D8D93", x + 1, y - 12, x + 3, y - 18, x + 5, y - 12)
            circle(x - 2, y - 10, 0.8, "#222222"); circle(x + 2, y - 10, 0.8, "#222222"); line(x + 7, y + 2, x + 14, y - 6, "#8D8D93", 2)
        }
        fun dog(x: Int, y: Int) {
            rect(x - 9, y - 5, 18, 9, "#B77B44"); circle(x + 10, y - 7, 5, "#B77B44"); tri("#7A4E2D", x + 8, y - 11, x + 11, y - 4, x + 6, y - 6)
            for (dx in listOf(-7, -2, 3, 7)) rect(x + dx, y + 3, 2, 6, "#B77B44"); line(x - 9, y - 4, x - 14, y - 9, "#B77B44", 2); circle(x + 12, y - 8, 0.8, "#222222")
        }
        fun house(x: Int) {
            rect(x, 44, 34, 28, "#F4D6A0"); tri("#C0392B", x - 3, 45, x + 17, 28, x + 37, 45)
            rect(x + 14, 56, 7, 16, "#8B5A2B"); rect(x + 4, 50, 7, 7, "#9ED8F0"); rect(x + 24, 50, 7, 7, "#9ED8F0")
        }
        fun girl(x: Int) {
            circle(x, 46, 4, "#F2C9A0"); tri("#E76F98", x - 6, 64, x, 50, x + 6, 64)
            line(x - 2, 64, x - 3, 71, "#5A3E2B"); line(x + 2, 64, x + 3, 71, "#5A3E2B"); line(x - 4, 54, x - 9, 49, "#F2C9A0"); line(x + 4, 54, x + 9, 49, "#F2C9A0")
            circle(x, 43, 4.5, "#3B2416"); circle(x, 46.5, 3.6, "#F2C9A0")
        }
        when (theme) {
            "house" -> { house(30 + r.nextInt(20)); tree(15, false); tree(85, r.nextBoolean()) }
            "cat" -> { house(55); cat(30, 74); circle(70, 90, 2, "#FF8FAB") }
            "dog" -> { house(55); dog(32, 78) }
            "apple" -> { tree(50, true); rect(64, 74, 12, 7, "#A0522D"); repeat(3) { circle(66 + it * 4, 73, 2, "#D62828") }; girl(30) }
            "garden" -> { for (row in 0 until 4) { rect(10, 74 + row * 6, 80, 3, "#6B4A32"); for (x in 14..86 step 8) circle(x, 73 + row * 6, 2.2, if (row % 2 == 0) "#E07A2A" else "#D62828") }; girl(80) }
            "dance" -> { girl(50); repeat(6) { val x = 15 + r.nextInt(70); val y = 20 + r.nextInt(30); circle(x, y, 1.6, "#8E44AD"); line(x + 1.5, y, x + 1.5, y - 7, "#8E44AD", 1) } }
            else -> { house(20); tree(75, false); girl(62) }
        }
        return a
    }
}
