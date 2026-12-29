package com.youki.engine.activities

import android.os.Bundle
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import com.youki.engine.livewallpaper.engine.VideoEngine
import android.view.MotionEvent
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.shape.ShapeAppearanceModel
import com.youki.engine.R

class UnifiedVideoPlayerActivity : BaseActivity() {

    companion object {
        const val EXTRA_TITLE  = "extra_video_title"
        const val EXTRA_URI    = "extra_video_uri"
    }

    private lateinit var player     : VideoEngine
    private lateinit var playerView : TextureView
    private var surface: Surface? = null
    private var paused = false
    private lateinit var btnBack    : MaterialButton
    private lateinit var tvTitle    : TextView
    private lateinit var btnPlay    : MaterialButton

    // ══════════════════════════════════════════════════════════════════════
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        setContentView(R.layout.activity_video_player)
        bindViews()
        setupPlayer()
    }

    private fun bindViews() {
        playerView = findViewById(R.id.vp_player_view)
        btnBack    = findViewById(R.id.vp_btn_back)
        tvTitle    = findViewById(R.id.vp_title)
        btnPlay    = findViewById(R.id.vp_btn_play_pause)

        tvTitle.text = intent.getStringExtra(EXTRA_TITLE) ?: ""
        // Initial shape = circle (playing)
        btnPlay.shapeAppearanceModel =
            ShapeAppearanceModel.builder(this, R.style.ShapeAppearance_Vp_PlayBtn_Circle, 0).build()

        // Tapping the screen = play/pause
        playerView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                togglePlay()
            }
            true
        }

        btnBack.setOnClickListener { finish() }

        btnPlay.setOnClickListener { togglePlay() }
    }

    // ── Player (libmpv) — plays with no end ─────────────────────────────────
    private fun setupPlayer() {
        val uri = resolveUri()?.toString() ?: run { finish(); return }
        player = VideoEngine(this)
        playerView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                val out = Surface(texture)
                surface = out
                player.bufferSizer = { w, h -> texture.setDefaultBufferSize(w, h) }
                player.prepare(uri, out, muted = false, playbackSpeed = 1f, audioPitch = 1f, onSizeChanged = ::fit)
            }
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                player.release()
                surface?.release()
                surface = null
                return true
            }
        }
    }

    /** Letterbox the view to the video's aspect ratio. */
    private fun fit(videoW: Int, videoH: Int) {
        val parent = playerView.parent as android.view.View
        val scale = minOf(parent.width.toFloat() / videoW, parent.height.toFloat() / videoH)
        playerView.layoutParams = FrameLayout.LayoutParams(
            (videoW * scale).toInt(), (videoH * scale).toInt(), android.view.Gravity.CENTER
        )
    }

    private fun togglePlay() {
        paused = !paused
        if (paused) player.pause() else player.resume()
        morphBtn(!paused)
    }

    // ── Play/Pause button: circle = playing, squircle = paused ────────────────────
    private fun morphBtn(playing: Boolean) {
        btnPlay.animate().scaleX(0.80f).scaleY(0.80f).setDuration(80).withEndAction {
            btnPlay.icon = getDrawable(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow
            )
            val style = if (playing)
                R.style.ShapeAppearance_Vp_PlayBtn_Circle
            else
                R.style.ShapeAppearance_Vp_PlayBtn_Squircle
            btnPlay.shapeAppearanceModel =
                ShapeAppearanceModel.builder(this, style, 0).build()
            btnPlay.animate().scaleX(1f).scaleY(1f)
                .setDuration(160).setInterpolator(DecelerateInterpolator(2.5f)).start()
        }.start()
    }



    // ── Utils ─────────────────────────────────────────────────────────────
    private fun resolveUri(): android.net.Uri? {
        intent.getStringExtra(EXTRA_URI)?.let { return android.net.Uri.parse(it) }
        return intent.data
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onResume()  { super.onResume();  if (!paused) player.resume(); hideSystemBars() }
    override fun onPause()   { super.onPause();   player.pause() }
    override fun onDestroy() { super.onDestroy(); player.release() }
}
