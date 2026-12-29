package com.youki.engine.livewallpaper.service

import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import android.view.Surface
import com.youki.engine.livewallpaper.data.WallpaperConfig
import com.youki.engine.livewallpaper.data.WallpaperConfigRepository
import com.youki.engine.livewallpaper.data.WallpaperSlot
import com.youki.engine.livewallpaper.engine.AudioVisualizerEngine
import com.youki.engine.livewallpaper.engine.VideoEngine
import com.youki.engine.livewallpaper.gl.WallpaperGLRenderer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * YoukiGLWallpaperService — the actual service registered with the system as a live wallpaper.
 *
 * ┌────────────────────────────────────────────────────────────────────────┐
 * │  Ties all phases together here:                                        │
 * │   • Phase 5 (Room): watches [WallpaperConfigRepository.observeSlotConfigs]  │
 * │     so any change from the Editor screen is reflected "live" without   │
 * │     a manual restart.                                                   │
 * │   • Phases 1+2+3 (GL): [WallpaperGLRenderer] draws the frame with the  │
 * │     correct transform and colors on every cycle.                       │
 * │   • Phase 4 (Performance): [VideoEngine] controls the speed, and       │
 * │     WallpaperGLEngine.maxFps throttles the requestRender() rate.       │
 * └────────────────────────────────────────────────────────────────────────┘
 */
class YoukiGLWallpaperService : WallpaperService() {

    companion object {
        private const val TAG = "YoukiGLWallpaperService"
    }

    override fun onCreateEngine(): Engine = GLEngine()

    inner class GLEngine : Engine() {

        // An exception in a coroutine here used to take the whole ":wallpaper" process down — the wallpaper
        // just vanished. Now it's logged (shown as a non-fatal report in the app) and the engine keeps running.
        private val serviceScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate +
                CoroutineExceptionHandler { _, t ->
                    com.youki.engine.crash.CrashReporter.logNonFatal(
                        this@YoukiGLWallpaperService.applicationContext, "WallpaperService.coroutine", t
                    )
                }
        )
        private lateinit var glEngine: WallpaperGLEngine
        private lateinit var renderer: WallpaperGLRenderer
        private lateinit var videoEngine: VideoEngine
        private lateinit var weController: com.youki.engine.livewallpaper.we.WeController

        private var currentVideoUri: String? = null
        private var isVisible = false

        // ── New native engine (beta): owns the Surface instead of the GL engine while it draws a scene ──
        private var native: com.youki.engine.engine.NativeSceneRunner? = null
        private var nativeScene: String? = null
        private var nativeProps = 0L   // user_props.json as last loaded: editing it restarts the scene
        private val nativeFailed = HashSet<String>()
        private val mainThread = android.os.Handler(android.os.Looper.getMainLooper())

        /** True when [uri] is (now) drawn by the native engine; otherwise the GL engine gets the Surface back. */
        private fun useNative(config: com.youki.engine.livewallpaper.data.WallpaperConfig): Boolean {
            val uri = config.videoUri
            val holder = surfaceHolder
            val dir = if (uri in nativeFailed || !holder.surface.isValid) null
            else com.youki.engine.engine.NativeSwitch.sceneFor(applicationContext, uri)
            if (dir == null) { leaveNative(restoreGl = true); return false }
            val propsFile = java.io.File(dir, "user_props.json")
            val speed = config.playbackSpeed
            val fps = if (config.maxFps in 1..60) config.maxFps else 30
            native?.let {
                if (nativeScene == uri && nativeProps == propsFile.lastModified()) {
                    it.speed = speed; it.fps = fps    // live changes need no reload
                    return true
                }
            }

            leaveNative(restoreGl = false)
            videoEngine.release()
            weController.stop()
            glEngine.surfaceDestroyed()     // one producer per Surface
            pendingSurface = null
            val runner = com.youki.engine.engine.NativeSceneRunner(
                onFirstFrame = { com.youki.engine.engine.NativeSwitch.markDrawn(applicationContext) },
                onFailed = { why ->
                    android.util.Log.w("NativeScene", "falling back to the built-in engine: $why")
                    com.youki.engine.engine.NativeSwitch.markDrawn(applicationContext)
                    mainThread.post {
                        nativeFailed.add(uri)
                        currentVideoUri = null      // make applyCurrentConfig start it again, on the old engine
                        leaveNative(restoreGl = true)
                        applyCurrentConfig()
                    }
                }
            )
            com.youki.engine.engine.NativeSwitch.markLoading(applicationContext, dir)
            runner.setSize(surfaceW, surfaceH)
            runner.speed = speed
            runner.fps = fps
            runner.paused = !isVisible
            val assets = if (com.youki.engine.livewallpaper.we.WeAssets.isInstalled())
                com.youki.engine.livewallpaper.we.WeAssets.dir?.absolutePath.orEmpty() else ""
            nativeProps = propsFile.lastModified()
            val props = if (propsFile.isFile) runCatching { propsFile.readText() }.getOrDefault("") else ""
            runner.start(holder.surface, dir.absolutePath, assets, props)
            native = runner
            nativeScene = uri
            setTouchEventsEnabled(true)
            return true
        }

        private fun leaveNative(restoreGl: Boolean) {
            val runner = native ?: return
            runner.stop()
            native = null
            nativeScene = null
            if (restoreGl && surfaceHolder.surface.isValid) {
                glEngine.surfaceCreated(surfaceHolder)
                glEngine.surfaceChanged(surfaceW, surfaceH)
            }
        }
        private var playlistJob: kotlinx.coroutines.Job? = null

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)

            videoEngine = VideoEngine(this@YoukiGLWallpaperService)
            videoEngine.bufferSizer = { w, h -> renderer.setVideoBufferSize(w, h) }

            // Previously broken (frame throttling): previously there was an FpsLimiter that
            // filtered onFrameAvailable by comparing timestamps against an
            // "fpsLimit" the user set from the Editor — meaning real video
            // frames that actually arrived were being dropped if the chosen
            // number was lower than the video's actual frame rate. Now
            // onFrameAvailable is the single source of truth: any new actual
            // video frame = an immediate render request, with no artificial
            // intermediate counter/filter. Speed and the actual frame rate are
            // controlled only via the video's own playback speed
            // (VideoEngine.setSpeed), not by throttling the draw calls.
            renderer = WallpaperGLRenderer(
                onSurfaceReady = { surface -> onGLSurfaceReady(surface) },
                onFrameAvailable = {
                    if (isVisible) {
                        glEngine.requestRender()
                    }
                }
            )

            // Fix for Crash #2 — NPE in SurfaceView.onAttachedToWindow: we no
            // longer use GLSurfaceView at all here — replaced it with
            // [WallpaperGLEngine], which manages EGL manually with no
            // dependency on a real View/Window.
            glEngine = WallpaperGLEngine(renderer)
            weController = com.youki.engine.livewallpaper.we.WeController(
                this@YoukiGLWallpaperService, renderer
            ) { glEngine.requestRender() }

            motion = com.youki.engine.livewallpaper.gl.MotionController(this@YoukiGLWallpaperService, renderer) { glEngine.requestRender() }
            observeSlotConfigs()
            watchVideoFreeze()
            startOverlayTicker()

            // Lock ↔ home can change without the wallpaper being hidden/shown (unlock animation),
            // so re-check when the screen turns on and when the user unlocks.
            // EXPORTED on purpose: these are protected system broadcasts only the system can send,
            // and on Android 11–12 a "not exported" receiver would reject SystemUI as the sender.
            androidx.core.content.ContextCompat.registerReceiver(
                this@YoukiGLWallpaperService,
                screenStateReceiver,
                android.content.IntentFilter().apply {
                    addAction(android.content.Intent.ACTION_USER_PRESENT)
                    addAction(android.content.Intent.ACTION_SCREEN_ON)
                },
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
        }

        private val screenStateReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
                applyCurrentConfig()
            }
        }

        /**
         * Called the moment the GL context becomes ready — here we pass the Surface to ExoPlayer.
         *
         * FIX (Surface vs Flow race): we used to store pendingSurface right after
         * a one-line startVideo attempt, so if the Flow delivered the config
         * **before** the Surface was ready, startVideo would silently stop
         * (pendingSurface still null) with no later retry at all — this was one
         * of the causes of the infinite loading. Now we store pendingSurface
         * first, then run any pending videoUri that was waiting on the Surface.
         */
        /**
         * Self-heal for "the video froze but everything else keeps drawing": while the player says it is playing, new
         * pictures must keep arriving. If none came for 4 s, first start the video again on the same surface; if that
         * does not help either, build a fresh SurfaceTexture (which also re-binds the decoder).
         */
        private fun watchVideoFreeze() {
            serviceScope.launch {
                var strikes = 0
                while (isActive) {
                    delay(2000)
                    val uri = currentVideoUri ?: continue
                    if (!isVisible || com.youki.engine.livewallpaper.we.WeSupport.isEngineContent(uri)) { strikes = 0; continue }
                    val idleMs = (System.nanoTime() - renderer.lastFrameNanos) / 1_000_000L
                    if (renderer.videoWidth > 0 && videoEngine.isPlayingNow && idleMs > 4000) {
                        strikes++
                        android.util.Log.w(TAG, "Video frames stopped for ${idleMs}ms - healing (strike $strikes)")
                        if (strikes % 2 == 1) pendingSurface?.let { startVideo(uri, it) }
                        else glEngine.runOnGl { renderer.onSurfaceCreated(null, null) }
                    } else strikes = 0
                }
            }
        }

        private var lastTapAt = 0L

        /** Taps the launcher forwards to the wallpaper: press the real widget under the finger. */
        override fun onCommand(action: String?, x: Int, y: Int, z: Int, extras: android.os.Bundle?, resultRequested: Boolean): android.os.Bundle? {
            if (action == android.app.WallpaperManager.COMMAND_TAP || action == "android.wallpaper.tap") {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastTapAt > 250) {
                    lastTapAt = now
                    renderer.hitWidget(x.toFloat(), y.toFloat())?.let { (id, nx, ny) ->
                        com.youki.engine.livewallpaper.gl.WidgetStage.tap(id, nx, ny)
                    }
                }
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        private lateinit var motion: com.youki.engine.livewallpaper.gl.MotionController
        private var motionMode = com.youki.engine.livewallpaper.data.MotionSettings.DISABLED

        /** Keeps rendering while an overlay animates (rain, GIF, clock) – even over a still photo. */
        private fun startOverlayTicker() {
            serviceScope.launch {
                while (isActive) {
                    val ms = renderer.overlayFrameMs
                    delay(if (ms > 0) ms else 300L)
                    if (ms > 0 && isVisible) glEngine.requestRender()
                }
            }
        }

        private fun onGLSurfaceReady(surface: Surface) {
            pendingSurface = surface
            pendingVideoUri?.let { uri -> startVideo(uri, surface) }
        }

        private var pendingSurface: Surface? = null
        private var pendingVideoUri: String? = null

        // ── Which of the 4 slots is this engine showing right now? ────────────────
        //   slot = (lock screen or home screen) × (portrait or landscape)

        private var slotConfigs: Map<WallpaperSlot, WallpaperConfig> = emptyMap()
        private var surfaceW = 0
        private var surfaceH = 0
        private val keyguardManager by lazy { this@YoukiGLWallpaperService.getSystemService(android.app.KeyguardManager::class.java) }

        private fun currentOrientation(): WallpaperConfig.Orientation {
            val w = if (surfaceW > 0) surfaceW else renderer.screenWidth
            val h = if (surfaceH > 0) surfaceH else renderer.screenHeight
            return WallpaperConfig.orientationFor(w, h)
        }

        /**
         * Android 14+ tells each engine which screen it draws (getWallpaperFlags). An engine that
         * serves ONLY lock or ONLY home is decided by that. Otherwise (older Android, or one engine
         * shared by both screens) we look at whether the keyguard is showing right now.
         */
        private fun isLockContext(): Boolean {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                val flags = wallpaperFlags
                if (flags == android.app.WallpaperManager.FLAG_LOCK) return true
                if (flags == android.app.WallpaperManager.FLAG_SYSTEM) return false
            }
            return keyguardManager?.isKeyguardLocked == true
        }

        private fun currentSlot(): WallpaperSlot = WallpaperSlot.of(isLockContext(), currentOrientation())

        // ── Audio visualizer ─────────────────────────────────────────────────────

        private val audioViz = AudioVisualizerEngine()

        // Picture shown through the bars: the playing song's cover, or the user's own image.
        private val vizFill = com.youki.engine.livewallpaper.engine.VisualizerFillSource(this@YoukiGLWallpaperService) {
            renderer.setVisualizerFill(it)
            glEngine.requestRender()
        }

        /**
         * Starts/stops the audio capture to match the current wallpaper's visualizer settings.
         * It only listens while the wallpaper is VISIBLE and the visualizer is ON — otherwise it
         * is fully released (no battery, no microphone-indicator surprises).
         */
        private fun syncVisualizer(v: com.youki.engine.livewallpaper.data.VisualizerSettings) {
            audioViz.configure(v.bandCount, v.sensitivity, v.smoothing)
            audioViz.onLevels = {
                renderer.visualizerLevels = audioViz.levels
                glEngine.requestRender()
            }
            setTouchEventsEnabled((v.enabled && v.editOnHome) || weController.wantsTouch)
            if (v.enabled && isVisible) audioViz.start(this@YoukiGLWallpaperService) else audioViz.stop()
            if (v.enabled && isVisible) vizFill.sync(v) else vizFill.stop()
        }

        // ── Move / scale the visualizer with two fingers, right on the home screen ────
        //
        // Only while "Edit on home screen" is ON for this wallpaper. The launcher forwards touches
        // that land on empty space; we use the center of the two fingers to MOVE and the distance
        // between them to SCALE. Live preview while dragging, saved once when the fingers lift.

        private var gestureBase: WallpaperConfig? = null
        private var gestureConfig: WallpaperConfig? = null
        private var lastFocalX = 0f
        private var lastFocalY = 0f
        private var lastSpan = 0f

        override fun onTouchEvent(event: android.view.MotionEvent) {
            native?.let {
                if (surfaceW <= 0 || surfaceH <= 0) return
                val x = (event.x / surfaceW).coerceIn(0f, 1f)
                val y = (event.y / surfaceH).coerceIn(0f, 1f)
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_UP -> it.touch(x, y, isDown = false, isClick = true)
                    android.view.MotionEvent.ACTION_CANCEL -> it.touch(x, y, isDown = false, isClick = false)
                    else -> it.touch(x, y, isDown = true, isClick = false)
                }
                return
            }
            if (weController.wantsTouch) { weController.handleTouch(event); glEngine.requestRender(); return }       // web wallpapers: drag the duck, tap the water …
            val base = gestureBase ?: slotConfigs[currentSlot()]
            val bv = base?.visualizerFor(currentOrientation())
            if (base == null || bv == null || !bv.enabled || !bv.editOnHome) return
            val sw = renderer.screenWidth.toFloat()
            val sh = renderer.screenHeight.toFloat()
            if (sw <= 0f || sh <= 0f) return

            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount >= 2) {
                    gestureBase = base
                    gestureConfig = base
                    lastFocalX = (event.getX(0) + event.getX(1)) / 2f
                    lastFocalY = (event.getY(0) + event.getY(1)) / 2f
                    lastSpan = spanOf(event)
                }
                android.view.MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 2 && gestureConfig != null) {
                    val fx = (event.getX(0) + event.getX(1)) / 2f
                    val fy = (event.getY(0) + event.getY(1)) / 2f
                    val span = spanOf(event)
                    val factor = if (lastSpan > 1f) span / lastSpan else 1f
                    val cur = gestureConfig!!
                    val o = currentOrientation()
                    gestureConfig = cur.updateViz(o) { it.moved(o, (fx - lastFocalX) / sw, (fy - lastFocalY) / sh, factor) }
                    lastFocalX = fx; lastFocalY = fy; lastSpan = span
                    renderer.updateConfig(gestureConfig!!)
                    glEngine.requestRender()
                }
                android.view.MotionEvent.ACTION_POINTER_UP,
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    val done = gestureConfig
                    if (done != null && done !== gestureBase) {
                        val repo = WallpaperConfigRepository.get(this@YoukiGLWallpaperService)
                        serviceScope.launch(Dispatchers.IO) { repo.save(done) }   // → every process re-reads it
                    }
                    gestureBase = null
                    gestureConfig = null
                }
            }
        }

        private fun spanOf(e: android.view.MotionEvent): Float {
            val dx = e.getX(0) - e.getX(1)
            val dy = e.getY(0) - e.getY(1)
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }

        private fun observeSlotConfigs() {
            val repo = WallpaperConfigRepository.get(this@YoukiGLWallpaperService)
            serviceScope.launch {
                // If reading the database ever fails (e.g. it is locked for a moment by the app writing
                // to it from the other process), the old code let the observer die for good: the
                // wallpaper then ignored every later change or crashed. Now it logs and tries again.
                while (isActive) {
                    try {
                        repo.ensureAssignments() // something must be assigned, or the system "Set wallpaper" screen waits forever
                        repo.observeSlotConfigs().collectLatest { configs ->
                            slotConfigs = configs
                            applyCurrentConfig()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.youki.engine.crash.CrashReporter.logNonFatal(
                            this@YoukiGLWallpaperService.applicationContext, "WallpaperService.observe", e
                        )
                        delay(2000)
                    }
                }
            }
        }

        /**
         * Picks the config for the slot we're in right now and applies it: rendering settings,
         * audio/speed for the current orientation, and — only if it's a different video — switches
         * the video. Called when: the database changes, the device rotates, the screen turns on,
         * the user unlocks, or the wallpaper becomes visible.
         */
        private fun applyCurrentConfig() {
            val config = slotConfigs[currentSlot()] ?: return
            // While two fingers are moving the visualizer we show OUR live copy, not the saved one.
            renderer.updateConfig(gestureConfig ?: config)
            glEngine.maxFps = config.maxFps
            syncVisualizer(config.visualizerFor(currentOrientation()))

            // Audio/speed/pitch of the screen's CURRENT orientation only (never the other one's).
            val audio = config.audioPlaybackFor(currentOrientation())
            videoEngine.setMuted(audio.muted)
            videoEngine.setSpeed(audio.speed)
            videoEngine.setPitch(audio.pitch)
            weController.applyPlayback(audio.muted, audio.speed, audio.pitch)
            motionMode = config.extras.motion.mode
            if (::motion.isInitialized) motion.update(motionMode, isVisible, config.extras.motion.sensitivity)

            if (useNative(config)) {
                if (config.videoUri != currentVideoUri) updateWallpaperColors(config.videoUri)
                currentVideoUri = config.videoUri
                pendingVideoUri = config.videoUri
                return
            }
            if (config.videoUri != currentVideoUri) {
                currentVideoUri = config.videoUri
                pendingVideoUri = config.videoUri // always saved, regardless of whether the Surface is ready
                pendingSurface?.let { startVideo(config.videoUri, it) }
                updateWallpaperColors(config.videoUri)
            }
            glEngine.requestRender()
        }

        // ── Material You: tell the system what colors this wallpaper has ─────────

        @Volatile private var wallpaperColors: android.app.WallpaperColors? = null
        private var colorsJob: kotlinx.coroutines.Job? = null

        /** Called by the system when it builds the theme palette. Must be instant → return the cached value. */
        override fun onComputeColors(): android.app.WallpaperColors? = wallpaperColors

        private fun updateWallpaperColors(videoUri: String) {
            if (com.youki.engine.livewallpaper.we.WeSupport.isEngineContent(videoUri)) return   // no video to sample
            // WallpaperColors / Material You exist from Android 8.1; on plain 8.0 there is nothing to tell.
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O_MR1) return
            colorsJob?.cancel()
            colorsJob = serviceScope.launch {
                val colors = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    WallpaperColorExtractor.colorsFor(this@YoukiGLWallpaperService, videoUri)
                }
                if (colors != null) {
                    wallpaperColors = colors
                    notifyColorsChanged()   // → system calls onComputeColors() and re-themes
                }
            }
        }

        /** Android 14+: the engine moved between home / lock / both. */
        override fun onWallpaperFlagsChanged(which: Int) {
            super.onWallpaperFlagsChanged(which)
            applyCurrentConfig()
        }

        private fun startVideo(uri: String, surface: Surface) {
            if (uri.isBlank()) return
            // A Wallpaper Engine project (scene / web) is drawn by its own engine, not by the video player.
            if (com.youki.engine.livewallpaper.we.WeSupport.isProject(uri)) {
                videoEngine.release()
                renderer.updateVideoSize(0, 0)
                com.youki.engine.livewallpaper.we.WeSupport.projectDir(uri)?.let {
                    weController.start(java.io.File(it, "project.json"))
                setTouchEventsEnabled(true)
                }
                return
            }
            if (com.youki.engine.livewallpaper.we.WeSupport.isImage(uri)) {          // photo / GIF
                videoEngine.release()
                renderer.updateVideoSize(0, 0)
                com.youki.engine.livewallpaper.we.WeSupport.imageFile(uri)?.let { weController.startImage(it) }
                return
            }
            weController.stop()
            val config = renderer.config
            val audio = config.audioPlaybackFor(currentOrientation())
            // Previously broken (black screen until app restart): switching videos reuses
            // the same SurfaceTexture (see WallpaperGLRenderer.clearCurrentFrame
            // for the full explanation) — clear any stale frame state left by
            // the previous video before the new player starts writing to it.
            renderer.clearCurrentFrame()
            videoEngine.prepare(
                videoUri = uri,
                outputSurface = surface,
                muted = audio.muted,
                playbackSpeed = audio.speed,
                audioPitch = audio.pitch,
                onSizeChanged = { w, h ->
                    renderer.updateVideoSize(w, h)
                    glEngine.requestRender()
                },
                onPlaybackError = { error ->
                    // Before: any playback error (deleted file, an invalidated
                    // URI, an unsupported codec...) used to disappear silently
                    // and leave the user on infinite loading with no
                    // explanation at all. Now at least we see it in Logcat
                    // immediately: filter by "VideoEngine" or "GLEngine" to
                    // catch the real cause.
                    android.util.Log.e("GLEngine", "Video playback failed: $uri — ${error.message}")
                }
            )
            // Don't wait passively for the new player's first onFrameAvailable
            // — request a render now too, so a stuck/delayed first callback
            // doesn't leave the screen showing the previous (or a black) frame.
            glEngine.requestRender()
        }

        // startRenderLoop() (the separate delay() loop) was removed entirely —
        // see the full explanation in the onFrameAvailable comment above in
        // onCreate(). Rendering is now driven exclusively by actual incoming
        // video frames, filtered by the fpsLimiter rate, with no independent
        // timing loop that could drift over time.

        // ── Live wallpaper lifecycle ──────────────────────────────────────────────

        override fun onVisibilityChanged(visible: Boolean) {
            isVisible = visible
            native?.paused = !visible
            playlistJob?.cancel()
            if (visible && !isPreview) {
                // Checked only while visible: no alarms, no wake-ups while the screen is off.
                playlistJob = serviceScope.launch {
                    while (true) {
                        withContext(Dispatchers.IO) {
                            com.youki.engine.livewallpaper.data.Playlist.advanceIfDue(applicationContext)
                        }
                        delay(30_000L)
                    }
                }
            }
            if (visible) {
                glEngine.onResume()
                videoEngine.resume()
                weController.setVisible(true)
                if (::motion.isInitialized) motion.update(motionMode, true)
                applyCurrentConfig() // lock ↔ home may have changed while hidden
                // Request an immediate render the moment it becomes visible,
                // without waiting for the first new video frame (which might be
                // slightly delayed), so the screen doesn't stay stuck on the
                // last state (usually blank) when returning from the background.
                glEngine.requestRender()
            } else {
                audioViz.stop()
                vizFill.stop()
                videoEngine.pause()
                weController.setVisible(false)
                if (::motion.isInitialized) motion.update(motionMode, false)
                glEngine.onPause()
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            surfaceW = width
            surfaceH = height
            native?.setSize(width, height) ?: glEngine.surfaceChanged(width, height)
            // Rotating the device can change WHICH wallpaper is shown (portrait slot ↔ landscape
            // slot), not just how it's drawn — so re-pick the config for the new orientation.
            applyCurrentConfig()
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            glEngine.surfaceCreated(holder)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            leaveNative(restoreGl = false)
            currentVideoUri = null   // a new Surface starts the wallpaper again
            pendingSurface = null    // the old GL surface is gone with it
            glEngine.surfaceDestroyed()
        }

        override fun onDestroy() {
            super.onDestroy()
            leaveNative(restoreGl = false)
            audioViz.stop()
            vizFill.stop()
            weController.stop()
            if (::motion.isInitialized) motion.release()
            try { this@YoukiGLWallpaperService.unregisterReceiver(screenStateReceiver) } catch (_: Exception) { }
            serviceScope.cancel()
            // Patched: Crash — wrong teardown order. the old code used to release
            // renderer before glEngine — but glEngine still uses renderer (via
            // onDrawFrame) while it's being released. The correct order:
            //   1. Stop video playback first (no more frames)
            //   2. Stop the GL engine (ensures the last drawFrame has finished)
            //   3. Then release the renderer (GL resources are now safe to release)
            videoEngine.release()
            glEngine.release()   // calls surfaceDestroyed then quitSafely with a latch
            renderer.release()   // safe now: no active GL thread remains
        }
    }
}
