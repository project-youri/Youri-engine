package com.youki.engine.utils

import android.content.Context
import android.util.Log

/** Minimal logger kept so engine code can report "soft" failures (no crash screen in Youki Engine). */
object StrictDebugMode {
    private const val TAG = "YoukiEngine"

    @Suppress("UNUSED_PARAMETER")
    fun logFailure(context: Context, source: String, detail: String, throwable: Throwable? = null) {
        Log.e(TAG, "[SOFT FAILURE] $source: $detail", throwable)
    }
}
