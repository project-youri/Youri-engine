package com.youki.engine.livewallpaper.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns "whatever the phone is playing" into bar heights (0..1), one value per bar.
 *
 * Source: android.media.audiofx.Visualizer on audio session 0 = the global output mix, so it works
 * with any music app without that app's cooperation. It needs RECORD_AUDIO (and MODIFY_AUDIO_SETTINGS);
 * it does NOT record the microphone — it only reads the frequency spectrum of the playing sound.
 *
 * FFT → bars: the spectrum is split into [barCount] bands spaced on a LOG scale (40 Hz … 16 kHz, like
 * hearing works), the loudest bin of each band is converted to dB, then mapped to 0..1. The spectrum only
 * arrives ~20 times a second, so the bars are eased towards it on their own ~60 Hz clock: they rise and fall
 * smoothly (rising a little quicker than falling) instead of jumping from one reading to the next.
 *
 * [demo] = synthetic moving bars (no permission, no audio) — used by the editor preview so you can
 * judge the shape even when nothing is playing.
 */
class AudioVisualizerEngine {

    /** Latest bar heights 0..1 (a fresh array each update, safe to read from the GL thread). */
    @Volatile var levels: FloatArray = FloatArray(0)
        private set

    /** Called after every update (any thread) — used to ask the renderer for a new frame. */
    @Volatile var onLevels: (() -> Unit)? = null

    @Volatile var demo = false

    private var barCount = 32
    private var sensitivity = 1f
    private var smoothing = 0.6f
    @Volatile private var target = FloatArray(0)     // what the music says now (written by the audio thread)
    private var shown = FloatArray(0)                // what is drawn: eased towards [target] (main thread)
    private var lastTickNanos = 0L
    private var ticking = false
    private var bandMax = FloatArray(0)
    private var bandMin = FloatArray(0)

    private companion object {
        const val BAND_MAX_DECAY = 0.993f   // ceiling forgets a loud peak in ~ 3-4 s (at ~20 updates/s)
        const val BAND_MIN_RISE = 0.0015f   // floor creeps up so a once-quiet moment isn't remembered forever
        const val MIN_RANGE = 0.10f         // never stretch tiny noise into full-height bars
        const val TICK_MS = 16L             // ~60 updates a second
    }

    private var visualizer: Visualizer? = null
    private var demoRunning = false
    private var demoPhase = 0f
    private val mainHandler = Handler(Looper.getMainLooper())

    val isRunning: Boolean get() = visualizer != null || demoRunning

    fun configure(barCount: Int, sensitivity: Float, smoothing: Float) {
        val n = barCount.coerceIn(1, 256)
        if (n != this.barCount || target.size != n) {
            this.barCount = n
            target = FloatArray(n)
            shown = FloatArray(n)
            levels = FloatArray(n)
            bandMax = FloatArray(0); bandMin = FloatArray(0)
        }
        this.sensitivity = sensitivity
        this.smoothing = smoothing
    }

    /**
     * Starts producing levels. Returns false if real audio can't be captured (no permission, or the
     * device refuses to give out the global audio session) — the caller just shows resting bars.
     */
    fun start(context: Context): Boolean {
        if (demo) { startDemo(); return true }
        if (visualizer != null) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val v = Visualizer(0)   // 0 = the global output mix
            v.enabled = false
            v.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
            v.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}
                    override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (fft != null) processFft(fft, samplingRate)
                    }
                },
                Visualizer.getMaxCaptureRate(), false, true
            )
            v.enabled = true
            visualizer = v
            startTicker()
            true
        } catch (_: Throwable) {
            // RuntimeException / UnsupportedOperationException / SecurityException: this phone or
            // this Android version won't hand out the global session. Nothing to crash over.
            stop()
            false
        }
    }

    fun stop() {
        demoRunning = false
        ticking = false
        mainHandler.removeCallbacksAndMessages(null)
        visualizer?.let {
            try { it.enabled = false } catch (_: Throwable) { }
            try { it.release() } catch (_: Throwable) { }
        }
        visualizer = null
    }

    // ── Real audio ────────────────────────────────────────────────────────────────

    private fun processFft(fft: ByteArray, samplingRateMilliHz: Int) {
        val n = fft.size                       // = capture size; bin k lives at fft[2k] (re) / fft[2k+1] (im)
        val bins = n / 2 - 1
        if (bins < 2 || target.size != barCount) return
        val sr = samplingRateMilliHz / 1000f
        val binHz = sr / n
        val fMin = 40f
        val fMax = min(16000f, sr / 2f - 1f)
        if (fMax <= fMin) return

        val out = FloatArray(barCount)
        val raw = FloatArray(barCount)
        var frameMax = 0f
        for (i in 0 until barCount) {
            val lo = fMin * (fMax / fMin).pow(i / barCount.toFloat())
            val hi = fMin * (fMax / fMin).pow((i + 1) / barCount.toFloat())
            val kLo = (lo / binHz).toInt().coerceIn(1, bins)
            val kHi = (hi / binHz).toInt().coerceIn(kLo, bins)

            var peak = 0f
            for (k in kLo..kHi) {
                val re = fft[2 * k].toFloat()
                val im = fft[2 * k + 1].toFloat()
                peak = max(peak, sqrt(re * re + im * im))
            }
            // FFT bytes are signed 8-bit pairs → real dynamic range ≈ 45 dB (1..181).
            val db = 20f * log10(max(peak, 1f) / 181f) + 6f * (i / barCount.toFloat())
            raw[i] = ((db + 40f) / 40f).coerceIn(0f, 1f)
            frameMax = max(frameMax, raw[i])
        }

        // PER-BAND adaptive range. Every band tracks its own recent floor and ceiling, so each bar
        // swings between ITS quietest and loudest moment of the last few seconds. This is what makes
        // the bars follow the beat/rhythm instead of sitting at one constant height (a single global
        // gain can't do that because bass is always far louder than treble).
        if (bandMax.size != barCount) { bandMax = FloatArray(barCount) { 0.3f }; bandMin = FloatArray(barCount) }
        val gate = (frameMax / 0.12f).coerceIn(0f, 1f)          // silence → everything falls to rest
        for (i in 0 until barCount) {
            bandMax[i] = max(raw[i], bandMax[i] * BAND_MAX_DECAY)
            bandMin[i] = min(raw[i], bandMin[i] + BAND_MIN_RISE)
            val range = max(bandMax[i] - bandMin[i], MIN_RANGE)
            val norm = ((raw[i] - bandMin[i]) / range).coerceIn(0f, 1f)
            val shaped = norm.pow(1.35f) * gate                   // >1 exponent = more contrast
            out[i] = (shaped * sensitivity).coerceIn(0f, 1f)
        }
        target = softenNeighbours(out)
    }

    /** A light 3-point blend across neighbouring bands, so one band never spikes alone. */
    private fun softenNeighbours(a: FloatArray): FloatArray {
        if (a.size < 3) return a
        return FloatArray(a.size) { i ->
            val l = a[maxOf(i - 1, 0)]; val r = a[minOf(i + 1, a.size - 1)]
            0.2f * l + 0.6f * a[i] + 0.2f * r
        }
    }

    // ── Easing: the bars glide up and down at the screen's pace ──────────────────────
    private fun startTicker() {
        if (ticking) return
        ticking = true
        lastTickNanos = System.nanoTime()
        mainHandler.post(object : Runnable {
            override fun run() {
                if (!ticking) return
                tick()
                mainHandler.postDelayed(this, TICK_MS)
            }
        })
    }

    private fun tick() {
        val now = System.nanoTime()
        val dt = ((now - lastTickNanos) / 1e9f).coerceIn(0.001f, 0.1f)
        lastTickNanos = now
        val t = target
        if (shown.size != t.size) shown = FloatArray(t.size)
        // time constants (seconds): rising is quick, falling is slower; the smoothing setting stretches both
        val rise = 1f - kotlin.math.exp(-dt / (0.03f + 0.07f * smoothing))
        val fall = 1f - kotlin.math.exp(-dt / (0.10f + 0.35f * smoothing))
        val out = FloatArray(t.size)
        for (i in t.indices) {
            val cur = shown[i]
            val next = cur + (t[i] - cur) * (if (t[i] > cur) rise else fall)
            shown[i] = next
            out[i] = next
        }
        levels = out
        onLevels?.invoke()
    }

    // ── Demo (editor preview) ─────────────────────────────────────────────────────

    private fun startDemo() {
        if (demoRunning) return
        demoRunning = true
        startTicker()
        val tick = object : Runnable {
            override fun run() {
                if (!demoRunning) return
                demoPhase += 0.09f
                val n = barCount
                val out = FloatArray(n)
                for (i in 0 until n) {
                    val v = 0.38f + 0.34f * sin(demoPhase + i * 0.45f) + 0.16f * sin(demoPhase * 1.7f + i * 0.21f)
                    out[i] = v.coerceIn(0f, 1f)
                }
                target = out
                mainHandler.postDelayed(this, 33L)
            }
        }
        mainHandler.post(tick)
    }
}
