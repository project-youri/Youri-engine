package com.youki.engine.livewallpaper.gl

import android.opengl.Matrix

/** "React to motion": zoom the picture a little and slide it, so the edges never show. */
object MotionTransform {
    /** @param strength 0..1, [mx] / [my] -1..1 (right / up) */
    fun apply(mvp: FloatArray, strength: Float, mx: Float, my: Float): FloatArray {
        if (strength <= 0f) return mvp
        val zoom = 1f + 0.10f * strength
        val m = FloatArray(16)
        Matrix.setIdentityM(m, 0)
        Matrix.translateM(m, 0, mx.coerceIn(-1f, 1f) * 0.09f * strength, my.coerceIn(-1f, 1f) * 0.09f * strength, 0f)
        Matrix.scaleM(m, 0, zoom, zoom, 1f)
        val out = FloatArray(16)
        Matrix.multiplyMM(out, 0, m, 0, mvp, 0)
        return out
    }
}
