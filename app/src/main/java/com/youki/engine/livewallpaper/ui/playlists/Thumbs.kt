package com.youki.engine.livewallpaper.ui.playlists

import android.content.Context
import android.net.Uri
import android.widget.ImageView
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import coil.load
import coil.request.videoFrameMillis
import com.youki.engine.livewallpaper.data.WallpaperData
import com.youki.engine.livewallpaper.we.WeStore
import com.youki.engine.livewallpaper.we.WeSupport

/** Wallpaper pictures for the playlist screens (same sources as the library grid). */
object Thumbs {
    @Volatile private var loader: ImageLoader? = null

    private fun loader(c: Context) = loader ?: ImageLoader.Builder(c.applicationContext)
        .components { add(VideoFrameDecoder.Factory()) }
        .build().also { loader = it }

    fun into(view: ImageView, uri: String) {
        val c = view.context
        val preview: Any? = if (WeSupport.isProject(uri)) WeStore.previewFile(uri) else WallpaperData.previewFor(c, uri)
        view.load(preview ?: Uri.parse(uri), loader(c)) { videoFrameMillis(500) }
    }
}
