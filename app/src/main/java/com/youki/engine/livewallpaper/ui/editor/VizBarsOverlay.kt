package com.youki.engine.livewallpaper.ui.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.youki.engine.livewallpaper.data.VizRow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Transparent layer over the preview for the FREE layout. Every ROW of bars is an element you can
 * place on the wallpaper. Each action is ISOLATED in its own tool, so one gesture never changes two
 * things at once:
 *
 *   MOVE    one finger drags the row.
 *   LENGTH  two fingers spread along the row → only the row's length changes.
 *   HEIGHT  two fingers spread across the row → only how tall the bars can grow changes.
 *   ROTATE  twist two fingers, or drag one finger around the row → turns it a full 360°.
 *
 * Moving with one finger works in every tool. Double-tap on empty space adds a row there;
 * a tap on empty space deselects. Only outlines are drawn here — the bars come from OpenGL.
 */
class VizBarsOverlay(context: Context) : View(context) {

    enum class Tool { MOVE, LENGTH, HEIGHT, ROTATE }

    var rows: List<VizRow> = emptyList()
        set(value) { field = value; invalidate() }
    var selectedId: Int = -1
        set(value) { field = value; invalidate() }
    var tool: Tool = Tool.MOVE

    /** Size of the GL surface the rows' pixel sizes refer to (the preview may be a scaled copy). */
    var screenW: Int = 1
    var screenH: Int = 1
    /** Same pixel→preview scale the GL renderer uses (real screen vs preview). */
    var pxScale: Float = 1f

    var onSelect: ((Int) -> Unit)? = null
    /** dx: fraction of width (+ = right), dyUp: fraction of height (+ = up). */
    var onMove: ((id: Int, dx: Float, dyUp: Float) -> Unit)? = null
    /** Multipliers for the row's length and height (one of them is always 1). */
    var onResize: ((id: Int, lengthFactor: Float, heightFactor: Float) -> Unit)? = null
    /** Degrees to add, counter-clockwise. */
    var onRotate: ((id: Int, deltaDeg: Float) -> Unit)? = null
    /** x from the left (0..1), y from the BOTTOM (0..1). */
    var onAddAt: ((x: Float, y: Float) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val slop = 18f * density

    private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * density
        color = Color.argb(140, 255, 255, 255)
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val thick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * density
        color = Color.parseColor("#FF00E5FF")
    }
    private val floor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f * density
        color = Color.parseColor("#FFFFC400")        // the row's floor: bars grow away from it
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(40, 0, 229, 255)
    }

    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastAngle = 0f
    private var lastSpanAlong = 0f
    private var lastSpanAcross = 0f
    private var lastFingerAngle = 0f

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (hitTest(e.x, e.y) == null) onSelect?.invoke(-1)
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (hitTest(e.x, e.y) == null && width > 0 && height > 0) {
                onAddAt?.invoke(e.x / width, 1f - e.y / height)
            }
            return true
        }
    })

    // ── geometry (view pixels) ──────────────────────────────────────────────────

    private fun sizeScale() = (width.toFloat() / screenW.coerceAtLeast(1) +
            height.toFloat() / screenH.coerceAtLeast(1)) / 2f * pxScale

    private fun cx(r: VizRow) = r.x * width
    private fun cy(r: VizRow) = height - r.y * height          // view y points DOWN

    /** Point → the row's own axes (lx along the row, ly across it, + = the way bars grow). */
    private fun toLocal(r: VizRow, x: Float, y: Float): Pair<Float, Float> {
        val dx = x - cx(r)
        val dy = cy(r) - y
        val a = Math.toRadians(r.rotationDeg.toDouble())
        val c = cos(a).toFloat(); val s = sin(a).toFloat()
        return Pair(dx * c + dy * s, -dx * s + dy * c)
    }

    private fun hitTest(x: Float, y: Float): VizRow? {
        val k = sizeScale()
        for (r in rows.asReversed()) {                          // the last row is drawn on top
            val (lx, ly) = toLocal(r, x, y)
            if (abs(lx) <= r.lengthPx * k / 2f + slop && abs(ly) <= r.heightPx * k / 2f + slop) return r
        }
        return null
    }

    override fun onDraw(canvas: Canvas) {
        val k = sizeScale()
        for (r in rows) {
            val hl = r.lengthPx * k / 2f
            val hh = r.heightPx * k / 2f
            canvas.save()
            canvas.translate(cx(r), cy(r))
            canvas.rotate(-r.rotationDeg)                       // canvas turns clockwise; ours is counter
            if (r.id == selectedId) {
                canvas.drawRect(-hl, -hh, hl, hh, fill)
                canvas.drawRect(-hl, -hh, hl, hh, thick)
            } else canvas.drawRect(-hl, -hh, hl, hh, thin)
            canvas.drawLine(-hl, hh, hl, hh, floor)             // floor edge (canvas y points down)
            canvas.restore()
        }
    }

    // ── touch ───────────────────────────────────────────────────────────────────

    private fun selected(): VizRow? = rows.firstOrNull { it.id == selectedId }

    private fun angleOf(r: VizRow, x: Float, y: Float): Float =
        Math.toDegrees(atan2((cy(r) - y).toDouble(), (x - cx(r)).toDouble())).toFloat()

    private fun wrap(d: Float): Float { var v = d; while (v > 180f) v -= 360f; while (v < -180f) v += 360f; return v }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        detector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = hitTest(e.x, e.y)
                dragging = hit != null
                if (hit != null && hit.id != selectedId) onSelect?.invoke(hit.id)
                lastX = e.x; lastY = e.y
                (hit ?: selected())?.let { lastAngle = angleOf(it, e.x, e.y) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                dragging = false
                if (e.pointerCount >= 2) resetTwoFinger(e)
            }
            MotionEvent.ACTION_MOVE -> {
                val row = selected() ?: return true
                if (e.pointerCount >= 2) twoFingers(row, e) else oneFinger(row, e)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Back to one finger: restart the references so nothing jumps.
                val i = if (e.actionIndex == 0) 1 else 0
                if (i < e.pointerCount) { lastX = e.getX(i); lastY = e.getY(i) }
                selected()?.let { lastAngle = angleOf(it, lastX, lastY) }
                dragging = selectedId >= 0
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    private fun oneFinger(row: VizRow, e: MotionEvent) {
        if (tool == Tool.ROTATE) {
            val a = angleOf(row, e.x, e.y)
            val d = wrap(a - lastAngle)
            lastAngle = a
            if (d != 0f) onRotate?.invoke(row.id, d)
        } else if (dragging && width > 0 && height > 0) {
            val dx = (e.x - lastX) / width
            val dyUp = -(e.y - lastY) / height
            if (dx != 0f || dyUp != 0f) onMove?.invoke(row.id, dx, dyUp)
        }
        lastX = e.x; lastY = e.y
    }

    private fun resetTwoFinger(e: MotionEvent) {
        val row = selected()
        val vx = e.getX(1) - e.getX(0)
        val vy = e.getY(1) - e.getY(0)
        lastFingerAngle = Math.toDegrees(atan2(-vy.toDouble(), vx.toDouble())).toFloat()
        if (row != null) {
            val a = Math.toRadians(row.rotationDeg.toDouble())
            val ax = cos(a).toFloat(); val ay = -sin(a).toFloat()      // row axis, view coords
            lastSpanAlong = abs(vx * ax + vy * ay)
            lastSpanAcross = abs(-vx * ay + vy * ax)
        }
    }

    private fun twoFingers(row: VizRow, e: MotionEvent) {
        val vx = e.getX(1) - e.getX(0)
        val vy = e.getY(1) - e.getY(0)
        when (tool) {
            Tool.ROTATE -> {
                val a = Math.toDegrees(atan2(-vy.toDouble(), vx.toDouble())).toFloat()
                val d = wrap(a - lastFingerAngle)
                lastFingerAngle = a
                if (d != 0f) onRotate?.invoke(row.id, d)
            }
            Tool.LENGTH, Tool.HEIGHT -> {
                val a = Math.toRadians(row.rotationDeg.toDouble())
                val ax = cos(a).toFloat(); val ay = -sin(a).toFloat()
                val along = abs(vx * ax + vy * ay)
                val across = abs(-vx * ay + vy * ax)
                val min = 24f * density
                if (tool == Tool.LENGTH) {
                    if (lastSpanAlong > min && along > min) {
                        val f = (along / lastSpanAlong).coerceIn(0.8f, 1.25f)
                        if (f != 1f) onResize?.invoke(row.id, f, 1f)
                    }
                } else {
                    if (lastSpanAcross > min && across > min) {
                        val f = (across / lastSpanAcross).coerceIn(0.8f, 1.25f)
                        if (f != 1f) onResize?.invoke(row.id, 1f, f)
                    }
                }
                lastSpanAlong = along; lastSpanAcross = across
            }
            Tool.MOVE -> Unit       // two fingers do nothing here: moving is one finger only
        }
        if (hypot(vx, vy) == 0f) return
    }
}
