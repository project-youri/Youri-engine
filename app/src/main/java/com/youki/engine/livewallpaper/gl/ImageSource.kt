package com.youki.engine.livewallpaper.gl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.File
import kotlin.math.max

/**
 * Any picture file: JPEG, PNG, WebP, BMP, HEIF/AVIF (where Android can decode them) and animated GIF / WebP.
 * Gives a Bitmap for a moment in time. Static pictures decode once; animated ones are drawn frame by frame
 * into one reusable bitmap. [maxSide] caps the size (memory + GPU).
 */
class ImageSource(private val file: File, private val maxSide: Int) {
    var width = 0; private set
    var height = 0; private set
    var animated = false; private set
    private var still: Bitmap? = null
    private var drawable: Drawable? = null
    private var movie: Movie? = null
    private var frameBmp: Bitmap? = null
    private var startMs = 0L

    /** Decodes the file. Any thread. @return false when the file cannot be read as a picture. */
    fun load(): Boolean {
        release()
        return try {
            if (Build.VERSION.SDK_INT >= 28) loadModern() else loadLegacy()
        } catch (_: Throwable) { release(); false }
    }

    private fun loadModern(): Boolean {
        val src = ImageDecoder.createSource(file)
        val d = ImageDecoder.decodeDrawable(src) { decoder, info, _ ->
            val big = max(info.size.width, info.size.height)
            if (big > maxSide) {
                val f = maxSide.toFloat() / big
                decoder.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        width = d.intrinsicWidth.coerceAtLeast(1); height = d.intrinsicHeight.coerceAtLeast(1)
        if (d is AnimatedImageDrawable) {
            animated = true
            d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            d.setBounds(0, 0, width, height)
            d.start()
            drawable = d
            frameBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } else {
            val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, width, height); d.draw(Canvas(b))
            still = b
        }
        startMs = System.currentTimeMillis()
        return true
    }

    @Suppress("DEPRECATION")
    private fun loadLegacy(): Boolean {
        val isGif = file.extension.equals("gif", ignoreCase = true)
        if (isGif) {
            val m = Movie.decodeFile(file.absolutePath)
            if (m != null && m.duration() > 0) {
                val s = minOf(1f, maxSide.toFloat() / max(m.width(), m.height()))
                width = (m.width() * s).toInt().coerceAtLeast(1); height = (m.height() * s).toInt().coerceAtLeast(1)
                movie = m; animated = true
                frameBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                startMs = System.currentTimeMillis()
                return true
            }
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / sample > maxSide * 2) sample *= 2
        val b = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        still = b; width = b.width; height = b.height
        return true
    }

    /** The picture to show at the current time. Static sources return the same bitmap every time. */
    fun frame(): Bitmap? {
        still?.let { return it }
        val fb = frameBmp ?: return null
        fb.eraseColor(0)
        val c = Canvas(fb)
        drawable?.let { it.draw(c); return fb }
        movie?.let { m ->
            @Suppress("DEPRECATION")
            run {
                m.setTime(((System.currentTimeMillis() - startMs) % m.duration()).toInt())
                c.scale(width.toFloat() / m.width(), height.toFloat() / m.height())
                m.draw(c, 0f, 0f)
            }
        }
        return fb
    }

    /** A static picture can be dropped from memory once it is on the GPU (it is decoded again if needed). */
    fun dropStill() { if (!animated) { still?.recycle(); still = null } }

    fun release() {
        try { still?.recycle() } catch (_: Throwable) { }
        try { frameBmp?.recycle() } catch (_: Throwable) { }
        try { (drawable as? AnimatedImageDrawable)?.stop() } catch (_: Throwable) { }
        still = null; frameBmp = null; drawable = null; movie = null; animated = false
    }

    companion object {
        val EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif")
        fun isImageName(name: String) = name.substringAfterLast('.', "").lowercase() in EXTENSIONS
    }
}
