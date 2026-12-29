package com.youki.engine.livewallpaper.gl

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLUtils
import com.youki.engine.livewallpaper.data.OverlayItem
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws the things placed on top of the wallpaper (see [OverlayItem]): ready-made effects (blur, vignette), GIFs / pictures and real Android widgets.
 * Called after the wallpaper is on the screen, so nothing about the wallpaper (motion, colour tuning, alignment)
 * affects them. GL thread only.
 */
class OverlayRenderer {
    private class Sprite {
        var tex = 0; var w = 0; var h = 0
        var src: ImageSource? = null
        var failed = false
    }

    private val sprites = HashMap<String, Sprite>()
    private val programs = HashMap<String, Int>()
    private val verts = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var backTex = 0; private var backW = 0; private var backH = 0

    /** Milliseconds between frames the overlays need (0 = they are still: no render loop needed). */
    @Volatile var frameMs = 0L; private set

    fun draw(allItems: List<OverlayItem>, sw: Int, sh: Int, layoutRefPx: Float = min(sw, sh).toFloat()) {
        val landscape = sw > sh                         // portrait and landscape each have their own placement / size / opacity
        val visible = allItems.map { it.resolved(landscape) }.filter { it.visible && it.opacity > 0.003f }
        // real widgets: tell the stage which ones are on the wallpaper (it builds / frees its window as needed)
        val ms0 = min(sw, sh).toFloat()
        val wanted = visible.filter { it.kind == "appwidget" }.mapNotNull { w ->
            val id = w.src.toIntOrNull() ?: return@mapNotNull null
            if (w.boxW > 0f && w.boxH > 0f) WidgetStage.wantedExact(id, w.boxW * layoutRefPx, w.boxH * layoutRefPx)   // pinch only scales the picture; edges re-lay it out
            else WidgetStage.wantedSize(id, w.sizePct * ms0 * w.scale)
        }
        WidgetStage.prepare(wanted)
        var ms = 0L
        fun need(v: Long) { ms = if (ms == 0L) v else min(ms, v) }
        if (visible.isEmpty()) { frameMs = 0; pruneSprites(emptySet()); return }
        pruneSprites(visible.map { it.id }.toSet())

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, sw, sh)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        if (visible.any { it.type == OverlayItem.EFFECT && it.kind == "blur" }) captureBackdrop(sw, sh)

        for (it in visible) {
            try {
                when (it.type) {
                    OverlayItem.EFFECT -> drawEffect(it, sw, sh)
                    OverlayItem.MEDIA -> if (drawMedia(it, sw, sh)) need(40)
                    OverlayItem.WIDGET -> { drawAppWidget(it, sw, sh); need(if (WidgetStage.pending) 80 else 1000) }
                }
            } catch (_: Throwable) { /* one broken overlay must never take the wallpaper down */ }
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        frameMs = ms
    }

    // ── geometry ────────────────────────────────────────────────────────────────
    /** Fills [verts] with a rotated rectangle: centre (cx, cy) in pixels (y down), half size (hx, hy), rotation in degrees. */
    private fun rect(cx: Float, cy: Float, hx: Float, hy: Float, rotDeg: Float, sw: Int, sh: Int) {
        val a = Math.toRadians(rotDeg.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val px = floatArrayOf(-hx, hx, -hx, hx); val py = floatArrayOf(-hy, -hy, hy, hy)
        val us = floatArrayOf(0f, 1f, 0f, 1f); val vs = floatArrayOf(0f, 0f, 1f, 1f)
        verts.clear()
        for (i in 0..3) {
            val rx = px[i] * c - py[i] * s; val ry = px[i] * s + py[i] * c
            verts.put((cx + rx) / sw * 2f - 1f).put(1f - (cy + ry) / sh * 2f).put(us[i]).put(vs[i])
        }
    }

    private fun draw4(prog: Int) {
        val aPos = GLES20.glGetAttribLocation(prog, "aPos"); val aUv = GLES20.glGetAttribLocation(prog, "aUV")
        verts.position(0); GLES20.glEnableVertexAttribArray(aPos); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, verts)
        verts.position(2); GLES20.glEnableVertexAttribArray(aUv); GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, verts)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aUv)
    }

    private fun parse(color: String, def: Int = Color.WHITE): Int = try { Color.parseColor(color) } catch (_: Throwable) { def }

    private fun program(key: String, frag: String): Int {
        programs[key]?.let { return it }
        val p = try {
            if (key == "oes") { val (v, f) = frag.split("|"); GLProgram.build(v, f) } else GLProgram.build(VS, frag)
        } catch (_: Throwable) { -1 }
        programs[key] = p
        return p
    }

    private fun u(p: Int, n: String) = GLES20.glGetUniformLocation(p, n)

    // ── effects ─────────────────────────────────────────────────────────────────
    private fun drawEffect(it: OverlayItem, sw: Int, sh: Int) {
        val body = EFFECTS[it.kind] ?: return
        val p = program("fx_" + it.kind, FS_HEAD + body)
        if (p <= 0) return
        val hx = it.regionW * it.scale * sw / 2f; val hy = it.regionH * it.scale * sh / 2f
        rect(it.x * sw, it.y * sh, hx, hy, it.rotation, sw, sh)
        GLES20.glUseProgram(p)
        val c = parse(it.color)
        GLES20.glUniform1f(u(p, "uInt"), it.intensity)
        GLES20.glUniform1f(u(p, "uOp"), it.opacity)
        GLES20.glUniform4f(u(p, "uCol"), Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f, Color.alpha(c) / 255f)
        GLES20.glUniform2f(u(p, "uPx"), hx * 2f, hy * 2f)
        GLES20.glUniform2f(u(p, "uScreen"), sw.toFloat(), sh.toFloat())
        val full = it.regionW * it.scale >= 0.99f && it.regionH * it.scale >= 0.99f
        GLES20.glUniform1f(u(p, "uFeather"), if (full) 0f else 0.12f)
        if (it.kind == "blur" && backTex != 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backTex)
            GLES20.glUniform1i(u(p, "uBack"), 0)
        }
        draw4(p)
    }

    /** A copy of what is on the screen now (the wallpaper), for the blur. RGB: always compatible with the screen format. */
    private fun captureBackdrop(sw: Int, sh: Int) {
        if (backTex == 0 || backW != sw || backH != sh) {
            if (backTex != 0) GLES20.glDeleteTextures(1, intArrayOf(backTex), 0)
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); backTex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backTex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, sw, sh, 0, GLES20.GL_RGB, GLES20.GL_UNSIGNED_BYTE, null)
            backW = sw; backH = sh
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backTex)
        GLES20.glCopyTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 0, 0, sw, sh)
    }

    // ── pictures and GIFs ───────────────────────────────────────────────────────
    /** @return true when the picture is animated (needs a render loop) */
    private fun drawMedia(it: OverlayItem, sw: Int, sh: Int): Boolean {
        val sp = sprites.getOrPut(it.id) { Sprite() }
        if (sp.failed) return false
        val s = sp.src ?: ImageSource(File(it.src), 720).also { n ->
            if (!n.load()) { sp.failed = true; return false }
            sp.src = n
        }
        // A still picture is uploaded ONCE and then drawn from its texture every frame (its bitmap is freed after
        // the upload). Only a GIF needs a new frame each time, or a picture whose texture was lost.
        if (s.animated || sp.tex == 0) {
            val bmp = s.frame() ?: return false
            upload(sp, bmp, force = s.animated)
            if (!s.animated) s.dropStill()
        }
        val wPx = it.sizePct * min(sw, sh) * it.scale
        val hPx = wPx * sp.h / sp.w.coerceAtLeast(1)
        drawSprite(sp, it, wPx, hPx, sw, sh)
        return s.animated
    }

    // ── real Android widgets ────────────────────────────────────────────────────
    /** On-screen size in px of a real widget: the width / height set by hand, or (old widgets) width × its own aspect. */
    private fun widgetBox(it: OverlayItem, sw: Int, sh: Int, aspect: Float): FloatArray {
        val ms = min(sw, sh).toFloat()
        return if (it.boxW > 0f && it.boxH > 0f) floatArrayOf(it.boxW * ms * it.scale, it.boxH * ms * it.scale)
        else { val w = it.sizePct * ms * it.scale; floatArrayOf(w, w * aspect) }
    }

    private fun drawAppWidget(it: OverlayItem, sw: Int, sh: Int) {
        val id = it.src.toIntOrNull() ?: return
        val r = WidgetStage.rect(id) ?: return
        val aspect = WidgetStage.aspect(id) ?: return
        if (!WidgetStage.updateFrame()) return
        val p = program("oes", VS_OES + "|" + FS_OES)
        if (p <= 0) return
        val bx = widgetBox(it, sw, sh, aspect)
        rect(it.x * sw, it.y * sh, bx[0] / 2f, bx[1] / 2f, it.rotation, sw, sh)
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, WidgetStage.texture())
        GLES20.glUniform1i(u(p, "uTex"), 0)
        GLES20.glUniformMatrix4fv(u(p, "uST"), 1, false, WidgetStage.matrix(), 0)
        GLES20.glUniform4f(u(p, "uRect"), r[0], r[1], r[2], r[3])
        GLES20.glUniform1f(u(p, "uOp"), it.opacity)
        draw4(p)
    }

    /** A tap at ([x], [y]) pixels: which real widget is under it, and where inside it (0..1). */
    fun hitWidget(allItems: List<OverlayItem>, sw: Int, sh: Int, x: Float, y: Float): Triple<Int, Float, Float>? {
        val items = allItems.map { it.resolved(sw > sh) }
        for (it in items.asReversed()) {
            if (!it.visible || it.kind != "appwidget") continue
            val id = it.src.toIntOrNull() ?: continue
            val aspect = WidgetStage.aspect(id) ?: continue
            val bx = widgetBox(it, sw, sh, aspect); val wPx = bx[0]; val hPx = bx[1]
            val a = Math.toRadians(it.rotation.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
            val dx = x - it.x * sw; val dy = y - it.y * sh
            val lx = dx * c + dy * s; val ly = -dx * s + dy * c            // undo the rotation
            if (kotlin.math.abs(lx) <= wPx / 2f && kotlin.math.abs(ly) <= hPx / 2f) return Triple(id, lx / wPx + 0.5f, ly / hPx + 0.5f)
        }
        return null
    }

    // ── shared sprite drawing ───────────────────────────────────────────────────
    private fun upload(sp: Sprite, bmp: Bitmap, force: Boolean) {
        if (sp.tex == 0) {
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); sp.tex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sp.tex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            sp.w = bmp.width; sp.h = bmp.height
        } else if (force) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sp.tex)
            if (bmp.width == sp.w && bmp.height == sp.h) GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
            else { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0); sp.w = bmp.width; sp.h = bmp.height }
        }
    }

    private fun drawSprite(sp: Sprite, it: OverlayItem, wPx: Float, hPx: Float, sw: Int, sh: Int) {
        val p = program("sprite", FS_SPRITE)
        if (p <= 0 || sp.tex == 0) return
        rect(it.x * sw, it.y * sh, wPx / 2f, hPx / 2f, it.rotation, sw, sh)
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sp.tex)
        GLES20.glUniform1i(u(p, "uTex"), 0)
        GLES20.glUniform1f(u(p, "uOp"), it.opacity)
        draw4(p)
    }

    // ── lifecycle ───────────────────────────────────────────────────────────────
    private fun pruneSprites(keep: Set<String>) {
        val it = sprites.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in keep) {
                if (e.value.tex != 0) GLES20.glDeleteTextures(1, intArrayOf(e.value.tex), 0)
                e.value.src?.release(); it.remove()
            }
        }
    }

    fun onGlContextLost() { WidgetStage.onGlContextLost(); programs.clear(); backTex = 0; backW = 0; backH = 0; sprites.values.forEach { it.tex = 0; it.src?.release(); it.src = null } }   // textures died: pictures are decoded and uploaded again

    fun release() {
        WidgetStage.release()
        pruneSprites(emptySet())
        programs.values.forEach { if (it > 0) GLES20.glDeleteProgram(it) }
        programs.clear()
        if (backTex != 0) GLES20.glDeleteTextures(1, intArrayOf(backTex), 0)
        backTex = 0
    }

    companion object {
        private const val VS = "attribute vec2 aPos; attribute vec2 aUV; varying vec2 vUV;" +
            "void main(){ gl_Position = vec4(aPos, 0.0, 1.0); vUV = aUV; }"

        /** The widget picture comes from a SurfaceTexture: UVs are placed inside the widget's rectangle of it. */
        private const val VS_OES = "attribute vec2 aPos; attribute vec2 aUV; uniform mat4 uST; uniform vec4 uRect; varying vec2 vUV;" +
            "void main(){ gl_Position = vec4(aPos, 0.0, 1.0);" +
            " vec2 t = vec2(mix(uRect.x, uRect.z, aUV.x), mix(uRect.y, uRect.w, aUV.y)); vUV = (uST * vec4(t, 0.0, 1.0)).xy; }"
        private const val FS_OES = "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 vUV; uniform samplerExternalOES uTex; uniform float uOp;" +
            "void main(){ gl_FragColor = texture2D(uTex, vUV) * uOp; }"

        private const val FS_SPRITE = "precision mediump float; varying vec2 vUV; uniform sampler2D uTex; uniform float uOp;" +
            "void main(){ gl_FragColor = texture2D(uTex, vUV) * uOp; }"

        /** Everything the effect shaders share. u coordinates: vUV 0..1 over the region, v = 0 at the top. */
        private const val FS_HEAD = """
            precision mediump float;
            varying vec2 vUV;
            uniform float uInt; uniform float uOp; uniform float uFeather;
            uniform vec4 uCol; uniform vec2 uPx; uniform vec2 uScreen; uniform sampler2D uBack;
        """

        val EFFECTS: Map<String, String> = mapOf(
            "vignette" to """
                void main() {
                    float a = smoothstep(0.30, 1.05, length((vUV - 0.5) * vec2(1.35, 1.55))) * uInt * 1.4;
                    a = clamp(a, 0.0, 1.0);
                    gl_FragColor = vec4(uCol.rgb * a, a) * uOp;
                }""",
            // Blur: frosted glass. 24-tap blur of the wallpaper behind. NO rim light, NO outline: the region simply
            // fades into the sharp wallpaper, so there is no visible border at all.
            "blur" to """
                void main() {
                    vec2 uv = gl_FragCoord.xy / uScreen;
                    float r = 0.004 + uInt * 0.05;
                    vec2 asp = vec2(uScreen.y / uScreen.x, 1.0);
                    vec3 c = texture2D(uBack, uv).rgb; float tot = 1.0;
                    for (int i = 0; i < 24; i++) {
                        float ang = float(i) * 2.39996; float rr = sqrt(float(i) + 0.5) / 4.9;
                        vec2 o = vec2(cos(ang), sin(ang)) * rr * r * asp;
                        c += texture2D(uBack, uv + o).rgb; tot += 1.0;
                    }
                    c /= tot;
                    vec2 hs = uPx * 0.5; vec2 pp = (vUV - 0.5) * uPx;
                    float rad = uFeather > 0.0 ? min(hs.x, hs.y) * 0.22 : 0.0;     // full-screen blur: square, no rounded corners
                    vec2 qd = abs(pp) - (hs - rad);
                    float sd = length(max(qd, 0.0)) + min(max(qd.x, qd.y), 0.0) - rad;
                    float fp = uFeather > 0.0 ? max(min(hs.x, hs.y) * 0.45, 2.0) : 0.5;
                    float m = 1.0 - smoothstep(-fp, 0.0, sd);
                    float a = m * uOp;
                    gl_FragColor = vec4(c * a, a);
                }"""
        )
    }
}
