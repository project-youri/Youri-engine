package com.youki.engine.livewallpaper.we

import android.media.MediaPlayer
import android.media.PlaybackParams
import java.io.File

/**
 * Background sounds of a scene (`sound` objects: rain, music …). Plays the first file of each object in a loop
 * while the wallpaper is visible. Main thread only. No audio focus is requested – it is ambient.
 * Follows the editor's Mute / Playback speed / Audio pitch.
 */
class WeSound(private val file: File, private var volume: Float) {
    private var player: MediaPlayer? = null
    private var visible = false
    private var muted = false
    private var speed = 1f
    private var pitch = 1f

    fun start() {
        if (player != null) return
        player = try {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                isLooping = true
                prepare()
            }
        } catch (_: Throwable) { null }
        applyVolume()
        apply()
    }

    fun setVolume(v: Float) { volume = v.coerceIn(0f, 1f); applyVolume(); apply() }

    fun setPlayback(muted: Boolean, speed: Float, pitch: Float) {
        this.muted = muted; this.speed = speed.coerceIn(0.25f, 3f); this.pitch = pitch.coerceIn(0.5f, 2f)
        applyVolume()
        applyParams()
        apply()
    }

    fun setVisible(v: Boolean) { visible = v; apply() }

    private fun applyVolume() {
        val v = if (muted) 0f else volume
        try { player?.setVolume(v, v) } catch (_: Throwable) { }
    }

    /** Setting speed on a stopped MediaPlayer would start it, so only touch it while it is playing. */
    private fun applyParams() {
        val p = player ?: return
        try {
            if (p.isPlaying) p.playbackParams = PlaybackParams().setSpeed(speed).setPitch(pitch)
        } catch (_: Throwable) { }
    }

    private fun apply() {
        val p = player ?: return
        try {
            if (visible && !muted && volume > 0f) {
                if (!p.isPlaying) { p.start(); applyParams() }
            } else if (p.isPlaying) p.pause()
        } catch (_: Throwable) { }
    }

    fun release() {
        try { player?.release() } catch (_: Throwable) { }
        player = null
    }
}
