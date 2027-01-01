package com.youki.engine.livewallpaper.we

import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import com.youki.engine.livewallpaper.gl.WallpaperGLRenderer
import java.io.File
import kotlin.concurrent.thread

/**
 * Starts / stops a Wallpaper Engine project on a [WallpaperGLRenderer] (for the wallpaper service or
 * the editor preview). Loading happens on a worker thread; web pages are ticked ~30×/s while visible.
 */
class WeController(
    private val context: Context,
    private val renderer: WallpaperGLRenderer,
    private val requestRender: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var content: WeContent? = null
    private var visible = true
    private var token = 0
    private var observer: FileObserver? = null
    private var playback: Triple<Boolean, Float, Float>? = null

    // phone tilt → camera parallax
    private var tiltOn = false
    private var baseX = Float.NaN; private var baseY = Float.NaN
    private val tiltListener = object : android.hardware.SensorEventListener {
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            val gx = e.values[0]; val gy = e.values[1]
            if (baseX.isNaN()) { baseX = gx; baseY = gy }
            baseX += (gx - baseX) * 0.01f; baseY += (gy - baseY) * 0.01f      // "how the phone is usually held" drifts slowly
            content?.setTilt(((baseX - gx) / 4f).coerceIn(-1f, 1f), ((gy - baseY) / 4f).coerceIn(-1f, 1f))
            requestRender()
        }
    }

    private fun updateTilt() {
        val want = visible && content?.wantsTilt == true
        if (want == tiltOn) return
        tiltOn = want
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? android.hardware.SensorManager ?: return
        if (want) {
            baseX = Float.NaN
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)?.let {
                sm.registerListener(tiltListener, it, android.hardware.SensorManager.SENSOR_DELAY_GAME)
            }
        } else sm.unregisterListener(tiltListener)
    }

    private val loop = object : Runnable {
        override fun run() {
            val c = content ?: return
            if (!visible || !c.animated) return
            c.tick(renderer.screenWidth, renderer.screenHeight, renderer.visualizerLevels)
            requestRender()
            main.postDelayed(this, c.frameMs)
        }
    }

    /** @param projectJson the project.json of an imported project */
    /** A photo / GIF wallpaper. */
    fun startImage(file: File) {
        stop()
        val my = ++token
        thread(name = "we-image") {
            val c = ImageContent(file)
            try { c.prepareBackground() } catch (_: Throwable) { }
            main.post {
                if (my != token) { c.release(); return@post }
                content = c
                renderer.setWeContent(c)
                c.setVisible(visible)
                restartLoop()
                requestRender()
            }
        }
    }

    fun start(projectJson: File) {
        stop()
        val my = ++token
        val dir = projectJson.parentFile ?: return
        thread(name = "we-load") {
            val project = WeProject.read(dir)
            val c: WeContent? = if (project == null) null else when (project.type) {
                "web" -> WebContent(project)
                else -> null
            }
            // Scenes are drawn by the native engine. Here (editor preview, or a scene it cannot load) their
            // preview picture stands in.
            if (project?.type == "scene") {
                val still = project.preview?.let { File(dir, it) }?.takeIf { it.isFile }
                main.post { if (my == token && still != null) startImage(still) }
                return@thread
            }
            try { c?.prepareBackground() } catch (_: Throwable) { }
            main.post {
                if (my != token || c == null) { c?.release(); return@post }
                try { c.attachMain(context) } catch (_: Throwable) { c.release(); return@post }
                content = c
                watchProperties(dir)
                renderer.setWeContent(c)
                c.setVisible(visible)
                playback?.let { c.applyPlayback(it.first, it.second, it.third) }
                updateTilt()
                restartLoop()
                requestRender()
            }
        }
    }

    /**
     * The Extension section (editor) writes the user's choices to user_props.json — possibly from the
     * other process — so watch that file and apply every change live.
     */
    @Suppress("DEPRECATION")
    private fun watchProperties(dir: File) {
        observer?.stopWatching()
        observer = object : FileObserver(dir.absolutePath, CLOSE_WRITE or MOVED_TO or DELETE) {
            override fun onEvent(event: Int, path: String?) {
                if (path != WeProject.USER_FILE) return
                thread(name = "we-props") {
                    val p = WeProject.read(dir) ?: return@thread
                    main.post {
                        content?.updateProperties(p)
                        restartLoop()
                        requestRender()
                    }
                }
            }
        }.also { it.startWatching() }
    }

    fun stop() {
        token++
        observer?.stopWatching(); observer = null
        main.removeCallbacks(loop)
        val c = content
        content = null
        updateTilt()
        if (c != null) {
            renderer.setWeContent(null)      // the renderer frees the GPU side on the GL thread
            c.release()
            requestRender()
        }
    }

    /** Mute / speed / pitch from the editor. Remembered so a project that loads later gets them too. */
    fun applyPlayback(muted: Boolean, speed: Float, pitch: Float) {
        playback = Triple(muted, speed, pitch)
        content?.applyPlayback(muted, speed, pitch)
    }

    /** A web wallpaper wants the touches the launcher sends to the wallpaper. */
    val wantsTouch: Boolean get() = content is WebContent

    fun handleTouch(e: android.view.MotionEvent): Boolean =
        (content as? WebContent)?.handleTouch(e, renderer.screenWidth, renderer.screenHeight) ?: false

    fun setVisible(v: Boolean) {
        visible = v
        content?.setVisible(v)
        updateTilt()
        if (v) restartLoop() else main.removeCallbacks(loop)
    }

    private fun restartLoop() {
        main.removeCallbacks(loop)
        val c = content
        if (c != null && c.animated && visible) main.post(loop)
    }

}
