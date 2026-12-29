package com.youki.engine.livewallpaper.ui.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.youki.engine.livewallpaper.data.OverlayItem
import com.youki.engine.livewallpaper.gl.WidgetStage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Edge handles for the selected REAL widget, drawn over the preview (like resizing a widget on a launcher).
 *
 *  • Drag a side handle  → only that side moves: the widget gets wider / narrower / taller / shorter. The widget is
 *    laid out again for the new size (it is NOT stretched like a picture).
 *  • Drag a corner handle → two sides at once.
 *  • Anywhere else → the touch is not taken, so one finger moves it and two fingers pinch / twist, as before.
 *
 * The handles follow the widget's rotation and pinch scale.
 */
class WidgetBoxOverlay(context: Context) : View(context) {

    /** The widget being edited, or null (nothing is drawn, no touch is taken). */
    var item: OverlayItem? = null
        set(value) { field = value; invalidate() }

    /** (id, boxW, boxH, x, y) — boxW / boxH as a fraction of the preview's short side, x / y centre as fractions. */
    var onBox: ((String, Float, Float, Float, Float) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = Color.WHITE
        pathEffect = DashPathEffect(floatArrayOf(8f * d, 6f * d), 0f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; color = 0x99000000.toInt() }

    // Which handle is being dragged: sx / sy = -1 left|top, +1 right|bottom, 0 = this axis is not touched.
    private var sx = 0
    private var sy = 0
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var drag: Box? = null                 // the box as this drag has changed it (the config catches up a moment later)
    private var dw = 0f; private var dh = 0f; private var dcx = 0f; private var dcy = 0f

    /** Current on-screen box in view px: width, height, centre. */
    private class Box(val w: Float, val h: Float, val cx: Float, val cy: Float, val rot: Float, val ms: Float, val k: Float)

    private fun box(it: OverlayItem): Box? {
        val vw = width.toFloat(); val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return null
        val ms = min(vw, vh)
        val id = it.src.toIntOrNull() ?: return null
        val w: Float; val h: Float
        if (it.boxW > 0f && it.boxH > 0f) { w = it.boxW * ms * it.scale; h = it.boxH * ms * it.scale }
        else {
            val aspect = WidgetStage.aspect(id) ?: return null
            w = it.sizePct * ms * it.scale; h = w * aspect
        }
        return Box(w, h, it.x * vw, it.y * vh, it.rotation, ms, it.scale)
    }

    private fun handles(b: Box): List<Triple<Int, Int, Pair<Float, Float>>> {
        val hw = b.w / 2f; val hh = b.h / 2f
        return listOf(
            Triple(-1, 0, -hw to 0f), Triple(1, 0, hw to 0f), Triple(0, -1, 0f to -hh), Triple(0, 1, 0f to hh),
            Triple(-1, -1, -hw to -hh), Triple(1, -1, hw to -hh), Triple(-1, 1, -hw to hh), Triple(1, 1, hw to hh)
        )
    }

    private fun toScreen(b: Box, lx: Float, ly: Float): Pair<Float, Float> {
        val a = Math.toRadians(b.rot.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        return (b.cx + lx * c - ly * s) to (b.cy + lx * s + ly * c)
    }

    override fun onDraw(canvas: Canvas) {
        val it = item ?: return
        val b = box(it) ?: return
        canvas.save()
        canvas.rotate(b.rot, b.cx, b.cy)
        canvas.drawRect(RectF(b.cx - b.w / 2f, b.cy - b.h / 2f, b.cx + b.w / 2f, b.cy + b.h / 2f), rim)
        for ((hx, hy, p) in handles(b)) {
            val x = b.cx + p.first; val y = b.cy + p.second
            if (hx != 0 && hy != 0) {                               // corner: a dot
                canvas.drawCircle(x, y, 7f * d, fill); canvas.drawCircle(x, y, 7f * d, edge)
            } else {                                                // side: a short bar across the edge
                val horizontal = hy != 0                            // top / bottom edge → bar lies along x
                val r = if (horizontal) RectF(x - 16f * d, y - 3.5f * d, x + 16f * d, y + 3.5f * d)
                        else RectF(x - 3.5f * d, y - 16f * d, x + 3.5f * d, y + 16f * d)
                canvas.drawRoundRect(r, 4f * d, 4f * d, fill); canvas.drawRoundRect(r, 4f * d, 4f * d, edge)
            }
        }
        canvas.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val it = item ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val b = box(it) ?: return false
                var best: Triple<Int, Int, Pair<Float, Float>>? = null
                var bestD = 30f * d                               // touch radius
                for (h in handles(b)) {
                    val (px, py) = toScreen(b, h.third.first, h.third.second)
                    val dist = hypot(e.x - px, e.y - py)
                    // corners win ties so they stay reachable next to the side bars
                    if (dist < bestD || (dist <= bestD && best != null && h.first != 0 && h.second != 0)) { bestD = dist; best = h }
                }
                val h = best ?: return false                      // not on a handle: let the gesture layer below have it
                sx = h.first; sy = h.second
                drag = b; dw = b.w; dh = b.h; dcx = b.cx; dcy = b.cy
                lastX = e.x; lastY = e.y; dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging || e.pointerCount > 1) return dragging
                val cur = item ?: return true
                val b = drag ?: return true
                val ddx = e.x - lastX; val ddy = e.y - lastY
                lastX = e.x; lastY = e.y
                // finger movement in the widget's own (rotated) axes
                val a = Math.toRadians(b.rot.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
                val ldx = ddx * c + ddy * s; val ldy = -ddx * s + ddy * c
                val minPx = 40f * d
                var shiftX = 0f; var shiftY = 0f
                if (sx != 0) { val nw = max(minPx, dw + sx * ldx); shiftX = sx * (nw - dw) / 2f; dw = nw }
                if (sy != 0) { val nh = max(minPx, dh + sy * ldy); shiftY = sy * (nh - dh) / 2f; dh = nh }
                // the opposite side stays where it is → the centre moves half the change along the widget's axes
                dcx += shiftX * c - shiftY * s
                dcy += shiftX * s + shiftY * c
                onBox?.invoke(cur.id, dw / (b.ms * b.k), dh / (b.ms * b.k), dcx / width, dcy / height)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val was = dragging
                dragging = false; sx = 0; sy = 0; drag = null
                return was
            }
        }
        return dragging
    }

    @Suppress("unused") private fun near(a: Float, b: Float, r: Float) = abs(a - b) < r
}
