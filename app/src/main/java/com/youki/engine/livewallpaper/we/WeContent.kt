package com.youki.engine.livewallpaper.we

import android.content.Context

/**
 * Something a Wallpaper Engine project can draw instead of a video (a SCENE or a WEB page).
 * Created by [WeController]; drawn by the GL renderer on the GL thread.
 */
interface WeContent {
    /** true → needs a new frame ~30×/s (web pages). false → draws once and only when asked (scenes). */
    val animated: Boolean

    /** Milliseconds between frames while [animated] (33 = smooth, 1000 = a clock that only changes per second). */
    val frameMs: Long get() = 33L

    /** The user changed a project property (Extension section): re-read values. Any thread. */
    fun updateProperties(project: WeProject) {}

    /** Worker thread: parse files, decode pictures. No GL, no views. */
    fun prepareBackground() {}

    /** Main thread: create views (WebView) that must live on the UI thread. */
    fun attachMain(context: Context) {}

    /** Main thread, ~30×/s while [animated] and visible. [screenW]/[screenH] = current surface size. */
    fun tick(screenW: Int, screenH: Int, audio: FloatArray) {}

    fun setVisible(visible: Boolean) {}

    /**
     * A content that is just one picture (a photo / GIF) hands over its GPU texture [id, width, height] after
     * [draw]; the renderer places it with the editor's alignment, colour tuning and motion.
     */
    fun directTexture(): IntArray? = null

    /** True for a content that is just a picture (see [directTexture]). */
    val isDirectImage: Boolean get() = false

    /** Size of the picture this content draws (a scene's own width/height), or null = it fills whatever it is given. */
    fun contentSize(): IntArray? = null

    /** The scene reacts to the phone's tilt (camera parallax): the controller then feeds it sensor values. */
    val wantsTilt: Boolean get() = false

    /** Phone tilt relative to how it is usually held, each axis -1..1. Any thread. */
    fun setTilt(x: Float, y: Float) {}

    /** The user's playback choices (mute / speed / pitch) for this wallpaper. Main thread. */
    fun applyPlayback(muted: Boolean, speed: Float, pitch: Float) {}

    /** GL thread. Draw the full frame (clear + content). */
    fun draw(screenW: Int, screenH: Int)

    /** GL thread: the EGL context was recreated → every texture id is dead. */
    fun onGlContextLost()

    /** GL thread: free GPU objects. */
    fun glRelease()

    /** Main thread: free everything else. */
    fun release()
}
