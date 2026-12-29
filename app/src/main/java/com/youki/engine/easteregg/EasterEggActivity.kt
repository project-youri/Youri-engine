package com.youki.engine.easteregg

import android.app.Activity
import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.youki.engine.R
import kotlin.math.abs

/**
 * Easter Egg — ported from YoukiShell, now playing the new video
 * (res/raw/easter_egg.mp4). Opened by tapping the Version card 7 times in About.
 *
 * Kept from the original:
 *  - exit only by a clear horizontal swipe (or Back) — a plain tap never exits
 *  - 4 s fail-safe: if the video doesn't start, leave instead of a black screen forever
 *  - everything in try/catch → on any error exit cleanly
 *  - 30 CONTINUOUS seconds of watching unlocks the "Yuki" row in About
 *    (leaving the screen even for a moment restarts the count)
 *
 * Simplified: no user-picked media override and no font-scale hook (Youki Engine has neither).
 */
class EasterEggActivity : Activity(), SurfaceHolder.Callback {

    private var mediaPlayer: MediaPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var exiting = false
    private var started = false
    private lateinit var surfaceView: SurfaceView
    private lateinit var gestureDetector: GestureDetector

    private var watchStreakArmed = false
    private val watchStreakRunnable = Runnable {
        prefs(this).edit().putBoolean(PREF_YUKI_UNLOCKED, true).apply()
    }

    private val failSafe = Runnable { if (!started) exitEgg() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_easter_egg)
        // MUST come after setContentView: on Android 11+ window.insetsController is backed by the
        // DecorView, which doesn't exist yet before that (this was the NullPointerException crash).
        makeFullscreen()

        surfaceView = findViewById(R.id.egg_surface)
        val hintTv = findViewById<TextView>(R.id.egg_hint_tv)
        hintTv.setText(R.string.swipe_left_right_to_exit)

        val minDistancePx = SWIPE_MIN_DISTANCE_DP * resources.displayMetrics.density
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) > abs(dy) && abs(dx) > minDistancePx && abs(vx) > SWIPE_MIN_VELOCITY) {
                    exitEgg()
                    return true
                }
                return false
            }
        })
        val touch = View.OnTouchListener { _, ev -> gestureDetector.onTouchEvent(ev) }
        findViewById<View>(android.R.id.content).setOnTouchListener(touch)
        surfaceView.setOnTouchListener(touch)

        mainHandler.postDelayed({ hintTv.animate().alpha(0.65f).setDuration(800).start() }, 2000)

        surfaceView.holder.addCallback(this)
        mainHandler.postDelayed(failSafe, 4000)
    }

    // ── SurfaceHolder.Callback ────────────────────────────────────
    override fun surfaceCreated(holder: SurfaceHolder) {
        try {
            val uri = Uri.parse("android.resource://$packageName/${R.raw.easter_egg}")
            mediaPlayer = MediaPlayer().apply {
                setOnPreparedListener { mp ->
                    started = true
                    mainHandler.removeCallbacks(failSafe)
                    fitSurfaceToVideo(mp.videoWidth, mp.videoHeight)
                    isLooping = true
                    start()
                }
                setOnErrorListener { _, _, _ -> exitEgg(); true }
                setDataSource(this@EasterEggActivity, uri)
                setDisplay(holder)
                prepareAsync()
            }
        } catch (e: Exception) {
            exitEgg()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { releasePlayer() }

    // ── Lifecycle ─────────────────────────────────────────────────
    override fun onResume() {
        super.onResume()
        runCatching { mediaPlayer?.takeIf { started && !it.isPlaying }?.start() }
        if (!watchStreakArmed) {            // every resume = a fresh 30 s count
            watchStreakArmed = true
            mainHandler.postDelayed(watchStreakRunnable, WATCH_STREAK_MS)
        }
    }

    override fun onPause() {
        super.onPause()
        runCatching { mediaPlayer?.takeIf { it.isPlaying }?.pause() }
        mainHandler.removeCallbacks(watchStreakRunnable)   // streak broken
        watchStreakArmed = false
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        releasePlayer()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { exitEgg() }

    // ── Helpers ───────────────────────────────────────────────────
    private fun releasePlayer() {
        mediaPlayer?.runCatching {
            if (started && isPlaying) stop()
            release()
        }
        mediaPlayer = null
    }

    /** Letterbox/pillarbox the video so it keeps its aspect ratio. */
    private fun fitSurfaceToVideo(videoW: Int, videoH: Int) {
        if (videoW <= 0 || videoH <= 0) return
        val parent = surfaceView.parent as? View ?: return
        val screenW = parent.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val screenH = parent.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val videoRatio = videoW.toFloat() / videoH
        val screenRatio = screenW.toFloat() / screenH
        val (w, h) = if (videoRatio > screenRatio) screenW to (screenW / videoRatio).toInt()
                     else (screenH * videoRatio).toInt() to screenH
        surfaceView.layoutParams = (surfaceView.layoutParams as FrameLayout.LayoutParams).apply {
            width = w; height = h; gravity = Gravity.CENTER
        }
        surfaceView.requestLayout()
    }

    private fun makeFullscreen() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try { applyImmersive() } catch (_: Throwable) { /* fullscreen is cosmetic — never crash for it */ }
    }

    private fun applyImmersive() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { c ->
                c.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    private fun exitEgg() {
        if (exiting) return
        exiting = true
        mainHandler.removeCallbacksAndMessages(null)
        releasePlayer()
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, android.R.anim.fade_out)
    }

    companion object {
        private const val PREFS = "youki_engine_prefs"
        const val PREF_YUKI_UNLOCKED = "easter_egg_yuki_watch_unlocked"
        private const val WATCH_STREAK_MS = 30 * 1000L
        private const val SWIPE_MIN_DISTANCE_DP = 80
        private const val SWIPE_MIN_VELOCITY = 200f

        fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
