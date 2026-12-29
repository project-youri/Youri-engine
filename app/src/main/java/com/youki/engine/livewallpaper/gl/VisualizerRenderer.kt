package com.youki.engine.livewallpaper.gl

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLUtils
import com.youki.engine.livewallpaper.data.VisualizerSettings
import com.youki.engine.livewallpaper.data.VizRow
import com.youki.engine.livewallpaper.data.WallpaperConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws the audio visualizer on top of the video.
 *
 *  • GRID layout : one strip of evenly spaced bars (count / width / gap), moved, scaled and turned 0-360°.
 *  • FREE layout : any number of ROWS; each row is placed, turned 0-360° and sized on its own.
 *  • MERGE       : no gaps — the bars touch each other (nothing else is changed or smoothed).
 *  • FILL        : colour / gradient, or a picture (song cover or user image) that shows THROUGH the
 *                  bars like a mask, stretched (cover) over the bounding box of all bars.
 *
 * Every vertex = x, y, r, g, b, a, u, v. Must be used on the GL thread.
 */
class VisualizerRenderer {

    private companion object {
        const val VERTEX = """
            attribute vec2 aPos;
            attribute vec4 aColor;
            attribute vec2 aUV;
            varying vec4 vColor;
            varying vec2 vUV;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vColor = aColor;
                vUV = aUV;
            }
        """
        const val FRAGMENT = """
            precision mediump float;
            varying vec4 vColor;
            varying vec2 vUV;
            uniform sampler2D uTex;
            uniform float uUseTex;
            void main() {
                vec4 t = texture2D(uTex, vUV);
                gl_FragColor = mix(vColor, vec4(t.rgb, vColor.a), uUseTex);
            }
        """
        const val FLOATS_PER_VERTEX = 8       // x, y, r, g, b, a, u, v
        const val VERTS_PER_QUAD = 6
        const val MAX_SIDE = 1024             // pictures are shrunk to this before upload
        const val REFLECT_SCALE = 0.5f        // the reflection is half as tall as the bars
        const val REFLECT_ALPHA = 0.4f        // …and starts at 40 % of their opacity, fading to nothing
    }

    private var program = 0
    private var aPos = 0
    private var aColor = 0
    private var aUV = 0
    private var uTex = 0
    private var uUseTex = 0

    private var scratch = FloatArray(0)
    private var buffer: FloatBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var count = 0

    // ── picture fill (set from any thread, uploaded on the GL thread) ─────────────
    @Volatile private var pendingBitmap: Bitmap? = null
    @Volatile private var pendingVersion = 0
    private var uploadedVersion = 0
    private var texId = 0
    private var texW = 1
    private var texH = 1
    private var hasTex = false

    /** The picture to show through the bars (null = none). Any thread. The bitmap is not recycled here. */
    fun setFillBitmap(b: Bitmap?) {
        pendingBitmap = b
        pendingVersion++
    }

    fun onSurfaceCreated() {
        if (program != 0) { GLES20.glDeleteProgram(program); program = 0 }
        // The GL context was lost/recreated: the old texture id is dead, upload again on next draw.
        texId = 0; hasTex = false; uploadedVersion = -1
        try {
            program = GLProgram.build(VERTEX, FRAGMENT)
            aPos = GLES20.glGetAttribLocation(program, "aPos")
            aColor = GLES20.glGetAttribLocation(program, "aColor")
            aUV = GLES20.glGetAttribLocation(program, "aUV")
            uTex = GLES20.glGetUniformLocation(program, "uTex")
            uUseTex = GLES20.glGetUniformLocation(program, "uUseTex")
        } catch (_: Throwable) {
            program = 0   // the visualizer just won't draw; the wallpaper itself keeps working
        }
    }

    /** One bar already placed (and rotated) in screen pixels. Corner order: base-L, base-R, tip-R, tip-L. */
    private class Bar(
        val xs: FloatArray, val ys: FloatArray,
        val ratio: Float,                      // current height / full height → gradient position
        val fullX: FloatArray, val fullY: FloatArray,  // the two far corners at FULL height (picture box)
        val fade: Boolean = false                      // a reflection: opaque at the floor, transparent at its tip
    )

    /** Rotation about (px, py), counter-clockwise, in screen pixels. */
    private class Rot(val px: Float, val py: Float, deg: Float) {
        val c = Math.cos(Math.toRadians(deg.toDouble())).toFloat()
        val s = Math.sin(Math.toRadians(deg.toDouble())).toFloat()
        fun x(x: Float, y: Float) = px + (x - px) * c - (y - py) * s
        fun y(x: Float, y: Float) = py + (x - px) * s + (y - py) * c
    }

    private fun bar(
        rot: Rot, left: Float, right: Float, base: Float, tip: Float, farTip: Float, ratio: Float, fade: Boolean = false
    ) = Bar(
        floatArrayOf(rot.x(left, base), rot.x(right, base), rot.x(right, tip), rot.x(left, tip)),
        floatArrayOf(rot.y(left, base), rot.y(right, base), rot.y(right, tip), rot.y(left, tip)),
        ratio,
        floatArrayOf(rot.x(right, farTip), rot.x(left, farTip)),
        floatArrayOf(rot.y(right, farTip), rot.y(left, farTip)),
        fade
    )

    fun draw(
        s: VisualizerSettings,
        levels: FloatArray,
        screenW: Int,
        screenH: Int,
        orientation: WallpaperConfig.Orientation,
        pxScale: Float = 1f
    ) {
        if (!s.enabled || program == 0 || screenW <= 0 || screenH <= 0) return
        uploadTextureIfNeeded()

        val sw = screenW.toFloat()
        val sh = screenH.toFloat()
        val rects = ArrayList<Bar>()

        if (s.isFree) collectRows(s, levels, sw, sh, pxScale, rects)
        else collectGrid(s, levels, sw, sh, orientation, pxScale, rects)
        if (rects.isEmpty()) return

        val start = parse(s.colorStart, s.opacity)
        val end = if (s.colorMode == VisualizerSettings.COLOR_SOLID) start else parse(s.colorEnd, s.opacity)
        val usePicture = s.fillMode != VisualizerSettings.FILL_COLOR && hasTex

        // Bounding box of the whole visualizer (at full height): the picture is mapped onto it.
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (r in rects) {
            for (i in 0..3) {
                minX = minOf(minX, r.xs[i]); maxX = maxOf(maxX, r.xs[i])
                minY = minOf(minY, r.ys[i]); maxY = maxOf(maxY, r.ys[i])
            }
            for (i in 0..1) {
                minX = minOf(minX, r.fullX[i]); maxX = maxOf(maxX, r.fullX[i])
                minY = minOf(minY, r.fullY[i]); maxY = maxOf(maxY, r.fullY[i])
            }
        }
        val box = Box(minX, maxX, minY, maxY, texW.toFloat() / texH.toFloat())

        ensureCapacity(rects.size + 1)
        count = 0

        for (r in rects) {
            val tipColor = lerp(start, end, r.ratio)
            val base = if (r.fade) fadedAt(start, REFLECT_ALPHA) else start
            val tipC = if (r.fade) fadedAt(tipColor, 0f) else tipColor
            quad(sw, sh, box,
                r.xs[0], r.ys[0], base, r.xs[1], r.ys[1], base,
                r.xs[2], r.ys[2], tipC, r.xs[3], r.ys[3], tipC)
        }
        if (count == 0) return

        buffer.clear()
        buffer.put(scratch, 0, count * VERTS_PER_QUAD * FLOATS_PER_VERTEX)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(program)

        if (usePicture) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        }
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1f(uUseTex, if (usePicture) 1f else 0f)

        val stride = FLOATS_PER_VERTEX * 4
        buffer.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, stride, buffer)
        buffer.position(2)
        GLES20.glEnableVertexAttribArray(aColor)
        GLES20.glVertexAttribPointer(aColor, 4, GLES20.GL_FLOAT, false, stride, buffer)
        buffer.position(6)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, stride, buffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count * VERTS_PER_QUAD)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aColor)
        GLES20.glDisableVertexAttribArray(aUV)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    // ── geometry ────────────────────────────────────────────────────────────────────

    private fun collectGrid(
        s: VisualizerSettings, levels: FloatArray, sw: Float, sh: Float,
        orientation: WallpaperConfig.Orientation, u: Float, out: MutableList<Bar>
    ) {
        val n = s.barCount.coerceIn(1, VisualizerSettings.MAX_BARS)
        val place = s.placementFor(orientation)
        val k = place.scale * u            // u: pixel sizes are for the REAL screen; the preview is smaller
        val barW = s.barWidthPx * k
        val gap = if (s.merge) 0f else s.gapPx * k          // MERGE = no gaps
        val total = n * barW + (n - 1) * gap
        val left = sw / 2f + place.offsetX * sw - total / 2f
        val maxH = s.maxHeightPx * k
        val minH = (s.minHeightPx * k).coerceAtMost(maxH)
        val edge = s.edgeDistancePx * u
        val shiftY = place.offsetY * sh                       // GL: + = up
        val refl = if (s.reflect) maxH * REFLECT_SCALE else 0f   // room kept for the reflection, so it stays on the screen
        val bottom = s.placement == VisualizerSettings.PLACEMENT_BOTTOM || s.placement == VisualizerSettings.PLACEMENT_BOTH
        val top = s.placement == VisualizerSettings.PLACEMENT_TOP || s.placement == VisualizerSettings.PLACEMENT_BOTH

        for (side in 0..1) {
            val isBottom = side == 0
            if (isBottom && !bottom) continue
            if (!isBottom && !top) continue
            val baseY = if (isBottom) edge + shiftY + refl else sh - edge + shiftY - refl
            val dir = if (isBottom) 1f else -1f
            // Turn the whole strip around its own centre (0 = untouched).
            val rot = Rot(left + total / 2f, baseY + dir * maxH / 2f, s.rotation)
            for (i in 0 until n) {
                val level = if (s.mirror) sample(levels, foldedPos(i, n)) else if (i < levels.size) levels[i].coerceIn(0f, 1f) else 0f
                val h = minH + level * (maxH - minH)
                if (h <= 0.5f) continue
                val x0 = left + i * (barW + gap)
                out.add(bar(rot, x0, x0 + barW, baseY, baseY + dir * h, baseY + dir * maxH, h / maxH))
                if (s.reflect) out.add(bar(rot, x0, x0 + barW, baseY, baseY - dir * h * REFLECT_SCALE, baseY - dir * maxH * REFLECT_SCALE, h / maxH, fade = true))
            }
        }
    }

    private fun collectRows(
        s: VisualizerSettings, levels: FloatArray, sw: Float, sh: Float, u: Float, out: MutableList<Bar>
    ) {
        for (row in s.rows) {
            val n = row.count.coerceIn(1, VizRow.MAX_COUNT)
            val len = row.lengthPx * u
            val maxH = row.heightPx * u
            val gap = if (s.merge || n == 1) 0f else (row.gapPx * u).coerceAtMost(len / (n * 2f))
            val barW = (len - gap * (n - 1)) / n
            val cx = row.x * sw
            val cy = row.y * sh
            val rot = Rot(cx, cy, row.rotationDeg)
            val baseY = cy - maxH / 2f                        // the row's own "floor"
            val minH = (s.minHeightPx * u).coerceAtMost(maxH)
            for (i in 0 until n) {
                // The spectrum is spread over the row on its own: first bar = bass … last bar = treble.
                val level = if (s.mirror) sample(levels, foldedPos(i, n)) else levelAt(levels, i, n)
                val h = minH + level * (maxH - minH)
                if (h <= 0.5f) continue
                val x0 = cx - len / 2f + i * (barW + gap)
                out.add(bar(rot, x0, x0 + barW, baseY, baseY + h, baseY + maxH, h / maxH))
                if (s.reflect) out.add(bar(rot, x0, x0 + barW, baseY, baseY - h * REFLECT_SCALE, baseY - maxH * REFLECT_SCALE, h / maxH, fade = true))
            }
        }
    }

    private fun levelAt(levels: FloatArray, i: Int, n: Int): Float =
        if (n == 1) sample(levels, 0f) else sample(levels, i / (n - 1f))

    /** The spectrum at [t] (0 = bass … 1 = treble), blended between the two nearest bands. */
    private fun sample(levels: FloatArray, t: Float): Float {
        if (levels.isEmpty()) return 0f
        if (levels.size == 1) return levels[0].coerceIn(0f, 1f)
        val pos = t.coerceIn(0f, 1f) * (levels.size - 1)
        val lo = pos.toInt().coerceIn(0, levels.size - 1)
        val hi = (lo + 1).coerceAtMost(levels.size - 1)
        val f = pos - lo
        return (levels[lo] + (levels[hi] - levels[lo]) * f).coerceIn(0f, 1f)
    }

    /** Folded layout: 0 in the middle (bass) … 1 at both ends (treble), so the left and the right are identical. */
    private fun foldedPos(i: Int, n: Int): Float {
        if (n <= 1) return 0f
        return Math.abs(2f * i / (n - 1f) - 1f)
    }

    // ── vertices ────────────────────────────────────────────────────────────────────

    private class Box(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float, val texAspect: Float)

    /** Picture coordinates for a screen point: "cover" mapping over the visualizer's bounding box. */
    private fun uvX(b: Box, x: Float, y: Float): Float {
        val w = (b.maxX - b.minX).coerceAtLeast(1f); val h = (b.maxY - b.minY).coerceAtLeast(1f)
        val u = (x - b.minX) / w
        val boxAspect = w / h
        return if (b.texAspect > boxAspect) 0.5f + (u - 0.5f) * (boxAspect / b.texAspect) else u
    }

    private fun uvY(b: Box, x: Float, y: Float): Float {
        val w = (b.maxX - b.minX).coerceAtLeast(1f); val h = (b.maxY - b.minY).coerceAtLeast(1f)
        val v = 1f - (y - b.minY) / h                         // bitmap row 0 is the TOP
        val boxAspect = w / h
        return if (b.texAspect > boxAspect) v else 0.5f + (v - 0.5f) * (b.texAspect / boxAspect)
    }

    /** One quad (corners in order) = 2 triangles. Coordinates are screen pixels (GL: y up). */
    private fun quad(
        sw: Float, sh: Float, box: Box,
        x0: Float, y0: Float, c0: FloatArray,
        x1: Float, y1: Float, c1: FloatArray,
        x2: Float, y2: Float, c2: FloatArray,
        x3: Float, y3: Float, c3: FloatArray
    ) {
        var o = count * VERTS_PER_QUAD * FLOATS_PER_VERTEX
        fun v(x: Float, y: Float, c: FloatArray) {
            scratch[o++] = x / sw * 2f - 1f; scratch[o++] = y / sh * 2f - 1f
            scratch[o++] = c[0]; scratch[o++] = c[1]; scratch[o++] = c[2]; scratch[o++] = c[3]
            scratch[o++] = uvX(box, x, y); scratch[o++] = uvY(box, x, y)
        }
        v(x0, y0, c0); v(x1, y1, c1); v(x2, y2, c2)
        v(x0, y0, c0); v(x2, y2, c2); v(x3, y3, c3)
        count++
    }

    private fun ensureCapacity(quads: Int) {
        val need = quads * VERTS_PER_QUAD * FLOATS_PER_VERTEX
        if (scratch.size >= need) return
        val size = maxOf(need, scratch.size * 2)
        scratch = FloatArray(size)
        buffer = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    // ── texture ─────────────────────────────────────────────────────────────────────

    private fun uploadTextureIfNeeded() {
        val v = pendingVersion
        if (v == uploadedVersion) return
        uploadedVersion = v
        val src = pendingBitmap
        if (src == null || src.isRecycled) { hasTex = false; return }
        try {
            var bmp = src
            val longest = maxOf(src.width, src.height)
            if (longest > MAX_SIDE) {
                val f = MAX_SIDE.toFloat() / longest
                bmp = Bitmap.createScaledBitmap(src, (src.width * f).toInt().coerceAtLeast(1),
                    (src.height * f).toInt().coerceAtLeast(1), true)
            }
            if (texId == 0) {
                val ids = IntArray(1)
                GLES20.glGenTextures(1, ids, 0)
                texId = ids[0]
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            texW = bmp.width; texH = bmp.height
            hasTex = true
            if (bmp !== src) bmp.recycle()
        } catch (_: Throwable) {
            hasTex = false
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────────

    private fun fadedAt(c: FloatArray, k: Float) = floatArrayOf(c[0], c[1], c[2], c[3] * k)

    private fun lerp(a: FloatArray, b: FloatArray, t: Float) = FloatArray(4) { a[it] + (b[it] - a[it]) * t }

    private fun parse(hex: String, opacity: Float): FloatArray {
        val c = try { Color.parseColor(hex) } catch (_: Exception) { Color.WHITE }
        return floatArrayOf(
            Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f,
            (Color.alpha(c) / 255f) * opacity.coerceIn(0f, 1f)
        )
    }
}
