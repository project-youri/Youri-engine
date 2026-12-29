package com.youki.engine.livewallpaper.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Audio visualizer settings of ONE wallpaper (each wallpaper keeps its own, like every other setting).
 *
 * Everything about the SHAPE is an exact number in pixels — never a percentage — because the user
 * asked for exact control: number of bars, width of a bar, gap between bars, how tall they can grow.
 * The bars are FLAT (rectangular, square tops).
 *
 * Moving and scaling the whole visualizer is done by hand with two fingers (editor preview, or on the
 * home screen), so the position is stored separately for portrait and landscape, like the video's
 * Free transform.
 *
 * Stored as one JSON string in a single database column, so adding a new option later never needs a
 * new column or a migration.
 */
/**
 * One ROW of bars in the FREE layout — a whole strip placed on the wallpaper like a single element.
 * You move it, turn it a full 360°, make it longer/shorter and taller/shorter, and choose how many
 * bars it holds. The spectrum is spread over the row automatically (bass at one end, treble at the other).
 *
 *  x, y        centre of the row's rectangle (fractions of the screen; y counted from the BOTTOM)
 *  lengthPx    size along the row           heightPx  how far a bar can grow
 *  rotationDeg 0..360, counter-clockwise, around the centre
 */
data class VizRow(
    val id: Int,
    val x: Float = 0.5f,
    val y: Float = 0.2f,
    val count: Int = 24,
    val lengthPx: Int = 600,
    val heightPx: Int = 300,
    val gapPx: Int = 6,
    val rotationDeg: Float = 0f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("x", x.toDouble()); put("y", y.toDouble()); put("n", count)
        put("l", lengthPx); put("h", heightPx); put("g", gapPx); put("r", rotationDeg.toDouble())
    }

    companion object {
        const val MAX_SIZE_PX = 20000
        const val MAX_COUNT = 512
        fun fromJson(o: JSONObject, fallbackId: Int) = VizRow(
            id = o.optInt("id", fallbackId),
            x = o.optDouble("x", 0.5).toFloat().coerceIn(-1f, 2f),
            y = o.optDouble("y", 0.2).toFloat().coerceIn(-1f, 2f),
            count = o.optInt("n", 24).coerceIn(1, MAX_COUNT),
            lengthPx = o.optInt("l", 600).coerceIn(1, MAX_SIZE_PX),
            heightPx = o.optInt("h", 300).coerceIn(1, MAX_SIZE_PX),
            gapPx = o.optInt("g", 6).coerceIn(0, MAX_SIZE_PX),
            rotationDeg = normDeg(o.optDouble("r", 0.0).toFloat())
        )
        fun normDeg(d: Float): Float { val m = d % 360f; return if (m < 0f) m + 360f else m }
    }
}

data class VisualizerSettings(
    val enabled: Boolean = false,

    // ── Layout ──────────────────────────────────────────────────────────────
    val layout: String = LAYOUT_GRID,           // GRID (evenly spaced) | FREE (each bar placed by hand)
    val rows: List<VizRow> = emptyList(),       // used when layout == FREE
    val rotation: Float = 0f,                   // GRID layout: turn the whole strip 0..360°
    val merge: Boolean = false,                 // bars touch each other: no gaps at all
    val reflect: Boolean = false,               // a fading mirror image of the bars under their floor
    val mirror: Boolean = false,                // folded: the same rhythm on the left and the right (bass in the middle)
    val fillMode: String = FILL_COLOR,          // COLOR (solid/gradient) | ALBUM (song cover) | IMAGE (own picture)
    val imageUri: String = "",                  // picture used when fillMode == IMAGE

    // ── Shape (px) ──────────────────────────────────────────────────────────
    val barCount: Int = 32,          // 1..256
    val barWidthPx: Int = 24,        // 1..400
    val gapPx: Int = 8,              // 0..200   (0 = bars touch = "merged")
    val maxHeightPx: Int = 320,      // 10..3000 how tall a bar grows at full volume
    val minHeightPx: Int = 4,        // 0..500   bar height at silence (0 = invisible)

    // ── Placement ───────────────────────────────────────────────────────────
    val placement: String = PLACEMENT_BOTTOM,   // TOP | BOTTOM | BOTH
    val edgeDistancePx: Int = 0,                // distance from the screen edge, px

    // ── Color ───────────────────────────────────────────────────────────────
    val colorMode: String = COLOR_GRADIENT,     // SOLID | GRADIENT
    val colorStart: String = "#FFFFFFFF",       // base of the bar  (and the only color in SOLID)
    val colorEnd: String = "#FF00E5FF",         // tip of a full-height bar (GRADIENT)
    val opacity: Float = 1f,                    // 0..1   ("transparent colors")

    // ── Audio response ──────────────────────────────────────────────────────
    val sensitivity: Float = 1f,     // 0.2..4
    val smoothing: Float = 0.6f,     // 0..0.95  (higher = bars fall slower)

    // ── Hand placement: portrait, then landscape (fractions of the screen; scale multiplier) ──
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
    val offsetXLandscape: Float = 0f,
    val offsetYLandscape: Float = 0f,
    val scaleLandscape: Float = 1f,

    /** While on, two fingers on the HOME SCREEN move/scale the visualizer (off by default). */
    val editOnHome: Boolean = true
) {

    val isFree: Boolean get() = layout == LAYOUT_FREE

    /** Number of spectrum bands the audio engine must produce for the current layout. */
    val bandCount: Int get() = if (isFree) FREE_BANDS else barCount

    fun nextRowId(): Int = (rows.maxOfOrNull { it.id } ?: 0) + 1

    fun updateRow(id: Int, t: (VizRow) -> VizRow): VisualizerSettings =
        copy(rows = rows.map { if (it.id == id) t(it) else it })

    /** Position of the visualizer for the given screen orientation. */
    data class Placement(val offsetX: Float, val offsetY: Float, val scale: Float)

    fun placementFor(orientation: WallpaperConfig.Orientation): Placement = when (orientation) {
        WallpaperConfig.Orientation.PORTRAIT -> Placement(offsetX, offsetY, scale)
        WallpaperConfig.Orientation.LANDSCAPE -> Placement(offsetXLandscape, offsetYLandscape, scaleLandscape)
    }

    fun withPlacement(orientation: WallpaperConfig.Orientation, p: Placement): VisualizerSettings =
        when (orientation) {
            WallpaperConfig.Orientation.PORTRAIT -> copy(offsetX = p.offsetX, offsetY = p.offsetY, scale = p.scale)
            WallpaperConfig.Orientation.LANDSCAPE ->
                copy(offsetXLandscape = p.offsetX, offsetYLandscape = p.offsetY, scaleLandscape = p.scale)
        }

    /** Applies a two-finger gesture. dx/dy are fractions of the screen (dy: Android's, + = down). */
    fun moved(orientation: WallpaperConfig.Orientation, dx: Float, dy: Float, scaleFactor: Float): VisualizerSettings {
        val cur = placementFor(orientation)
        return withPlacement(
            orientation,
            Placement(
                (cur.offsetX + dx).coerceIn(-1f, 1f),
                (cur.offsetY - dy).coerceIn(-1f, 1f),            // GL: + = up
                (cur.scale * scaleFactor).coerceIn(0.1f, 6f)
            )
        )
    }

    // ── JSON ────────────────────────────────────────────────────────────────

    fun toJson(): String = JSONObject().apply {
        put("enabled", enabled)
        put("layout", layout); put("merge", merge); put("reflect", reflect); put("mirror", mirror); put("fillMode", fillMode); put("imageUri", imageUri)
        put("rows", JSONArray().apply { rows.forEach { put(it.toJson()) } })
        put("rotation", rotation.toDouble())
        put("barCount", barCount); put("barWidthPx", barWidthPx); put("gapPx", gapPx)
        put("maxHeightPx", maxHeightPx); put("minHeightPx", minHeightPx)
        put("placement", placement); put("edgeDistancePx", edgeDistancePx)
        put("colorMode", colorMode); put("colorStart", colorStart); put("colorEnd", colorEnd)
        put("opacity", opacity.toDouble())
        put("sensitivity", sensitivity.toDouble()); put("smoothing", smoothing.toDouble())
        put("offsetX", offsetX.toDouble()); put("offsetY", offsetY.toDouble()); put("scale", scale.toDouble())
        put("offsetXLandscape", offsetXLandscape.toDouble()); put("offsetYLandscape", offsetYLandscape.toDouble())
        put("scaleLandscape", scaleLandscape.toDouble())
        put("editOnHome", editOnHome)
    }.toString()

    companion object {
        /** Both orientations in the ONE database column: {"v":2,"p":{…portrait…},"l":{…landscape…}} */
        fun pairToJson(portrait: VisualizerSettings, landscape: VisualizerSettings): String =
            JSONObject().apply {
                put("v", 2)
                put("p", JSONObject(portrait.toJson()))
                put("l", JSONObject(landscape.toJson()))
            }.toString()

        /** Old single-visualizer rows (no "v") give the same settings to both orientations — nothing is lost. */
        fun pairFromJson(json: String?): Pair<VisualizerSettings, VisualizerSettings> {
            if (json.isNullOrBlank()) return VisualizerSettings() to VisualizerSettings()
            return try {
                val o = JSONObject(json)
                if (o.optInt("v", 1) >= 2) {
                    fromJson(o.optJSONObject("p")?.toString()) to fromJson(o.optJSONObject("l")?.toString())
                } else {
                    val old = fromJson(json); old to old
                }
            } catch (_: Exception) { VisualizerSettings() to VisualizerSettings() }
        }

        const val PLACEMENT_TOP = "TOP"
        const val PLACEMENT_BOTTOM = "BOTTOM"
        const val PLACEMENT_BOTH = "BOTH"
        const val COLOR_SOLID = "SOLID"
        const val COLOR_GRADIENT = "GRADIENT"

        const val MAX_BARS = 256
        const val MAX_ROWS = 100            // rows in the FREE layout (each holds up to 512 bars)

        const val LAYOUT_GRID = "GRID"
        const val LAYOUT_FREE = "FREE"
        const val FILL_COLOR = "COLOR"
        const val FILL_ALBUM = "ALBUM"
        const val FILL_IMAGE = "IMAGE"

        /** The spectrum is cut into this many bands in FREE mode; the bars of every row share them automatically. */
        const val FREE_BANDS = 64

        /** Never throws: empty / damaged JSON simply gives the defaults (visualizer off). */
        fun fromJson(json: String?): VisualizerSettings {
            if (json.isNullOrBlank()) return VisualizerSettings()
            return try {
                val o = JSONObject(json)
                val d = VisualizerSettings()
                VisualizerSettings(
                    enabled = o.optBoolean("enabled", d.enabled),
                    layout = o.optString("layout", d.layout).takeIf { it == LAYOUT_GRID || it == LAYOUT_FREE } ?: d.layout,
                    merge = o.optBoolean("merge", d.merge),
                    reflect = o.optBoolean("reflect", d.reflect),
                    mirror = o.optBoolean("mirror", d.mirror),
                    fillMode = o.optString("fillMode", d.fillMode).takeIf {
                        it == FILL_COLOR || it == FILL_ALBUM || it == FILL_IMAGE
                    } ?: d.fillMode,
                    imageUri = o.optString("imageUri", d.imageUri),
                    rows = o.optJSONArray("rows")?.let { arr ->
                        (0 until minOf(arr.length(), MAX_ROWS)).mapNotNull { i ->
                            arr.optJSONObject(i)?.let { VizRow.fromJson(it, i + 1) }
                        }
                    } ?: emptyList(),
                    rotation = VizRow.normDeg(o.optDouble("rotation", d.rotation.toDouble()).toFloat()),
                    barCount = o.optInt("barCount", d.barCount).coerceIn(1, MAX_BARS),
                    barWidthPx = o.optInt("barWidthPx", d.barWidthPx).coerceIn(1, 400),
                    gapPx = o.optInt("gapPx", d.gapPx).coerceIn(0, 200),
                    maxHeightPx = o.optInt("maxHeightPx", d.maxHeightPx).coerceIn(10, 3000),
                    minHeightPx = o.optInt("minHeightPx", d.minHeightPx).coerceIn(0, 500),
                    placement = o.optString("placement", d.placement).takeIf {
                        it == PLACEMENT_TOP || it == PLACEMENT_BOTTOM || it == PLACEMENT_BOTH
                    } ?: d.placement,
                    edgeDistancePx = o.optInt("edgeDistancePx", d.edgeDistancePx).coerceIn(0, 3000),
                    colorMode = o.optString("colorMode", d.colorMode).takeIf {
                        it == COLOR_SOLID || it == COLOR_GRADIENT
                    } ?: d.colorMode,
                    colorStart = o.optString("colorStart", d.colorStart),
                    colorEnd = o.optString("colorEnd", d.colorEnd),
                    opacity = o.optDouble("opacity", d.opacity.toDouble()).toFloat().coerceIn(0f, 1f),
                    sensitivity = o.optDouble("sensitivity", d.sensitivity.toDouble()).toFloat().coerceIn(0.2f, 4f),
                    smoothing = o.optDouble("smoothing", d.smoothing.toDouble()).toFloat().coerceIn(0f, 0.95f),
                    offsetX = o.optDouble("offsetX", 0.0).toFloat(),
                    offsetY = o.optDouble("offsetY", 0.0).toFloat(),
                    scale = o.optDouble("scale", 1.0).toFloat().coerceIn(0.1f, 6f),
                    offsetXLandscape = o.optDouble("offsetXLandscape", 0.0).toFloat(),
                    offsetYLandscape = o.optDouble("offsetYLandscape", 0.0).toFloat(),
                    scaleLandscape = o.optDouble("scaleLandscape", 1.0).toFloat().coerceIn(0.1f, 6f),
                    editOnHome = true            // always on now (the switch was removed)
                )
            } catch (_: Exception) {
                VisualizerSettings()
            }
        }
    }
}
