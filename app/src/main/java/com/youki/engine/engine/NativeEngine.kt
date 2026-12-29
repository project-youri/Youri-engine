package com.youki.engine.engine

import android.content.Context
import android.view.Surface

/** The JNI surface of libyouriengine.so (youri-engine-core, android/youri-jni). */
object NativeEngine {
    const val API_VERSION = 3

    external fun apiVersion(): Int
    external fun inspectPackage(path: String): String
    external fun create(surface: Surface, scene: String, assetsDir: String, userProperties: String, width: Int, height: Int): Long
    external fun pointer(handle: Long, down: Boolean, clicked: Boolean)
    external fun render(handle: Long, timeSeconds: Float, cursorX: Float, cursorY: Float): Boolean
    external fun resize(handle: Long, width: Int, height: Int)
    external fun destroy(handle: Long)
    external fun lastError(): String

    private var ready: Boolean? = null

    /**
     * Loads the engine once: the copy bundled in the APK (added by the release workflow) or else the one
     * installed from Settings. False when there is none or it speaks another API version.
     */
    @Synchronized
    fun load(c: Context): Boolean {
        ready?.let { return it }
        val loaded = try {
            System.loadLibrary("youriengine"); true
        } catch (_: UnsatisfiedLinkError) {
            EngineManager.isInstalled(c) && runCatching { System.load(EngineManager.libraryFile(c).absolutePath) }.isSuccess
        }
        if (!loaded) return false   // not cached: it can still be installed later
        return runCatching { apiVersion() == API_VERSION }.getOrDefault(false).also { ready = it }
    }
}
