package com.youki.engine.livewallpaper.we

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.youki.engine.livewallpaper.gl.GLProgram
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * A Wallpaper Engine WEB wallpaper (an HTML page: three.js scenes, canvas animations …).
 *
 * The page lives in a real WebView shown on a private VIRTUAL DISPLAY whose surface is a SurfaceTexture of our GL
 * context. Because the WebView sits in a real window it is GPU-composited like in a browser, so WebGL canvases show
 * up (a plain `webView.draw(canvas)` of an unattached view renders them black). If the device refuses the virtual
 * display, the old software capture is used instead (everything but WebGL).
 *
 * Also provided to the page: the Wallpaper Engine JavaScript API (property listener, audio listener, pause state)
 * and the touches the launcher forwards to the wallpaper (tap / drag → mouse + touch events).
 */
class WebContent(private val project: WeProject) : WeContent {
    override val animated = true

    private val main = Handler(Looper.getMainLooper())
    private var context: Context? = null
    private var web: WebView? = null
    private var current: WeProject = project
    private var visible = true

    // size of the page in pixels (the screen, capped)
    private var bw = 0
    private var bh = 0

    // ── virtual display path ────────────────────────────────────────────────────
    private var presentation: Presentation? = null
    private var vd: VirtualDisplay? = null
    @Volatile private var fallback = false
    private var st: SurfaceTexture? = null
    private var oes = 0
    @Volatile private var haveFrame = false
    @Volatile private var newFrame = false
    private val stMatrix = FloatArray(16)
    private var program = 0
    private var aPos = 0; private var aUv = 0; private var uSt = 0; private var uTex = 0
    private val verts = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().also {
        it.put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); it.position(0)
    }
    @Volatile private var wantSurface: Surface? = null
    @Volatile private var hasAudioListener = false

    /** Lets the page tell us it listens to audio, so we only run JS for audio when someone is listening. */
    private inner class Bridge {
        @android.webkit.JavascriptInterface fun audio() { hasAudioListener = true }
    }

    // ── software path (fallback) ────────────────────────────────────────────────
    private var bmp: Bitmap? = null
    private val lock = Any()
    @Volatile private var version = 0
    private var uploadedVersion = -1
    private var tex = 0
    private var texW = 0
    private var texH = 0
    private val quad = WeQuad()
    private val xy = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private var frame = 0

    // ── main thread: views ──────────────────────────────────────────────────────
    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun createWebView(ctx: Context): WebView {
        val w = WebView(ctx)
        w.setBackgroundColor(Color.BLACK)
        w.addJavascriptInterface(Bridge(), "__youki")
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowFileAccessFromFileURLs = true
            allowUniversalAccessFromFileURLs = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = false
            loadWithOverviewMode = false
        }
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) { applyProperties(view) }
        }
        val index = File(project.dir, project.file.ifBlank { "index.html" })
        val html = try { index.readText() } catch (_: Throwable) { "<html><body style='background:#000'></body></html>" }
        val tag = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
        val patched = if (tag != null)
            html.substring(0, tag.range.last + 1) + "<script>$SHIM</script>" + html.substring(tag.range.last + 1)
        else "<script>$SHIM</script>$html"
        w.loadDataWithBaseURL("file://" + project.dir.absolutePath.trimEnd('/') + "/", patched, "text/html", "utf-8", null)
        return w
    }

    override fun attachMain(context: Context) {
        this.context = context.applicationContext
        val dm = context.resources.displayMetrics
        resize(dm.widthPixels, dm.heightPixels)
        // The WebView is created when the GL side has a surface for it (see startVirtual); until then nothing to do.
    }

    private fun resize(screenW: Int, screenH: Int) {
        if (screenW <= 0 || screenH <= 0) return
        val f = min(1f, MAX_SIDE.toFloat() / max(screenW, screenH))
        val nw = (screenW * f).toInt().coerceAtLeast(64)
        val nh = (screenH * f).toInt().coerceAtLeast(64)
        if (nw == bw && nh == bh) return
        bw = nw; bh = nh
        synchronized(lock) { bmp?.recycle(); bmp = null }
    }

    /** Main thread. Builds the virtual display + presentation + WebView around [surface]. */
    private fun startVirtual(surface: Surface) {
        val ctx = context ?: return
        if (web != null) { vd?.surface = surface; return }                        // GL context was recreated: only re-point the surface
        try {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val dpi = max(120, (ctx.resources.displayMetrics.densityDpi * bw.toFloat() / ctx.resources.displayMetrics.widthPixels).toInt())
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            val display = (if (android.os.Build.VERSION.SDK_INT >= 34) {
                // 30 Hz instead of 60 Hz: the page (three.js …) renders half as often
                val cfg = android.hardware.display.VirtualDisplayConfig.Builder("youki-web", bw, bh, dpi)
                    .setSurface(surface).setFlags(flags).setRequestedRefreshRate(30f).build()
                dm.createVirtualDisplay(cfg)
            } else dm.createVirtualDisplay("youki-web", bw, bh, dpi, surface, flags)) ?: throw IllegalStateException("no display")
            vd = display
            val w = createWebView(ctx)
            web = w
            val p = object : Presentation(ctx, display.display) {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    setContentView(FrameLayout(context).also {
                        it.addView(w, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    })
                }
            }
            presentation = p
            p.show()
        } catch (t: Throwable) {
            enterFallback()
        }
    }

    /** The device would not give us a virtual display: use the software capture instead. */
    private fun enterFallback() {
        fallback = true
        try { presentation?.dismiss() } catch (_: Throwable) { }
        presentation = null
        try { vd?.release() } catch (_: Throwable) { }
        vd = null
        val ctx = context ?: return
        val w = web ?: createWebView(ctx).also { web = it }
        (w.parent as? android.view.ViewGroup)?.removeView(w)
        synchronized(lock) { bmp = Bitmap.createBitmap(bw.coerceAtLeast(64), bh.coerceAtLeast(64), Bitmap.Config.ARGB_8888) }
        w.measure(View.MeasureSpec.makeMeasureSpec(bw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(bh, View.MeasureSpec.EXACTLY))
        w.layout(0, 0, bw, bh)
    }

    private fun applyProperties(view: WebView) {
        val js = "window.__weApplyProps && window.__weApplyProps(${current.userProperties});"
        view.evaluateJavascript(js, null)
        view.postDelayed({ view.evaluateJavascript(js, null) }, 600)   // pages register their listener late
    }

    override fun tick(screenW: Int, screenH: Int, audio: FloatArray) {
        val w = web ?: return
        frame++
        if (hasAudioListener && frame % 3 == 0) {
            val sb = StringBuilder("window.__weAudio&&window.__weAudio([")
            for (i in 0 until 128) {
                val v = if (audio.isEmpty()) 0f else audio[(i % 64) * audio.size / 64].coerceIn(0f, 1f)
                if (i > 0) sb.append(',')
                sb.append((v * 100f).toInt() / 100f)
            }
            w.evaluateJavascript(sb.append("]);").toString(), null)
        }
        if (fallback) synchronized(lock) {
            val b = bmp ?: return
            val c = Canvas(b)
            c.drawColor(Color.BLACK)
            try { w.draw(c) } catch (_: Throwable) { return }
            version++
        }
    }

    override fun updateProperties(project: WeProject) {
        current = project
        web?.post { web?.let { applyProperties(it) } }
    }

    override fun setVisible(visible: Boolean) {
        this.visible = visible
        val w = web ?: return
        w.evaluateJavascript("window.__wePaused&&window.__wePaused(${!visible});", null)
        if (visible) {
            w.onResume(); w.resumeTimers()
            wantSurface?.let { s -> if (s.isValid) vd?.surface = s }
        } else {
            w.onPause(); w.pauseTimers()
            vd?.surface = null                      // nothing is composited into the wallpaper while it is hidden
        }
    }

    /** Touches the launcher gives the wallpaper, converted to the page's coordinates. Main thread. */
    fun handleTouch(e: MotionEvent, screenW: Int, screenH: Int): Boolean {
        val w = web ?: return false
        if (screenW <= 0 || screenH <= 0 || bw <= 0) return false
        val sx = bw.toFloat() / screenW; val sy = bh.toFloat() / screenH
        val copy = MotionEvent.obtain(e)
        copy.setLocation(e.x * sx, e.y * sy)
        // multi-touch: obtain() keeps per-pointer coordinates, so scale them through a transform
        val m = android.graphics.Matrix().apply { setScale(sx, sy) }
        copy.transform(m)
        val handled = try { w.dispatchTouchEvent(copy) } catch (_: Throwable) { false }
        copy.recycle()
        return handled
    }

    override fun release() {
        main.post {
            try { presentation?.dismiss() } catch (_: Throwable) { }
            try { vd?.release() } catch (_: Throwable) { }
            web?.let {
                try { it.stopLoading(); it.loadUrl("about:blank"); it.onPause(); it.destroy() } catch (_: Throwable) { }
            }
            presentation = null; vd = null; web = null
        }
    }

    // ── GL thread ───────────────────────────────────────────────────────────────
    private fun ensureGl(): Boolean {
        if (fallback) return false
        if (program == 0) {
            try {
                program = GLProgram.build(VS, FS)
                aPos = GLES20.glGetAttribLocation(program, "aPos"); aUv = GLES20.glGetAttribLocation(program, "aUV")
                uSt = GLES20.glGetUniformLocation(program, "uST"); uTex = GLES20.glGetUniformLocation(program, "uTex")
            } catch (_: Throwable) { program = 0; fallback = true; main.post { enterFallback() }; return false }
        }
        if (st == null && bw > 0) {
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            oes = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val s = SurfaceTexture(oes)
            s.setDefaultBufferSize(bw, bh)
            s.setOnFrameAvailableListener { newFrame = true }
            st = s
            val surface = Surface(s)
            wantSurface = surface
            main.post { startVirtual(surface) }
        }
        return st != null
    }

    override fun draw(screenW: Int, screenH: Int) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (!fallback && ensureGl()) { drawVirtual(); return }
        if (fallback) drawSoftware()
    }

    private fun drawVirtual() {
        val s = st ?: return
        if (newFrame) {
            newFrame = false
            try { s.updateTexImage(); s.getTransformMatrix(stMatrix); haveFrame = true } catch (_: Throwable) { }
        }
        if (!haveFrame) return
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(program)
        verts.position(0); GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, verts)
        verts.position(2); GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, verts)
        GLES20.glUniformMatrix4fv(uSt, 1, false, stMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aUv)
    }

    private fun drawSoftware() {
        synchronized(lock) {
            val b = bmp ?: return
            if (version == 0) return
            if (tex == 0) tex = WeQuad.upload(b).also { texW = b.width; texH = b.height; uploadedVersion = version }
            else if (version != uploadedVersion) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                if (b.width == texW && b.height == texH) GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, b)
                else { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); texW = b.width; texH = b.height }
                uploadedVersion = version
            }
        }
        quad.draw(tex, xy, 1f, 1f, 1f, 1f, false)
    }

    override fun onGlContextLost() {
        // the old SurfaceTexture belonged to the dead context: make a new one and point the virtual display at it
        try { st?.setOnFrameAvailableListener(null); st?.release() } catch (_: Throwable) { }
        st = null; oes = 0; haveFrame = false; newFrame = false; program = 0
        tex = 0; uploadedVersion = -1; quad.reset()
    }

    override fun glRelease() {
        try { st?.setOnFrameAvailableListener(null); st?.release() } catch (_: Throwable) { }
        st = null
        if (program != 0) GLES20.glDeleteProgram(program)
        program = 0
        WeQuad.delete(tex); tex = 0; quad.release()
    }

    private companion object {
        const val MAX_SIDE = 960                       // the page renders at ~1× pixel ratio: WebGL fill-rate is what heats the phone
        const val VS = "uniform mat4 uST; attribute vec4 aPos; attribute vec2 aUV; varying vec2 vUV;" +
            "void main(){ gl_Position = aPos; vUV = (uST * vec4(aUV, 0.0, 1.0)).xy; }"
        const val FS = "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 vUV; uniform samplerExternalOES uTex;" +
            "void main(){ gl_FragColor = texture2D(uTex, vUV); }"
        const val SHIM = "(function(){" +
            "window.wallpaperRegisterAudioListener=function(cb){window.__weAudioCb=cb;try{__youki.audio();}catch(e){}};" +
            "window.wallpaperRegisterMediaStatusListener=function(){};" +
            "window.wallpaperRegisterMediaPropertiesListener=function(){};" +
            "window.wallpaperRegisterMediaThumbnailListener=function(){};" +
            "window.wallpaperRegisterMediaPlaybackListener=function(){};" +
            "window.wallpaperRegisterMediaTimelineListener=function(){};" +
            "window.wallpaperRequestRandomFileForProperty=function(){};" +
            "window.__weAudio=function(a){if(window.__weAudioCb){try{window.__weAudioCb(a);}catch(e){}}};" +
            "window.__wePaused=function(p){var l=window.wallpaperPropertyListener;" +
            "if(l&&l.setPaused){try{l.setPaused(p);}catch(e){}}};" +
            "window.__weApplyProps=function(p){var l=window.wallpaperPropertyListener;" +
            "if(l&&l.applyGeneralProperties){try{l.applyGeneralProperties({fps:30});}catch(e){}}" +
            "if(l&&l.applyUserProperties){try{l.applyUserProperties(p);}catch(e){}}};" +
            "})();"
    }
}
