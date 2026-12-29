package com.youki.engine.livewallpaper.engine

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import dev.jdtech.mpv.MPVLib
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Plays a video wallpaper with libmpv into the GL renderer's Surface, looping seamlessly.
 * The output is capped by [VideoQuality]; the source is still decoded at its own resolution.
 * Call from the main thread.
 */
class VideoEngine(private val context: Context) {

    companion object {
        private const val TAG = "VideoEngine"
        private const val MAX_RECOVERY_ATTEMPTS = 5
    }

    /** Resizes the SurfaceTexture behind the output surface (mpv draws at that size). */
    var bufferSizer: ((Int, Int) -> Unit)? = null

    var currentSurface: Surface? = null
        private set

    private var mpv: MPVLib? = null
    private val main = Handler(Looper.getMainLooper())
    private var recoveryAttempts = 0
    private var wantPlaying = true
    private var failed = false
    private var restart: (() -> Unit)? = null

    fun prepare(
        videoUri: String,
        outputSurface: Surface,
        muted: Boolean,
        playbackSpeed: Float,
        audioPitch: Float,
        onSizeChanged: (Int, Int) -> Unit,
        onPlaybackError: ((Exception) -> Unit)? = null,
        isRecovery: Boolean = false
    ) {
        release()
        currentSurface = outputSurface
        failed = false
        if (!isRecovery) recoveryAttempts = 0
        restart = {
            prepare(videoUri, outputSurface, muted, playbackSpeed, audioPitch, onSizeChanged, onPlaybackError, true)
        }

        fun fail(e: Exception) {
            failed = true
            Log.e(TAG, "mpv failed for $videoUri", e)
            com.youki.engine.utils.StrictDebugMode.logFailure(context, TAG, "mpv failed for uri=$videoUri", e)
            onPlaybackError?.invoke(e)
            if (recoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
                main.postDelayed({ restart?.invoke() }, 1000L shl recoveryAttempts++)
            }
        }

        try {
            val (cap, profile) = VideoQuality.load(context)
            val player = MPVLib.create(context) ?: throw IllegalStateException("mpv could not be created")
            mpv = player
            player.setOptionString("profile", VideoQuality.PROFILES[profile])
            mapOf(
                "vo" to "gpu", "gpu-context" to "android", "opengl-es" to "yes",
                "hwdec" to "mediacodec,mediacodec-copy", "ao" to "audiotrack",
                "loop-file" to "inf", "keep-open" to "yes", "osc" to "no", "osd-level" to "0", "sub" to "no",
                "audio-pitch-correction" to "yes",
                "mute" to if (muted) "yes" else "no",
                "pause" to if (wantPlaying) "no" else "yes",
                "speed" to playbackSpeed.coerceIn(0.25f, 3f).toString(),
                "pitch" to audioPitch.coerceIn(0.5f, 2f).toString()
            ).forEach { (k, v) -> player.setOptionString(k, v) }
            player.init()

            // A SurfaceTexture starts at 1x1: give it a real size before mpv attaches.
            val startShort = if (cap > 0) cap else 1080
            applySize(player, startShort * 16 / 9, startShort)

            player.addObserver(object : MPVLib.EventObserver {
                var w = 0L
                var h = 0L
                override fun eventProperty(property: String, value: Long) {
                    main.post {
                        if (mpv !== player) return@post
                        if (property == "video-params/dw") w = value
                        if (property == "video-params/dh") h = value
                        if (w <= 0 || h <= 0) return@post
                        val turned = (player.getPropertyInt("video-params/rotate") ?: 0) % 180 != 0
                        val vw = (if (turned) h else w).toInt()
                        val vh = (if (turned) w else h).toInt()
                        val scale = if (cap > 0) min(1f, cap.toFloat() / min(vw, vh)) else 1f
                        applySize(player, (vw * scale).roundToInt(), (vh * scale).roundToInt())
                        recoveryAttempts = 0
                        onSizeChanged(vw, vh)
                    }
                }

                // libmpv 1.0.0 only reports "an event happened": with loop-file=inf a file ends only on error or stop.
                override fun event(eventId: Int) {
                    if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) main.post {
                        if (mpv !== player) return@post
                        // Tells us whether the phone's decoder is used: "no" means slow software decoding.
                        val codec = player.getPropertyString("video-codec") ?: "?"
                        val hw = player.getPropertyString("hwdec-current") ?: "?"
                        val w = player.getPropertyInt("video-params/w") ?: 0
                        val h = player.getPropertyInt("video-params/h") ?: 0
                        val fps = player.getPropertyDouble("container-fps") ?: 0.0
                        VideoQuality.saveInfo(context, "$w×$h @ ${fps.roundToInt()} fps · $codec · hwdec: $hw")
                    }
                    if (eventId != MPVLib.MpvEvent.MPV_EVENT_END_FILE) return
                    main.post { if (mpv === player) fail(IllegalStateException("mpv: playback ended")) }
                }

                // Required by the interface in this version; only the Long form (video size) is used.
                override fun eventProperty(property: String) {}
                override fun eventProperty(property: String, value: Double) {}
                override fun eventProperty(property: String, value: Boolean) {}
                override fun eventProperty(property: String, value: String) {}
            })
            player.observeProperty("video-params/dw", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            player.observeProperty("video-params/dh", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            player.attachSurface(outputSurface)
            player.setOptionString("force-window", "yes")
            player.command(arrayOf("loadfile", pathFor(videoUri)))
        } catch (e: Exception) {
            fail(e)
        } catch (e: UnsatisfiedLinkError) {
            failed = true
            Log.e(TAG, "libmpv is missing for this CPU", e)
        }
    }

    private fun applySize(player: MPVLib, w: Int, h: Int) {
        bufferSizer?.invoke(w, h)
        player.setPropertyString("android-surface-size", "${w}x$h")
    }

    /** mpv cannot open content:// itself, so it gets a file descriptor which it closes. */
    private fun pathFor(value: String): String {
        val uri = Uri.parse(value)
        return when (uri.scheme) {
            "content" -> {
                val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("Cannot open $value")
                "fdclose://${fd.detachFd()}"
            }
            "file" -> uri.path ?: value
            else -> value
        }
    }

    fun seekTo(posMs: Long) { mpv?.command(arrayOf("seek", (posMs / 1000.0).toString(), "absolute")) }
    val currentPosition: Long get() = ((mpv?.getPropertyDouble("time-pos") ?: 0.0) * 1000).toLong()
    val duration: Long get() = ((mpv?.getPropertyDouble("duration") ?: 0.0) * 1000).toLong()

    fun setMuted(muted: Boolean) { mpv?.setPropertyBoolean("mute", muted) }
    fun setSpeed(speed: Float) { mpv?.setPropertyDouble("speed", speed.coerceIn(0.25f, 3f).toDouble()) }
    fun setPitch(pitch: Float) { mpv?.setPropertyDouble("pitch", pitch.coerceIn(0.5f, 2f).toDouble()) }

    val isPlayingNow: Boolean get() = !failed && mpv?.getPropertyBoolean("core-idle") == false

    fun pause() { wantPlaying = false; mpv?.setPropertyBoolean("pause", true) }

    fun resume() {
        wantPlaying = true
        if (failed) { recoveryAttempts = 0; restart?.invoke() }
        mpv?.setPropertyBoolean("pause", false)
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        val player = mpv ?: return
        mpv = null
        player.detachSurface()
        player.destroy()
    }
}
