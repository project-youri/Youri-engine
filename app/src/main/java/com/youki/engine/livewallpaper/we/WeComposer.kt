package com.youki.engine.livewallpaper.we

import android.opengl.GLES20
import com.youki.engine.livewallpaper.data.WallpaperConfig
import com.youki.engine.livewallpaper.gl.GLProgram
import com.youki.engine.livewallpaper.gl.MotionTransform
import com.youki.engine.livewallpaper.gl.Quad
import com.youki.engine.livewallpaper.gl.Shaders
import com.youki.engine.livewallpaper.gl.TransformMatrix
import kotlin.math.max
import kotlin.math.min

/**
 * Puts Wallpaper Engine content through the SAME pipeline as a video: the content is drawn into an off-screen
 * picture of its own size, and that picture is placed on the screen with the editor's Alignment (Fit / Cover /
 * Stretch / Free: move, zoom, rotate), colour tuning and background colour. GL thread only.
 */
class WeComposer {
    private var program = 0
    private var aPos = 0; private var aTex = 0
    private var uMvp = 0; private var uSt = 0; private var uTexture = 0
    private var uCc = 0; private var uBr = 0; private var uCo = 0; private var uSa = 0
    private var fbo = 0; private var tex = 0; private var w = 0; private var h = 0
    private var bgProgram = 0; private var bgPos = 0; private var bgMvp = 0; private var bgColor = 0
    /** Texture coordinates for pictures decoded from a Bitmap: their first row is the TOP, an FBO's first row is the bottom. */
    private val flippedTex: java.nio.FloatBuffer = java.nio.ByteBuffer.allocateDirect(8 * 4).order(java.nio.ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(floatArrayOf(0f, 0f, 0f, 1f, 1f, 0f, 1f, 1f)); position(0) }
    private val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    private fun ensureProgram(): Boolean {
        if (program != 0 && bgProgram != 0) return true
        return try {
            val fs = Shaders.FRAGMENT_SHADER
                .replace("#extension GL_OES_EGL_image_external : require", "")
                .replace("samplerExternalOES", "sampler2D")
            program = GLProgram.build(Shaders.VERTEX_SHADER, fs)
            aPos = GLES20.glGetAttribLocation(program, "aPosition"); aTex = GLES20.glGetAttribLocation(program, "aTextureCoord")
            uMvp = GLES20.glGetUniformLocation(program, "uMVPMatrix"); uSt = GLES20.glGetUniformLocation(program, "uSTMatrix")
            uTexture = GLES20.glGetUniformLocation(program, "sTexture")
            uCc = GLES20.glGetUniformLocation(program, "uColorCorrectionEnabled")
            uBr = GLES20.glGetUniformLocation(program, "uBrightness"); uCo = GLES20.glGetUniformLocation(program, "uContrast")
            uSa = GLES20.glGetUniformLocation(program, "uSaturation")
            bgProgram = GLProgram.build(Shaders.SOLID_COLOR_VERTEX_SHADER, Shaders.SOLID_COLOR_FRAGMENT_SHADER)
            bgPos = GLES20.glGetAttribLocation(bgProgram, "aPosition")
            bgMvp = GLES20.glGetUniformLocation(bgProgram, "uMVPMatrix"); bgColor = GLES20.glGetUniformLocation(bgProgram, "uColor")
            true
        } catch (_: Throwable) { program = 0; bgProgram = 0; false }
    }

    private fun ensureTarget(tw: Int, th: Int): Boolean {
        if (fbo != 0 && tex != 0 && w == tw && h == th) return true
        freeTarget()
        val t = IntArray(1); val f = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glGenFramebuffers(1, f, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0)
        val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        tex = t[0]; fbo = f[0]; w = tw; h = th
        if (!ok) { freeTarget(); return false }
        return true
    }

    private fun freeTarget() {
        if (fbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
        fbo = 0; tex = 0; w = 0; h = 0
    }

    /**
     * Is the off-screen pass needed? Plain "cover" (the default, also Free with nothing moved) with no colour
     * tuning is exactly what a scene does by itself, so it can draw straight to the screen: sharper and cheaper.
     */
    fun needed(config: WallpaperConfig, screenW: Int, screenH: Int, motion: Boolean = false): Boolean {
        if (config.colorCorrectionEnabled || motion) return true
        val mode = config.scaleMode
        if (mode == WallpaperConfig.ScaleMode.COVER.name) return false
        if (mode == WallpaperConfig.ScaleMode.FREE.name) {
            val f = config.freeTransformFor(WallpaperConfig.orientationFor(screenW, screenH))
            return !(f.scaleX == 1f && f.scaleY == 1f && f.translateX == 0f && f.translateY == 0f &&
                f.rotationDeg == 0f && !f.flipHorizontal && !f.flipVertical)
        }
        return true
    }

    /**
     * Draws [content] and puts it on the screen. @return false when the off-screen path is unavailable (the caller
     * then draws the content directly).
     */
    fun draw(content: WeContent, config: WallpaperConfig, bg: FloatArray, screenW: Int, screenH: Int,
             strength: Float = 0f, mx: Float = 0f, my: Float = 0f): Boolean {
        if (screenW <= 0 || screenH <= 0 || !ensureProgram()) return false
        val cs = content.contentSize()
        val cw = cs?.get(0) ?: screenW
        val ch = cs?.get(1) ?: screenH
        val k = min(1f, 1280f / max(cw, ch))
        val tw = (cw * k).toInt().coerceAtLeast(16)
        val th = (ch * k).toInt().coerceAtLeast(16)
        if (!ensureTarget(tw, th)) return false

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, tw, th)
        WeTarget.fbo = fbo
        try { content.draw(tw, th) } finally {
            WeTarget.fbo = 0
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, screenW, screenH)
        }

        return blit(tex, config, cw, ch, screenW, screenH, bg, strength, mx, my)
    }

    /** Puts a 2D texture of [cw]×[ch] on the screen with Alignment / Free / colour tuning / motion. */
    fun blit(texture: Int, config: WallpaperConfig, cw: Int, ch: Int, screenW: Int, screenH: Int, bg: FloatArray,
             strength: Float, mx: Float, my: Float, flipY: Boolean = false): Boolean {
        if (!ensureProgram()) return false
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, screenW, screenH)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(bg[0], bg[1], bg[2], bg[3])
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        GLES20.glUseProgram(program)
        GLES20.glEnableVertexAttribArray(aPos)
        Quad.vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(aPos, Quad.COORDS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, Quad.vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTex)
        val tc = if (flipY) flippedTex else Quad.texCoordBuffer
        tc.position(0)
        GLES20.glVertexAttribPointer(aTex, Quad.TEX_COORDS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, tc)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, MotionTransform.apply(TransformMatrix.build(config, cw, ch, screenW, screenH), strength, mx, my), 0)
        GLES20.glUniformMatrix4fv(uSt, 1, false, identity, 0)
        GLES20.glUniform1i(uCc, if (config.colorCorrectionEnabled) 1 else 0)
        GLES20.glUniform1f(uBr, config.brightness); GLES20.glUniform1f(uCo, config.contrast); GLES20.glUniform1f(uSa, config.saturation)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, Quad.VERTEX_COUNT)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aTex)
        return true
    }

    fun onGlContextLost() { program = 0; bgProgram = 0; fbo = 0; tex = 0; w = 0; h = 0 }
    fun release() {
        freeTarget()
        if (program != 0) GLES20.glDeleteProgram(program)
        if (bgProgram != 0) GLES20.glDeleteProgram(bgProgram)
        program = 0; bgProgram = 0
    }
}
