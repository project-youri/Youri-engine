package com.youki.engine.livewallpaper.service

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache

/**
 * Turns a wallpaper VIDEO into [WallpaperColors] — the object Android's Material You (Monet) reads
 * to build the system accent / theme palette.
 *
 * Why this exists: a static wallpaper is a bitmap the system can sample itself. A live wallpaper is
 * just a running service, so the system has nothing to sample — unless the service answers
 * WallpaperService.Engine.onComputeColors(). That is how apps like Wallpaper Engine make the whole
 * phone (and every Material You app, including this one) follow their wallpaper.
 *
 * We grab one frame (25 % into the video — past most fade-ins), shrink it, and let the framework's
 * own quantizer (WallpaperColors.fromBitmap) pick the colors, exactly as it does for a still image.
 * Results are cached per video, so home + lock engines and re-applies don't decode twice.
 *
 * Call from a background thread.
 */
@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.O_MR1)
object WallpaperColorExtractor {

    private val cache = LruCache<String, WallpaperColors>(16)

    fun colorsFor(context: Context, videoUri: String): WallpaperColors? {
        cache.get(videoUri)?.let { return it }

        val retriever = MediaMetadataRetriever()
        var frame: Bitmap? = null
        return try {
            retriever.setDataSource(context, Uri.parse(videoUri))
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val atUs = durationMs * 1000L / 4L
            frame = retriever.getScaledFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIZE, SIZE)
                ?: retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIZE, SIZE)
            frame?.let { WallpaperColors.fromBitmap(it) }?.also { cache.put(videoUri, it) }
        } catch (e: Exception) {
            android.util.Log.w("WallpaperColors", "Couldn't read colors from $videoUri: ${e.message}")
            null   // the system simply keeps its previous colors
        } finally {
            frame?.recycle()
            try { retriever.release() } catch (_: Exception) { }
        }
    }

    private const val SIZE = 128
}
