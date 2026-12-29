package com.youki.engine.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper

/**
 * Follows whatever music app is playing and reports the cover art of the current song.
 *
 * Needs "Notification access" for [MediaNotificationListener] (granted from Permissions); without it
 * [start] returns false and nothing is reported. Each process (editor / wallpaper) makes its own
 * tracker — they don't need to share anything.
 */
class NowPlayingTracker(
    private val context: Context,
    private val onArt: (Bitmap?) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private var listenerComponent: ComponentName? = null
    private var controllers: List<MediaController> = emptyList()
    private var current: MediaController? = null
    private var lastArt: Bitmap? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        main.post { attach(list.orEmpty()) }
    }

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { publish(metadata) }
        override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) {
            // Switching between two players: prefer the one that is actually playing.
            pickPlaying()
        }
    }

    /** @return false when the notification-access permission is missing. */
    fun start(): Boolean {
        if (manager != null) return true
        return try {
            val m = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val cn = ComponentName(context, MediaNotificationListener::class.java)
            m.addOnActiveSessionsChangedListener(sessionsListener, cn, main)
            manager = m
            listenerComponent = cn
            attach(m.getActiveSessions(cn))
            true
        } catch (_: SecurityException) {
            manager = null
            false
        } catch (_: Throwable) {
            manager = null
            false
        }
    }

    fun stop() {
        try { manager?.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Throwable) { }
        controllers.forEach { try { it.unregisterCallback(callback) } catch (_: Throwable) { } }
        controllers = emptyList()
        current = null
        manager = null
        main.removeCallbacksAndMessages(null)
    }

    private fun attach(list: List<MediaController>) {
        controllers.forEach { try { it.unregisterCallback(callback) } catch (_: Throwable) { } }
        controllers = list
        controllers.forEach { try { it.registerCallback(callback, main) } catch (_: Throwable) { } }
        pickPlaying()
    }

    private fun pickPlaying() {
        val playing = controllers.firstOrNull {
            it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull()
        if (playing?.sessionToken != current?.sessionToken || current == null) {
            current = playing
            publish(playing?.metadata)
        }
    }

    private fun publish(md: MediaMetadata?) {
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (art === lastArt) return
        lastArt = art
        onArt(art)
    }
}
