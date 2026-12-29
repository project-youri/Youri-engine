package com.youki.engine.livewallpaper.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.youki.engine.livewallpaper.data.VisualizerSettings
import com.youki.engine.media.NowPlayingTracker
import kotlin.concurrent.thread

/**
 * Keeps the visualizer's picture fill up to date, for either the editor preview or the wallpaper:
 *  • FILL_ALBUM → follows the cover of the song that is playing right now,
 *  • FILL_IMAGE → loads the user's own picture (decoded off the UI thread, shrunk to ≤1024 px),
 *  • FILL_COLOR → nothing is loaded.
 * [onBitmap] receives the picture (or null when there is none) — any thread.
 */
class VisualizerFillSource(
    private val context: Context,
    private val onBitmap: (Bitmap?) -> Unit
) {
    private var tracker: NowPlayingTracker? = null
    private var mode = VisualizerSettings.FILL_COLOR
    private var loadedUri = ""

    /** @return false if ALBUM was requested but notification access is missing. */
    fun sync(v: VisualizerSettings): Boolean {
        val wanted = if (v.enabled) v.fillMode else VisualizerSettings.FILL_COLOR
        var ok = true

        if (wanted != VisualizerSettings.FILL_ALBUM) {
            tracker?.stop(); tracker = null
        } else if (tracker == null) {
            tracker = NowPlayingTracker(context) { onBitmap(it) }
            ok = tracker!!.start()
            if (!ok) { tracker = null }
        }

        if (wanted == VisualizerSettings.FILL_IMAGE) {
            if (v.imageUri != loadedUri || mode != wanted) {
                loadedUri = v.imageUri
                load(v.imageUri)
            }
        } else {
            loadedUri = ""
            if (wanted == VisualizerSettings.FILL_COLOR && mode != wanted) onBitmap(null)
        }
        mode = wanted
        return ok
    }

    fun stop() {
        tracker?.stop(); tracker = null
        mode = VisualizerSettings.FILL_COLOR
        loadedUri = ""
    }

    private fun load(uri: String) {
        if (uri.isBlank()) { onBitmap(null); return }
        thread(name = "viz-image") {
            val bmp = try {
                val u = Uri.parse(uri)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
                context.contentResolver.openInputStream(u)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                }
            } catch (_: Throwable) { null }
            if (uri == loadedUri) onBitmap(bmp)      // ignore stale loads (user picked another picture)
        }
    }
}
