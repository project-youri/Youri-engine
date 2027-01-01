package com.youki.engine.livewallpaper.ui.gallery

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import coil.load
import coil.request.videoFrameMillis
import com.youki.engine.R
import com.youki.engine.livewallpaper.data.VideoFile

/**
 * GalleryAdapter — displays the video card grid as thumbnail images only.
 *
 * ┌────────────────────────────────────────────────────────────────────────┐
 * │  No video playback is allowed here — this is a deliberate engineering  │
 * │  decision from the original design. Coil + VideoFrameDecoder captures  │
 * │  a single frame from the video and caches it as a Bitmap, so scrolling │
 * │  through the grid stays smooth with no MediaPlayer/ExoPlayer running   │
 * │  behind it.                                                            │
 * └────────────────────────────────────────────────────────────────────────┘
 */
class GalleryAdapter(
    private val imageLoader: ImageLoader,
    private val isActive: (String) -> Boolean,
    private val onClick: (VideoFile) -> Unit,
    private val onLongClick: (VideoFile) -> Unit
) : ListAdapter<VideoFile, GalleryAdapter.VH>(DIFF) {

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.lw_item_thumb)
        val name: TextView   = view.findViewById(R.id.lw_item_name)
        val type: TextView   = view.findViewById(R.id.lw_item_type)
        val activeBadge: View = view.findViewById(R.id.lw_item_active_badge)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_lw_video, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val video = getItem(position)
        holder.name.text = android.net.Uri.decode(video.displayName)
        holder.type.setText(typeLabel(video.uri))

        val wePreview = if (com.youki.engine.livewallpaper.we.WeSupport.isProject(video.uri))
            com.youki.engine.livewallpaper.we.WeStore.previewFile(video.uri) else null
        // the preview saved in "Data" (a GIF stays animated); otherwise a frame of the video
        val saved = if (wePreview == null) com.youki.engine.livewallpaper.data.WallpaperData.previewFor(holder.itemView.context, video.uri) else null
        holder.thumb.load(wePreview ?: saved ?: Uri.parse(video.uri), imageLoader) {
            crossfade(true)
            videoFrameMillis(500) // a frame from half a second in — usually not a black frame
            placeholder(R.drawable.ic_movie)
            error(R.drawable.ic_movie)
        }

        holder.activeBadge.visibility =
            if (isActive(video.uri)) View.VISIBLE else View.GONE

        holder.itemView.setOnClickListener { onClick(video) }
        holder.itemView.setOnLongClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onLongClick(video)
            true
        }
    }

    companion object {
        fun typeLabel(uri: String): Int = when {
            com.youki.engine.livewallpaper.we.WeSupport.isProject(uri) -> R.string.ye_type_we
            com.youki.engine.livewallpaper.we.WeSupport.isImage(uri) -> R.string.ye_lib_image
            else -> R.string.ye_lib_video
        }

        private val DIFF = object : DiffUtil.ItemCallback<VideoFile>() {
            override fun areItemsTheSame(old: VideoFile, new: VideoFile) = old.uri == new.uri
            override fun areContentsTheSame(old: VideoFile, new: VideoFile) = old == new
        }
    }
}
