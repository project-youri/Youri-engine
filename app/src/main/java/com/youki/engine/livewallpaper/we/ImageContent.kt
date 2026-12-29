package com.youki.engine.livewallpaper.we

import android.opengl.GLES20
import android.opengl.GLUtils
import com.youki.engine.livewallpaper.gl.ImageSource
import java.io.File

/**
 * A photo or GIF as the wallpaper (JPEG, PNG, WebP, BMP, HEIF/AVIF, animated GIF / WebP). It only keeps the picture
 * on the GPU; the renderer places it with the same Alignment / Free / colour tuning / motion as a video.
 */
class ImageContent(private val file: File) : WeContent {
    private var src: ImageSource? = null
    private var tex = 0
    private var w = 0
    private var h = 0
    @Volatile private var anim = false

    override val animated: Boolean get() = anim
    override val frameMs: Long get() = 40L
    override val isDirectImage: Boolean get() = true

    override fun prepareBackground() {
        val s = ImageSource(file, MAX_SIDE)
        if (s.load()) { src = s; anim = s.animated; w = s.width; h = s.height }
    }

    override fun contentSize(): IntArray? = if (w > 0) intArrayOf(w, h) else null

    override fun directTexture(): IntArray? = if (tex != 0) intArrayOf(tex, w, h) else null

    override fun draw(screenW: Int, screenH: Int) {
        val s = src ?: return
        if (tex != 0 && !anim) return
        val bmp = s.frame() ?: return
        if (tex == 0) {
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); tex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            if (!anim) s.dropStill()                          // on the GPU now: free the memory
        } else {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
        }
    }

    override fun release() { /* GPU + bitmaps are freed in glRelease() on the GL thread */ }

    override fun onGlContextLost() {
        tex = 0
        src?.load()                                           // the CPU copy was dropped: decode again for the new context
    }

    override fun glRelease() {
        if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
        tex = 0
        src?.release(); src = null
    }

    private companion object { const val MAX_SIDE = 3072 }
}
