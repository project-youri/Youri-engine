package com.youki.engine.engine

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import android.widget.TextView
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity
import com.youki.engine.livewallpaper.we.WeAssets
import kotlin.concurrent.thread

/**
 * Draws one scene with the NEW native engine, so it can be tried safely before it replaces the built-in one.
 * All engine calls happen on a single render thread.
 */
class NativePreviewActivity : BaseActivity(), SurfaceHolder.Callback {
    private lateinit var message: TextView
    private var renderThread: Thread? = null
    @Volatile private var running = false
    @Volatile private var size = 0 to 0
    @Volatile private var cursor = -1f to -1f

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val surfaceView = SurfaceView(this)
        message = TextView(this).apply { setPadding(48, 96, 48, 48); setTextColor(-1) }
        setContentView(FrameLayout(this).apply { setBackgroundColor(-16777216); addView(surfaceView); addView(message) })
        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { v, e ->
            cursor = if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) -1f to -1f
            else (e.x / v.width).coerceIn(0f, 1f) to (e.y / v.height).coerceIn(0f, 1f)
            true
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        size = width to height
        if (renderThread == null) start(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        running = false
        renderThread?.join(3000)   // the engine must let go of the surface before Android frees it
        renderThread = null
    }

    private fun start(surface: Surface) {
        val scene = intent.getStringExtra(EXTRA_SCENE) ?: return finish()
        val assets = if (WeAssets.isInstalled()) WeAssets.dir?.absolutePath.orEmpty() else ""
        running = true
        message.setText(R.string.ye_native_loading)
        renderThread = thread(name = "native-scene") {
            var (w, h) = size
            val props = java.io.File(scene, "user_props.json").takeIf { it.isFile }?.readText().orEmpty()
            val handle = NativeEngine.create(surface, scene, assets, props, w, h)
            if (handle == 0L) { show(NativeEngine.lastError()); return@thread }
            show("")
            val started = System.nanoTime()
            var failures = 0
            while (running) {
                val frameStart = System.nanoTime()
                if (size.first != w || size.second != h) {
                    w = size.first; h = size.second
                    NativeEngine.resize(handle, w, h)
                }
                val (cx, cy) = cursor
                if (NativeEngine.render(handle, (frameStart - started) / 1e9f, cx, cy)) failures = 0
                else if (++failures >= 30) { show(NativeEngine.lastError()); break }
                val spentMs = (System.nanoTime() - frameStart) / 1_000_000
                if (spentMs < 33) Thread.sleep(33 - spentMs)   // 30 fps
            }
            NativeEngine.destroy(handle)
        }
    }

    private fun show(text: String) = runOnUiThread { message.text = text }

    companion object { const val EXTRA_SCENE = "scene" }
}
