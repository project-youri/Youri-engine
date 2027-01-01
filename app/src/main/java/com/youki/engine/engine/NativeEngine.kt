package com.youki.engine.engine

import android.content.Context
import android.view.Surface

/**
 * The JNI surface of libyouriengine.so (youri-engine-core, android/youri-jni): the app's scene engine.
 * The build downloads the library from the engine's newest release and packs it into the APK.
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

    private val available: Boolean by lazy {
        // A phone this APK has no library for (not arm64) shows scenes as their preview picture.
        runCatching { System.loadLibrary("youriengine"); apiVersion() == API_VERSION }.getOrDefault(false)
    }

    fun load(@Suppress("UNUSED_PARAMETER") c: Context): Boolean = available
}
