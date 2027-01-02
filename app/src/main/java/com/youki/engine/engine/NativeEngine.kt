package com.youki.engine.engine

import android.content.Context
import android.view.Surface

/**
 * The JNI surface of libyouriengine.so (youri-engine-core, android/youri-jni): the app's scene engine.
 * [EngineManager] downloads the library; it is not part of the APK.
 */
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

    private var ready = false

    /** True once the downloaded library is loaded. A newer download takes effect when the app restarts. */
    @Synchronized
    fun load(c: Context): Boolean {
        if (!ready && EngineManager.isInstalled(c)) {
            ready = runCatching {
                System.load(EngineManager.libraryFile(c).absolutePath); apiVersion() == API_VERSION
            }.getOrDefault(false)
        }
        return ready
    }
}
