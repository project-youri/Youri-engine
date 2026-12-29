package com.youki.engine.livewallpaper.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * "React to motion": the wallpaper itself shifts a little as the phone is tilted. [strength] = how far it slides,
 * [sensitivity] = how little tilt (or shake) is needed to reach that.
 */
data class MotionSettings(val mode: String = DISABLED, val strength: Float = 0.5f, val sensitivity: Float = 0.5f) {
    companion object {
        const val DISABLED = "DISABLED"
        const val DEVICE = "DEVICE"
    }
}

/**
 * Something placed ON TOP of the wallpaper: a ready-made effect (blur, vignette), a GIF / picture, or a real
 * Android widget. Overlays are drawn after everything else, so motion, colour tuning, speed and the wallpaper's
 * own alignment never touch them – only a "blur" effect looks at the wallpaper behind it.
 *
 * Position: [x], [y] = centre as a fraction of the screen (0..1, y from the top); [scale] and [rotation] as in Free
 * mode; effects also have a region ([regionW] × [regionH] of the screen at scale 1).
 */
data class OverlayItem(
    val id: String,
    val type: String,                 // EFFECT | MEDIA | WIDGET
    val kind: String,                 // see Overlays.KINDS
    val src: String = "",             // MEDIA: file in app storage
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val regionW: Float = 1f,
    val regionH: Float = 1f,
    val opacity: Float = 1f,
    val intensity: Float = 0.5f,      // effect strength / blur radius
    val color: String = "#FFFFFFFF",
    val text: String = "",            // WIDGET text / format
    val sizePct: Float = 0.3f,        // MEDIA / WIDGET base size as a fraction of the screen's short side
    val visible: Boolean = true,
    /** Real widgets only: the widget's own width / height as a fraction of the screen's short side (0 = not set yet). */
    val boxW: Float = 0f,
    val boxH: Float = 0f,
    /**
     * Landscape's own copy of everything in [Layout]. Items are given one the moment they are created / loaded
     * ([withOwnLandscape]), so from then on portrait and landscape never touch each other. (null only on an item
     * that has not been through that yet: it then reads the portrait values.)
     */
    val land: Layout? = null
) {
    /**
     * Everything that belongs to ONE orientation: where it is, how big, how visible, whether it is on at all,
     * and its strength / colour. Portrait and landscape each have a full set.
     */
    data class Layout(
        val x: Float, val y: Float, val scale: Float, val rotation: Float,
        val regionW: Float, val regionH: Float, val opacity: Float,
        val sizePct: Float, val boxW: Float, val boxH: Float,
        val visible: Boolean, val intensity: Float, val color: String
    )

    fun portraitLayout() = Layout(x, y, scale, rotation, regionW, regionH, opacity, sizePct, boxW, boxH, visible, intensity, color)

    /** The same item, with landscape detached from portrait (a copy of the portrait values, then fully independent). */
    fun withOwnLandscape(): OverlayItem = if (land != null) this else copy(land = portraitLayout())

    fun layout(landscape: Boolean): Layout = if (landscape) (land ?: portraitLayout()) else portraitLayout()

    /** The item as it must be drawn on a [landscape] / portrait screen (its fields = that screen's layout). */
    fun resolved(landscape: Boolean): OverlayItem {
        val l = land
        return if (landscape && l != null)
            copy(x = l.x, y = l.y, scale = l.scale, rotation = l.rotation, regionW = l.regionW, regionH = l.regionH,
                opacity = l.opacity, sizePct = l.sizePct, boxW = l.boxW, boxH = l.boxH,
                visible = l.visible, intensity = l.intensity, color = l.color, land = null)
        else this
    }

    /** Changes the layout of one orientation only; the other one is never touched. */
    fun withLayout(landscape: Boolean, f: (Layout) -> Layout): OverlayItem {
        if (landscape) return copy(land = f(layout(true)))
        val l = f(portraitLayout())
        return copy(x = l.x, y = l.y, scale = l.scale, rotation = l.rotation, regionW = l.regionW, regionH = l.regionH,
            opacity = l.opacity, sizePct = l.sizePct, boxW = l.boxW, boxH = l.boxH,
            visible = l.visible, intensity = l.intensity, color = l.color)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("type", type); put("kind", kind); put("src", src)
        put("x", x.toDouble()); put("y", y.toDouble()); put("scale", scale.toDouble()); put("rot", rotation.toDouble())
        put("rw", regionW.toDouble()); put("rh", regionH.toDouble())
        put("op", opacity.toDouble()); put("int", intensity.toDouble())
        put("color", color); put("text", text); put("size", sizePct.toDouble()); put("vis", visible)
        put("bw", boxW.toDouble()); put("bh", boxH.toDouble())
        land?.let { l ->
            put("land", JSONObject().apply {
                put("x", l.x.toDouble()); put("y", l.y.toDouble()); put("scale", l.scale.toDouble()); put("rot", l.rotation.toDouble())
                put("rw", l.regionW.toDouble()); put("rh", l.regionH.toDouble()); put("op", l.opacity.toDouble())
                put("size", l.sizePct.toDouble()); put("bw", l.boxW.toDouble()); put("bh", l.boxH.toDouble())
                put("vis", l.visible); put("int", l.intensity.toDouble()); put("color", l.color)
            })
        }
    }

    companion object {
        const val EFFECT = "EFFECT"
        const val MEDIA = "MEDIA"
        const val WIDGET = "WIDGET"

        fun fromJson(o: JSONObject): OverlayItem {
            val vis = o.optBoolean("vis", true)
            val inten = o.optDouble("int", 0.5).toFloat().coerceIn(0f, 1f)
            val col = o.optString("color", "#FFFFFFFF")
            val item = OverlayItem(
                id = o.optString("id"), type = o.optString("type", EFFECT), kind = o.optString("kind"), src = o.optString("src"),
                x = o.optDouble("x", 0.5).toFloat().coerceIn(-0.5f, 1.5f), y = o.optDouble("y", 0.5).toFloat().coerceIn(-0.5f, 1.5f),
                scale = o.optDouble("scale", 1.0).toFloat().coerceIn(0.05f, 8f), rotation = o.optDouble("rot", 0.0).toFloat(),
                regionW = o.optDouble("rw", 1.0).toFloat().coerceIn(0.05f, 3f), regionH = o.optDouble("rh", 1.0).toFloat().coerceIn(0.05f, 3f),
                opacity = o.optDouble("op", 1.0).toFloat().coerceIn(0f, 1f), intensity = inten,
                color = col,
                text = o.optString("text"), sizePct = o.optDouble("size", 0.3).toFloat().coerceIn(0.03f, 2f), visible = vis,
                boxW = o.optDouble("bw", 0.0).toFloat().coerceIn(0f, 4f), boxH = o.optDouble("bh", 0.0).toFloat().coerceIn(0f, 6f),
                land = o.optJSONObject("land")?.let { l ->
                    Layout(
                        x = l.optDouble("x", 0.5).toFloat().coerceIn(-0.5f, 1.5f), y = l.optDouble("y", 0.5).toFloat().coerceIn(-0.5f, 1.5f),
                        scale = l.optDouble("scale", 1.0).toFloat().coerceIn(0.05f, 8f), rotation = l.optDouble("rot", 0.0).toFloat(),
                        regionW = l.optDouble("rw", 1.0).toFloat().coerceIn(0.05f, 3f), regionH = l.optDouble("rh", 1.0).toFloat().coerceIn(0.05f, 3f),
                        opacity = l.optDouble("op", 1.0).toFloat().coerceIn(0f, 1f), sizePct = l.optDouble("size", 0.3).toFloat().coerceIn(0.03f, 2f),
                        boxW = l.optDouble("bw", 0.0).toFloat().coerceIn(0f, 4f), boxH = l.optDouble("bh", 0.0).toFloat().coerceIn(0f, 6f),
                        visible = l.optBoolean("vis", vis), intensity = l.optDouble("int", inten.toDouble()).toFloat().coerceIn(0f, 1f),
                        color = l.optString("color", col)
                    )
                }
            )
            return item.withOwnLandscape()          // older saves: landscape stops following portrait from now on
        }
    }
}

/** The "extras" of one wallpaper: motion reaction + overlays. Stored as one JSON string (never throws when reading). */
/**
 * [effectsEnabled] / [effectsEnabledLand] = the on/off switch of the whole "Effects, GIFs & widgets" section for
 * portrait / landscape (the items keep their settings).
 */
data class Extras(
    val motion: MotionSettings = MotionSettings(),
    val overlays: List<OverlayItem> = emptyList(),
    val effectsEnabled: Boolean = true,
    val effectsEnabledLand: Boolean = effectsEnabled
) {
    fun effectsOn(landscape: Boolean) = if (landscape) effectsEnabledLand else effectsEnabled

    fun toJson(): String = JSONObject().apply {
        put("motion", JSONObject().put("mode", motion.mode).put("strength", motion.strength.toDouble()).put("sens", motion.sensitivity.toDouble()))
        put("overlays", JSONArray().apply { overlays.forEach { put(it.toJson()) } })
        put("effectsEnabled", effectsEnabled); put("effectsEnabledLand", effectsEnabledLand)
    }.toString()

    companion object {
        fun fromJson(json: String?): Extras {
            if (json.isNullOrBlank()) return Extras()
            return try {
                val o = JSONObject(json)
                val m = o.optJSONObject("motion")
                val list = ArrayList<OverlayItem>()
                o.optJSONArray("overlays")?.let { a ->
                    for (i in 0 until minOf(a.length(), 24)) a.optJSONObject(i)?.let { list.add(OverlayItem.fromJson(it)) }
                }
                Extras(
                    MotionSettings(m?.optString("mode", MotionSettings.DISABLED)?.takeIf { it == MotionSettings.DEVICE } ?: MotionSettings.DISABLED,
                        (m?.optDouble("strength", 0.5) ?: 0.5).toFloat().coerceIn(0f, 1f),
                        (m?.optDouble("sens", 0.5) ?: 0.5).toFloat().coerceIn(0f, 1f)),
                    list.filter { it.id.isNotBlank() && it.kind.isNotBlank() && (it.type != OverlayItem.EFFECT || it.kind in Overlays.EFFECTS) && (it.type != OverlayItem.WIDGET || it.kind == "appwidget") },
                    o.optBoolean("effectsEnabled", true),
                    o.optBoolean("effectsEnabledLand", o.optBoolean("effectsEnabled", true))
                )
            } catch (_: Throwable) { Extras() }
        }
    }
}

/** The catalogue of ready-made things the editor offers. */
object Overlays {
    val EFFECTS = listOf("blur", "vignette")      // rain was removed: old saved rain items are dropped when loading
    fun newId() = java.lang.Long.toString(System.nanoTime(), 36)
}
