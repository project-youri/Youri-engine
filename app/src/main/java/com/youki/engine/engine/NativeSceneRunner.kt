package com.youki.engine.engine

import android.view.Surface
import kotlin.concurrent.thread

/** One scene drawn by the native engine onto one Surface, on its own thread (30 fps). */
class NativeSceneRunner(private val onFirstFrame: () -> Unit, private val onFailed: (String) -> Unit) {
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var width = 1
    @Volatile private var height = 1
    @Volatile private var cursorX = -1f
    @Volatile private var cursorY = -1f
    @Volatile var paused = false
    /** Playback speed of the scene's clock, and the frame cap. Both can change while running. */
    @Volatile var speed = 1f
    @Volatile var fps = 30
    @Volatile private var down = false
    private val clicked = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A finger on the screen: it is the scene's cursor, and lifting it is a click. */
    fun touch(x: Float, y: Float, isDown: Boolean, isClick: Boolean) {
        cursorX = x; cursorY = y; down = isDown
        if (isClick) clicked.set(true)
    }

    fun setSize(w: Int, h: Int) { width = w.coerceAtLeast(1); height = h.coerceAtLeast(1) }

    /** 0..1 across the screen; negative = no finger. */
    fun setCursor(x: Float, y: Float) { cursorX = x; cursorY = y }

    fun start(surface: Surface, scene: String, assets: String, userProperties: String = "") {
        running = true
        worker = thread(name = "native-scene") {
            var w = width
            var h = height
            val handle = NativeEngine.create(surface, scene, assets, userProperties, w, h)
            if (handle == 0L) { onFailed(NativeEngine.lastError()); return@thread }
            var sceneTime = 0f
            var last = System.nanoTime()
            var failures = 0
            var drewOne = false
            while (running) {
                if (paused) { Thread.sleep(200); continue }
                val frameStart = System.nanoTime()
                if (width != w || height != h) { w = width; h = height; NativeEngine.resize(handle, w, h) }
                // the scene has its own clock, so speed changes (and pauses) don't make it jump
                sceneTime += ((frameStart - last) / 1e9f).coerceAtMost(0.25f) * speed
                last = frameStart
                NativeEngine.pointer(handle, down, clicked.getAndSet(false))
                if (NativeEngine.render(handle, sceneTime, cursorX, cursorY)) {
                    failures = 0
                    if (!drewOne) { drewOne = true; onFirstFrame() }
                } else if (++failures >= 30) { onFailed(NativeEngine.lastError()); break }
                val spentMs = (System.nanoTime() - frameStart) / 1_000_000
                val frameMs = 1000L / fps.coerceIn(10, 60)
                if (spentMs < frameMs) Thread.sleep(frameMs - spentMs)
            }
            NativeEngine.destroy(handle)
        }
    }

    /** Returns once the engine has let go of the surface (or after a generous timeout). */
    fun stop() {
        running = false
        worker?.takeIf { it !== Thread.currentThread() }?.join(8000)
        worker = null
    }
}
