package com.youki.engine.livewallpaper.gl

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.youki.engine.livewallpaper.data.MotionSettings

/**
 * "React to motion": turns the phone's tilt into the
 * renderer's motionX / motionY (-1..1). The renderer then slides + slightly zooms the wallpaper itself.
 */
class MotionController(
    context: Context,
    private val renderer: WallpaperGLRenderer,
    private val onChange: () -> Unit
) : SensorEventListener {
    private val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var mode = MotionSettings.DISABLED
    private var visible = false
    private var registered = false
    private var baseX = Float.NaN
    private var baseY = Float.NaN
    private var smoothX = 0f
    private var smoothY = 0f
    private var sens = 0.5f

    /** Call whenever the setting or the wallpaper's visibility changes. */
    fun update(mode: String, visible: Boolean, sensitivity: Float = 0.5f) {
        this.mode = mode; this.visible = visible
        this.sens = sensitivity.coerceIn(0f, 1f)
        val wantSensor = visible && mode == MotionSettings.DEVICE
        if (wantSensor && !registered) {
            baseX = Float.NaN
            sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                registered = sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        } else if (!wantSensor && registered) {
            sm?.unregisterListener(this); registered = false
        }
        if (mode == MotionSettings.DISABLED) { smoothX = 0f; smoothY = 0f; renderer.motionX = 0f; renderer.motionY = 0f; onChange() }
        if (mode == MotionSettings.DEVICE && !registered) { renderer.motionX = 0f; renderer.motionY = 0f }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val gx = e.values[0]; val gy = e.values[1]
        if (baseX.isNaN()) { baseX = gx; baseY = gy }
        baseX += (gx - baseX) * 0.01f; baseY += (gy - baseY) * 0.01f        // "how the phone is usually held" drifts slowly
        // sensitivity 0..1 → a full slide needs 6 m/s² of tilt (calm) down to 1.2 m/s² (touchy)
        val range = 6f - 4.8f * sens
        val tx = (-(gx - baseX) / range).coerceIn(-1f, 1f)
        val ty = ((gy - baseY) / range).coerceIn(-1f, 1f)
        smoothX += (tx - smoothX) * 0.15f; smoothY += (ty - smoothY) * 0.15f
        renderer.motionX = smoothX; renderer.motionY = smoothY
        onChange()
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    fun release() { try { sm?.unregisterListener(this) } catch (_: Throwable) { }; registered = false }
}
