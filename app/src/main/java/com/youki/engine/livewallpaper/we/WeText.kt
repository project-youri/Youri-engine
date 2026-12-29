package com.youki.engine.livewallpaper.we

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import java.util.Calendar

/** Produces the string of a Wallpaper Engine text layer. */
interface TextSource {
    /** After how many ms the text may have changed. */
    val intervalMs: Long
    fun text(now: Calendar): String
}

/**
 * A text layer's SceneScript is JavaScript and the wallpaper has no JS engine. The scripts that creators
 * actually share are a handful of families (clock, date, weekday), so we recognise those and run native
 * equivalents. Their options come from `createScriptProperties()` defaults, overridden by the scene
 * (`scriptproperties`, which can be bound to the user's properties – e.g. the 12h/24h switch).
 */
object WeTextScripts {
    private val blockRe = Regex("""\.add(\w+)\(\{""")
    private val nameRe = Regex("""name:\s*['"]([^'"]+)['"]""")
    private val valueRe = Regex("""\bvalue:\s*(true|false|'[^']*'|"[^"]*"|-?\d+(?:\.\d+)?)""")
    private val dashRe = Regex("""=\s*["']-["']\s*\+""")

    private val MONTH_FULL = arrayOf("January", "February", "March", "April", "May", "June", "July",
        "August", "September", "October", "November", "December")
    private val MONTH_ABBR = arrayOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    private val DAY_FULL = arrayOf("SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY")
    private val DAY_ABBR = arrayOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")

    /** Defaults declared inside the script itself. */
    fun defaults(script: String): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val starts = blockRe.findAll(script).map { it.range.first }.toList()
        for ((i, st) in starts.withIndex()) {
            val chunk = script.substring(st, if (i + 1 < starts.size) starts[i + 1] else script.length)
            val name = nameRe.find(chunk)?.groupValues?.get(1) ?: continue
            val v = valueRe.find(chunk)?.groupValues?.get(1) ?: continue
            out[name] = when {
                v == "true" -> true
                v == "false" -> false
                v.startsWith("'") || v.startsWith("\"") -> v.substring(1, v.length - 1)
                else -> v.toDouble()
            }
        }
        return out
    }

    /**
     * @param prop the scene's value of a script property (already resolved against user properties), or null.
     * The script is run by [WeJs]; when it uses something the interpreter cannot do, a native clock/date
     * equivalent is tried, and finally null (the caller shows the static text and reports it).
     */
    fun create(script: String, prop: (String) -> Any?): TextSource? = runScript(script, prop) ?: createFamily(script, prop)

    private fun runScript(script: String, prop: (String) -> Any?): TextSource? = try {
        val js = WeJs.compile(script)
        if (!js.hasFunction("update")) null else {
            val props = js.properties()
            if (props != null) for (k in props.keys.toList()) prop(k)?.let { props[k] = WeJs.fromJson(it) }
            js.call("update", "")                                   // a dry run: refuse scripts that fail right away
            object : TextSource {
                override val intervalMs = 1000L
                private var last = ""
                override fun text(now: Calendar): String {
                    js.setNow(now)
                    last = try { WeJs.stringify(js.call("update", last)) } catch (_: Throwable) { last }
                    return last
                }
            }
        }
    } catch (_: Throwable) { null }

    private fun createFamily(script: String, prop: (String) -> Any?): TextSource? {
        val d = defaults(script)
        fun p(name: String): Any? = prop(name) ?: d[name]
        fun bool(name: String, def: Boolean): Boolean = when (val v = p(name)) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v == "true" || v == "1"
            else -> def
        }
        fun str(name: String, def: String) = p(name)?.toString() ?: def
        fun int(name: String, def: Int) = p(name)?.toString()?.toDoubleOrNull()?.toInt() ?: def

        return when {
            script.contains("getHours") -> {
                val h24 = bool("use24hFormat", true); val secs = bool("showSeconds", false)
                val delim = str("delimiter", ":"); val dashes = dashRe.containsMatchIn(script)
                object : TextSource {
                    override val intervalMs = 1000L
                    override fun text(now: Calendar): String {
                        var h = now.get(Calendar.HOUR_OF_DAY)
                        if (!h24) { h %= 12; if (h == 0) h = 12 }
                        val hh = "%02d".format(h); val mm = "%02d".format(now.get(Calendar.MINUTE))
                        var v = if (dashes) "-$hh$delim$mm-" else "$hh$delim$mm"
                        if (secs) v += delim + "%02d".format(now.get(Calendar.SECOND))
                        return v
                    }
                }
            }
            script.contains("getDay()") || script.contains("getDate()") || script.contains("getFullYear") -> {
                val showDay = bool("showDay", true)
                val delim = if (bool("useDelimiter", false)) str("addDelimiter", "/") else " "
                val months = if (int("monthFormat", 1) == 3) MONTH_FULL else if (int("monthFormat", 1) == 2) MONTH_ABBR else null
                val full = int("dayFormat", 1) == 2
                object : TextSource {
                    override val intervalMs = 60_000L
                    override fun text(now: Calendar): String {
                        if (showDay) {
                            val name = (if (full) DAY_FULL else DAY_ABBR)[now.get(Calendar.DAY_OF_WEEK) - 1]
                            return name.toCharArray().joinToString(" ")          // the scripts space the letters out
                        }
                        val mi = now.get(Calendar.MONTH)
                        val m = months?.get(mi) ?: (mi + 1).toString()
                        return now.get(Calendar.DAY_OF_MONTH).toString() + delim + m + delim + now.get(Calendar.YEAR)
                    }
                }
            }
            else -> null
        }
    }
}

/** Draws text into a bitmap (white; the layer's colour tints it). */
object WeTextRender {
    fun render(
        text: String, face: Typeface?, pointSize: Float, align: String,
        boxW: Float, boxH: Float, padding: Float, ps: Float
    ): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = -1
            textSize = (pointSize * ps).coerceAtLeast(1f)
            if (face != null) typeface = face
        }
        val lines = text.split('\n')
        val fm = paint.fontMetrics
        val lineH = fm.descent - fm.ascent
        val textW = lines.maxOf { paint.measureText(it) }
        val pad = padding * ps
        val w = maxOf(boxW * ps, textW + 2 * pad).toInt().coerceIn(8, 4096)
        val h = maxOf(boxH * ps, lineH * lines.size + 2 * pad).toInt().coerceIn(8, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val top = (h - lineH * lines.size) / 2f
        for ((i, line) in lines.withIndex()) {
            val lw = paint.measureText(line)
            val x = when (align) { "left" -> pad; "right" -> w - pad - lw; else -> (w - lw) / 2f }
            c.drawText(line, x, top + i * lineH - fm.ascent, paint)
        }
        return bmp
    }
}
