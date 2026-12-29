package com.youki.engine.livewallpaper.gl

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.youki.engine.livewallpaper.data.WallpaperConfig
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * WallpaperGLRenderer — the core of the live wallpaper engine.
 *
 * ┌────────────────────────────────────────────────────────────────────────┐
 * │  The flow:                                                              │
 * │   mpv ─(writes frames)→ SurfaceTexture ─(GL_TEXTURE_EXTERNAL_OES)→ │
 * │   Fragment Shader ─(applies MVP + colors)→ glDrawArrays → the screen    │
 * │                                                                          │
 * │  All of this happens directly on the GPU, so the CPU stays nearly idle │
 * │  = longer battery life.                                                 │
 * └────────────────────────────────────────────────────────────────────────┘
 *
 * This class is deliberately "dumb": it doesn't read from the database itself,
 * it only receives a ready [WallpaperConfig] via [updateConfig] from the
 * Service, which owns the coroutine scope and watches for changes. This
 * clearly separates "rendering" from "state management."
 */
class WallpaperGLRenderer(
    private val onSurfaceReady: (Surface) -> Unit,
    private val onFrameAvailable: (() -> Unit)? = null
) : GLSurfaceView.Renderer {

    companion object { private const val TAG = "WallpaperGLRenderer" }

    // FIX: onSurfaceCreated() is required to run on the GLThread (a requirement
    // from GLSurfaceView itself), but the code consuming onSurfaceReady (like
    // mpv.setVideoSurface) rejects any call from off the Main Thread. We
    // hop the callback over to Main via this Handler before it reaches any
    // external logic.
    private val mainHandler = Handler(Looper.getMainLooper())

    // ── GL handles ────────────────────────────────────────────────────────────
    private var videoProgram = 0
    private var bgProgram    = 0

    private var aPositionLoc = 0
    private var aTexCoordLoc = 0
    private var uMVPLoc      = 0
    private var uSTMatrixLoc = 0
    private var uTextureLoc  = 0
    private var uCCEnabledLoc = 0
    private var uBrightnessLoc = 0
    private var uContrastLoc   = 0
    private var uSaturationLoc = 0

    private var bgAPositionLoc = 0
    private var bgMVPLoc       = 0
    private var bgColorLoc     = 0

    private var oesTextureId = 0
    private lateinit var surfaceTexture: SurfaceTexture
    private val stMatrix = FloatArray(16)

    // ── State, made easy for the Service to update without touching GL directly ────────────────────
    @Volatile var config: WallpaperConfig = WallpaperConfig.default("")
    @Volatile var videoWidth = 0
    @Volatile var videoHeight = 0
    @Volatile var screenWidth = 0
    @Volatile var screenHeight = 0

    /**
     * The real device screen in pixels (set by the editor preview only). The visualizer's sizes are
     * exact pixels of the REAL screen, so a smaller preview must shrink them by the same ratio —
     * otherwise the bars look much bigger in the preview than on the actual wallpaper.
     * The wallpaper service draws on the real screen itself, so it leaves this unset (scale = 1).
     */
    @Volatile var referenceScreen: Pair<Int, Int>? = null

    fun vizPxScale(): Float {
        val ref = referenceScreen ?: return 1f
        if (screenWidth <= 0 || screenHeight <= 0) return 1f
        val long = maxOf(ref.first, ref.second).toFloat()
        val short = minOf(ref.first, ref.second).toFloat()
        val rw = if (screenWidth > screenHeight) long else short
        val rh = if (screenWidth > screenHeight) short else long
        return ((screenWidth / rw + screenHeight / rh) / 2f).coerceIn(0.05f, 1f)
    }

    // Audio visualizer: the bars are drawn after the video, from the latest levels the audio engine produced
    private val visualizerRenderer = VisualizerRenderer()

    /** Picture shown through the bars (song cover / user image). Safe from any thread. */
    fun setVisualizerFill(bitmap: android.graphics.Bitmap?) = visualizerRenderer.setFillBitmap(bitmap)
    @Volatile var visualizerLevels: FloatArray = FloatArray(0)

    // Wallpaper Engine content (scene / web) drawn INSTEAD of the video. Set from any thread.
    @Volatile private var weContent: com.youki.engine.livewallpaper.we.WeContent? = null
    private val weRetired = java.util.concurrent.ConcurrentLinkedQueue<com.youki.engine.livewallpaper.we.WeContent>()

    fun setWeContent(c: com.youki.engine.livewallpaper.we.WeContent?) {
        val old = weContent
        weContent = c
        if (old != null && old !== c) weRetired.add(old)     // its GPU objects are freed on the GL thread
    }

    private var frameAvailable = false
    private val frameLock = Object()

    /** When the last video frame arrived (nanoTime). The service uses it to notice a frozen video and heal it. */
    @Volatile var lastFrameNanos = 0L

    // Wallpaper Engine content goes through the same Alignment / Free / colour-tuning pipeline as a video
    private val composer = com.youki.engine.livewallpaper.we.WeComposer()

    // React to motion (tilt / home-screen scroll): set by MotionController, -1..1
    @Volatile var motionX = 0f
    @Volatile var motionY = 0f
    private fun motionStrength(): Float =
        if (config.extras.motion.mode == com.youki.engine.livewallpaper.data.MotionSettings.DISABLED) 0f else config.extras.motion.strength

    // Things placed on top of the wallpaper (effects, GIFs, widgets): never touched by motion / colour tuning
    private val overlays = OverlayRenderer()
    /** Which real widget (if any) is under a tap at ([x], [y]) pixels, and where inside it (0..1). */
    fun hitWidget(x: Float, y: Float) = overlays.hitWidget(if (config.extras.effectsOn(screenWidth > screenHeight)) config.extras.overlays else emptyList(), screenWidth, screenHeight, x, y)

    /** How often the overlays need a new frame (0 = none): the host keeps rendering at that pace. */
    val overlayFrameMs: Long get() = overlays.frameMs
    private fun drawOverlays() {
        // widgets are laid out for the REAL screen even when the editor preview is smaller, so what you see is what you get
        val refMin = referenceScreen?.let { minOf(it.first, it.second).toFloat() } ?: minOf(screenWidth, screenHeight).toFloat()
        // blur needs a still picture behind it: over a video / GIF / scene it is skipped (and costs nothing)
        val still = com.youki.engine.livewallpaper.we.WeSupport.isStillImage(config.videoUri)
        val items = if (!config.extras.effectsOn(screenWidth > screenHeight)) emptyList()
                    else if (still) config.extras.overlays
                    else config.extras.overlays.filter { !(it.type == com.youki.engine.livewallpaper.data.OverlayItem.EFFECT && it.kind == "blur") }
        overlays.draw(items, screenWidth, screenHeight, refMin)
    }

    fun updateConfig(newConfig: WallpaperConfig) { config = newConfig }

    fun updateVideoSize(w: Int, h: Int) { videoWidth = w; videoHeight = h }

    /**
     * FIX (black screen until app restart when switching wallpapers): when the
     * user changes the active video from the Editor while the wallpaper's GL
     * surface is already alive, onSurfaceCreated() is NOT called again by the
     * system (it only runs once, when the wallpaper first attaches) — so the
     * *same* SurfaceTexture instance keeps being reused across videos. The old
     * mpv is torn down and a new one is prepared on that same
     * SurfaceTexture (see YoukiGLWallpaperService.observeActiveConfig), but
     * frameAvailable stays at whatever it was left at from the previous video.
     * If the new player's very first onFrameAvailable callback lands in a way
     * that races with this state (or is briefly delayed), onDrawFrame() just
     * keeps re-displaying nothing new — a black frame — until something else
     * forces a fresh render, which in practice only happened on a full app/
     * wallpaper restart (a real onSurfaceCreated rebirth).
     *
     * The fix: explicitly clear the stale frame flag right before a new video
     * is prepared, so the renderer doesn't hold onto pre-switch state.
     * Combined with requestRender() being called again right after
     * VideoEngine.prepare() (see startVideo()), this guarantees a fresh draw
     * is attempted as soon as the new player's first real frame arrives,
     * instead of only reacting when the old frameAvailable flag has been left
     * in a way that produces one.
     */
    fun clearCurrentFrame() {
        synchronized(frameLock) { frameAvailable = false }
    }

    // ── GLSurfaceView.Renderer ───────────────────────────────────────────────

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        // Resolved issue: Freeze/Glitch — GLSurfaceView EGL context recreation.
        // GLSurfaceView recreates the EGL context on every onResume() — meaning
        // onSurfaceCreated() gets called again after every pause/resume (e.g.
        // the user presses Home and comes back, or opens Settings and exits).
        //
        // The problem was: released=true left over from the previous session
        // makes onDrawFrame() return immediately → a white/frozen screen with
        // nothing drawn on it. Also the old SurfaceTexture is tied to an
        // oesTextureId that's already been deleted from the previous GPU context.
        //
        // The fix: onSurfaceCreated() = a full "rebirth" — we reinitialize
        // every GL resource and reset released=false before any drawing.
        //
        // Note: releasing the old surfaceTexture here is safe because we're on
        // the GL thread and no other GL thread is running at the same time
        // (GLSurfaceView guarantees this).
        released = false
        if (::surfaceTexture.isInitialized) {
            try {
                surfaceTexture.setOnFrameAvailableListener(null)
                surfaceTexture.release()
            } catch (_: Exception) {}
        }
        if (videoProgram != 0) { GLES20.glDeleteProgram(videoProgram); videoProgram = 0 }
        if (bgProgram != 0) { GLES20.glDeleteProgram(bgProgram); bgProgram = 0 }
        if (oesTextureId != 0) { GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0); oesTextureId = 0 }

        videoProgram = GLProgram.build(Shaders.VERTEX_SHADER, Shaders.FRAGMENT_SHADER)
        aPositionLoc  = GLES20.glGetAttribLocation(videoProgram, "aPosition")
        aTexCoordLoc  = GLES20.glGetAttribLocation(videoProgram, "aTextureCoord")
        uMVPLoc       = GLES20.glGetUniformLocation(videoProgram, "uMVPMatrix")
        uSTMatrixLoc  = GLES20.glGetUniformLocation(videoProgram, "uSTMatrix")
        uTextureLoc   = GLES20.glGetUniformLocation(videoProgram, "sTexture")
        uCCEnabledLoc = GLES20.glGetUniformLocation(videoProgram, "uColorCorrectionEnabled")
        uBrightnessLoc = GLES20.glGetUniformLocation(videoProgram, "uBrightness")
        uContrastLoc   = GLES20.glGetUniformLocation(videoProgram, "uContrast")
        uSaturationLoc = GLES20.glGetUniformLocation(videoProgram, "uSaturation")

        bgProgram = GLProgram.build(Shaders.SOLID_COLOR_VERTEX_SHADER, Shaders.SOLID_COLOR_FRAGMENT_SHADER)
        bgAPositionLoc = GLES20.glGetAttribLocation(bgProgram, "aPosition")
        bgMVPLoc       = GLES20.glGetUniformLocation(bgProgram, "uMVPMatrix")
        bgColorLoc     = GLES20.glGetUniformLocation(bgProgram, "uColor")

        visualizerRenderer.onSurfaceCreated()
        composer.onGlContextLost()
        overlays.onGlContextLost()
        weContent?.onGlContextLost()
        lastFrameNanos = System.nanoTime()

        oesTextureId = createOESTexture()
        surfaceTexture = SurfaceTexture(oesTextureId)
        surfaceTexture.setOnFrameAvailableListener {
            synchronized(frameLock) { frameAvailable = true }
            lastFrameNanos = System.nanoTime()
            // FIX: before, the Service's periodic loop (gated by isVisible +
            // an FPS limiter) was the only source of requestRender() — if the
            // onVisibilityChanged call was delayed or broke, the first frame
            // would draw and then everything would go completely still (this
            // was one cause of the visible "infinite loading"). Now every new
            // video frame from mpv requests its own immediate render,
            // regardless of any external loop.
            onFrameAvailable?.invoke()
        }

        val surface = Surface(surfaceTexture)
        mainHandler.post { onSurfaceReady(surface) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        screenWidth = width
        screenHeight = height
    }

    override fun onDrawFrame(gl: GL10?) {
        // FIX: if release() gets called from another thread (onDestroy) at the
        // same time the GL thread is trying to draw,
        // surfaceTexture.updateTexImage() on a released object =
        // IllegalStateException/crash. We check released first.
        if (released) return
        while (true) { (weRetired.poll() ?: break).glRelease() }
        weContent?.let { we ->
            val ms = motionStrength()
            val bgc = parseColor(config.backgroundColor)
            if (we.isDirectImage) {                            // a photo / GIF: its draw() only uploads the picture
                we.draw(screenWidth, screenHeight)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, screenWidth, screenHeight)
                GLES20.glClearColor(bgc[0], bgc[1], bgc[2], bgc[3])
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                we.directTexture()?.let {
                    composer.blit(it[0], config, it[1], it[2], screenWidth, screenHeight, bgc, ms, motionX, motionY, flipY = true)
                }
            } else if (!(composer.needed(config, screenWidth, screenHeight, ms > 0f) &&
                    composer.draw(we, config, bgc, screenWidth, screenHeight, ms, motionX, motionY))) {
                we.draw(screenWidth, screenHeight)         // plain cover (or no off-screen path): straight to the screen
            }
            drawOverlays()                                 // effects / GIFs / widgets first …
            visualizerRenderer.draw(                       // … the audio bars on TOP of everything (blur included)
                config.visualizerFor(WallpaperConfig.orientationFor(screenWidth, screenHeight)),
                visualizerLevels, screenWidth, screenHeight,
                WallpaperConfig.orientationFor(screenWidth, screenHeight), vizPxScale()
            )
            return
        }
        synchronized(frameLock) {
            if (frameAvailable) {
                surfaceTexture.updateTexImage()
                surfaceTexture.getTransformMatrix(stMatrix)
                frameAvailable = false
            }
        }

        // ── Step 1: clear the screen with the defined background color ─────
        val bg = parseColor(config.backgroundColor)
        GLES20.glClearColor(bg[0], bg[1], bg[2], bg[3])
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        // Redraw a solid quad with the same color (guarantees coverage even if the video is partially transparent)
        drawBackgroundQuad(bg)

        // ── Step 2: draw the video frame on top with the computed MVP matrix ─────────────
        if (videoWidth > 0 && videoHeight > 0) {
            drawVideoFrame()
        }

        // Overlays first, then the audio bars on TOP of everything (blur included)
        drawOverlays()
        visualizerRenderer.draw(
            config.visualizerFor(WallpaperConfig.orientationFor(screenWidth, screenHeight)),
            visualizerLevels, screenWidth, screenHeight,
            WallpaperConfig.orientationFor(screenWidth, screenHeight), vizPxScale()
        )
    }

    // ── Drawing ─────────────────────────────────────────────────────────────────

    private fun drawBackgroundQuad(color: FloatArray) {
        GLES20.glUseProgram(bgProgram)
        GLES20.glEnableVertexAttribArray(bgAPositionLoc)
        Quad.vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(
            bgAPositionLoc, Quad.COORDS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, Quad.vertexBuffer
        )
        GLES20.glUniformMatrix4fv(bgMVPLoc, 1, false, TransformMatrix.identity(), 0)
        GLES20.glUniform4fv(bgColorLoc, 1, color, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, Quad.VERTEX_COUNT)
        GLES20.glDisableVertexAttribArray(bgAPositionLoc)
    }

    private fun drawVideoFrame() {
        GLES20.glUseProgram(videoProgram)

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        Quad.vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(
            aPositionLoc, Quad.COORDS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, Quad.vertexBuffer
        )

        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        Quad.texCoordBuffer.position(0)
        GLES20.glVertexAttribPointer(
            aTexCoordLoc, Quad.TEX_COORDS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, Quad.texCoordBuffer
        )

        val mvp = MotionTransform.apply(
            TransformMatrix.build(config, videoWidth, videoHeight, screenWidth, screenHeight), motionStrength(), motionX, motionY)
        GLES20.glUniformMatrix4fv(uMVPLoc, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(uSTMatrixLoc, 1, false, stMatrix, 0)

        // ── Phase 3: pass the color values to the shader ────────────────────────────
        GLES20.glUniform1i(uCCEnabledLoc, if (config.colorCorrectionEnabled) 1 else 0)
        GLES20.glUniform1f(uBrightnessLoc, config.brightness)
        GLES20.glUniform1f(uContrastLoc, config.contrast)
        GLES20.glUniform1f(uSaturationLoc, config.saturation)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniform1i(uTextureLoc, 0)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, Quad.VERTEX_COUNT)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun createOESTexture(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val id = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    /** Converts "#AARRGGBB" into [r,g,b,a] with 0f..1f values as OpenGL needs them */
    private fun parseColor(hex: String): FloatArray {
        return try {
            val clean = hex.removePrefix("#")
            val argb = clean.toLong(16)
            val a = ((argb shr 24) and 0xFF) / 255f
            val r = ((argb shr 16) and 0xFF) / 255f
            val g = ((argb shr 8)  and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            floatArrayOf(r, g, b, a)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid color hex: $hex, falling back to black")
            floatArrayOf(0f, 0f, 0f, 1f)
        }
    }

    // Fix for Crash — Use-After-Release + leaked GL resources:
    // The old release() only released the SurfaceTexture and ignored:
    //   1. oesTextureId — a texture registered on the GPU that stays reserved forever
    //   2. videoProgram / bgProgram — GL programs that never get deleted
    //   3. surfaceTexture.setOnFrameAvailableListener — stays active and could
    //      fire a callback after release → onFrameAvailable gets called on
    //      released objects = crash
    //
    // The fix: release everything in the correct order:
    //   First: disconnect the listener so no new callback can arrive
    //   Second: release the SurfaceTexture
    //   Third: delete the GL resources (must be on the same EGL thread — but
    //   here WallpaperGLEngine already calls release() from the GL thread via surfaceDestroyed)
    @Volatile private var released = false

    /** Size the video decoder draws at (SurfaceTexture is safe to resize from any thread). */
    fun setVideoBufferSize(w: Int, h: Int) {
        if (::surfaceTexture.isInitialized) surfaceTexture.setDefaultBufferSize(w, h)
    }

    fun release() {
        if (released) return
        released = true
        try { composer.release(); overlays.release() } catch (_: Throwable) { }
        if (::surfaceTexture.isInitialized) {
            // Disconnect the listener first — prevents any callback after release
            surfaceTexture.setOnFrameAvailableListener(null)
            surfaceTexture.release()
        }
        // Delete the GL resources if the program is still valid
        if (videoProgram != 0) { GLES20.glDeleteProgram(videoProgram); videoProgram = 0 }
        if (bgProgram != 0) { GLES20.glDeleteProgram(bgProgram); bgProgram = 0 }
        if (oesTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
    }
}
