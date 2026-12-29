package com.youki.engine.livewallpaper.gl

import android.app.Presentation
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min

/**
 * Real Android home-screen widgets (clock, weather, music …) placed on the wallpaper.
 *
 * All widgets of one wallpaper live in ONE window on a private virtual display, stacked in a column. The window is
 * attached, so a widget behaves exactly like on a launcher (TextClock ticks, lists scroll, buttons work). The
 * display's surface is a SurfaceTexture of the GL context; each widget is a sub-rectangle of it. Taps on the
 * wallpaper are turned into touches on the widget view. One instance per process.
 */
object WidgetStage {
    const val HOST_ID = 0x59554B49
    private const val MAX_W = 720
    private const val MAX_STAGE_H = 4096

    private class Slot(val id: Int, val w: Int, val h: Int, val y: Int)

    /** What the wallpaper wants for one widget: layout size in px. [exact] = the person set width AND height by hand. */
    class Want(val id: Int, val w: Int, val h: Int, val exact: Boolean)

    /** True while a new layout is waiting for the size to settle (the host should keep rendering). */
    @Volatile var pending = false; private set
    private var desiredSig = ""
    private var desiredSince = 0L

    private val main = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var host: AppWidgetHost? = null
    private var listening = false

    // layout (written on the GL thread, read by both)
    @Volatile private var slots: List<Slot> = emptyList()
    @Volatile private var stageW = 0
    @Volatile private var stageH = 0

    // GL side
    private var st: SurfaceTexture? = null
    private var oes = 0
    @Volatile private var newFrame = false
    private var haveFrame = false
    private val stMatrix = FloatArray(16)

    // main-thread side
    private var vd: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private val views = HashMap<Int, AppWidgetHostView>()
    @Volatile private var buildToken = 0

    fun init(context: Context) { if (appCtx == null) appCtx = context.applicationContext }

    /** The widget host (also used by the editor to allocate / delete widget ids). */
    fun host(context: Context): AppWidgetHost {
        host?.let { return it }
        val h = AppWidgetHost(context.applicationContext, HOST_ID)
        host = h
        return h
    }

    /** The widget's own minimum size in px (width, height) — used for its first size and its shape. */
    fun naturalSize(id: Int): IntArray? {
        val ctx = appCtx ?: return null
        val info = try { AppWidgetManager.getInstance(ctx).getAppWidgetInfo(id) } catch (_: Throwable) { null } ?: return null
        return intArrayOf(max(info.minWidth, 120), max(info.minHeight, 60))
    }

    /** Legacy sizing (widgets saved before width/height could be set): own aspect, grown to the on-screen width. */
    fun wantedSize(id: Int, displayWidthPx: Float): Want? {
        val ctx = appCtx ?: return null
        val info = try { AppWidgetManager.getInstance(ctx).getAppWidgetInfo(id) } catch (_: Throwable) { null } ?: return null
        val minW = max(info.minWidth, 120); val minH = max(info.minHeight, 60)
        var w = min(MAX_W, max(minW, displayWidthPx.toInt()))
        var h = (w.toFloat() * minH / minW).toInt()
        if (h > MAX_W) { h = MAX_W; w = (h.toFloat() * minW / minH).toInt() }
        return Want(id, w, h, false)
    }

    /** Exact sizing: laid out at the on-screen width × height (both capped to the stage, same ratio). */
    fun wantedExact(id: Int, wPx: Float, hPx: Float): Want {
        var w = max(48f, wPx); var h = max(32f, hPx)
        val k = min(1f, min(MAX_W / w, MAX_W / h))
        w *= k; h *= k
        return Want(id, w.toInt(), h.toInt(), true)
    }

    /** Height / width of a widget as laid out (for hit-testing and drawing), or null. */
    fun aspect(id: Int): Float? = slots.firstOrNull { it.id == id }?.let { it.h.toFloat() / it.w }

    // ── GL thread ───────────────────────────────────────────────────────────────
    /**
     * Declares which widgets are on the wallpaper now and how big they are drawn. Cheap when nothing changed.
     * A widget is only re-laid out when its wanted size left the 0.75…1.33× range of what it has.
     */
    fun prepare(wanted: List<Want>) {
        if (wanted.isEmpty()) { pending = false; if (slots.isNotEmpty()) release(); return }
        val old = slots.associateBy { it.id }
        val sizes = ArrayList<Pair<Int, IntArray>>()
        for (w in wanted) {
            val o = old[w.id]
            val keep = o != null && (if (w.exact)
                kotlin.math.abs(w.w.toFloat() / o.w - 1f) < 0.04f && kotlin.math.abs(w.h.toFloat() / o.h - 1f) < 0.04f
            else w.w.toFloat() / o.w in 0.75f..1.33f)
            sizes.add(w.id to (if (keep) intArrayOf(o!!.w, o.h) else intArrayOf(w.w, w.h)))
        }
        // Dragging an edge changes the wanted size many times a second: only re-lay out once it settled (250 ms).
        val sig = sizes.joinToString("|") { "${it.first}:${it.second[0]}x${it.second[1]}" }
        val now = SystemClock.uptimeMillis()
        if (sig != desiredSig) { desiredSig = sig; desiredSince = now }
        val changedSet = slots.map { it.id } != sizes.map { it.first }
        if (slots.isNotEmpty() && st != null && !changedSet && now - desiredSince < 250L) { pending = true; return }
        pending = false
        var y = 0
        val next = ArrayList<Slot>()
        for ((id, sz) in sizes) {
            if (y + sz[1] > MAX_STAGE_H) break
            next.add(Slot(id, sz[0], sz[1], y)); y += sz[1]
        }
        val same = next.size == slots.size && next.indices.all { next[it].id == slots[it].id && next[it].w == slots[it].w && next[it].h == slots[it].h }
        if (same && st != null) return
        slots = next
        stageW = next.maxOf { it.w }; stageH = max(1, y)

        // a fresh SurfaceTexture of the new size, and a new window around it
        if (oes == 0) {
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); oes = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        try { st?.setOnFrameAvailableListener(null); st?.release() } catch (_: Throwable) { }
        val s = SurfaceTexture(oes)
        s.setDefaultBufferSize(stageW, stageH)
        s.setOnFrameAvailableListener { newFrame = true }
        st = s; haveFrame = false; newFrame = false
        val surface = Surface(s)
        val token = ++buildToken
        val layout = next.toList()
        main.post { if (token == buildToken) build(surface, layout) }
    }

    /** GL thread, once per frame: take the newest picture. @return true when there is a picture to draw. */
    fun updateFrame(): Boolean {
        val s = st ?: return false
        if (newFrame) {
            newFrame = false
            try { s.updateTexImage(); s.getTransformMatrix(stMatrix); haveFrame = true } catch (_: Throwable) { }
        }
        return haveFrame
    }

    fun texture(): Int = oes
    fun matrix(): FloatArray = stMatrix

    /** Where widget [id] sits in the texture: u0, vTop, u1, vBottom (texture space, v up). */
    fun rect(id: Int): FloatArray? {
        val s = slots.firstOrNull { it.id == id } ?: return null
        val w = stageW.toFloat(); val h = stageH.toFloat()
        if (w <= 0f || h <= 0f) return null
        return floatArrayOf(0f, 1f - s.y / h, s.w / w, 1f - (s.y + s.h) / h)
    }

    fun onGlContextLost() { st = null; oes = 0; haveFrame = false; newFrame = false; slots = emptyList() }

    /** Frees the window, the display and the GL objects (GL thread). */
    fun release() {
        slots = emptyList(); stageW = 0; stageH = 0
        try { st?.setOnFrameAvailableListener(null); st?.release() } catch (_: Throwable) { }
        st = null; haveFrame = false
        if (oes != 0) { GLES20.glDeleteTextures(1, intArrayOf(oes), 0); oes = 0 }
        val token = ++buildToken
        main.post { if (token == buildToken) teardown() }
    }

    // ── main thread ─────────────────────────────────────────────────────────────
    private fun teardown() {
        try { presentation?.dismiss() } catch (_: Throwable) { }
        try { vd?.release() } catch (_: Throwable) { }
        presentation = null; vd = null; views.clear()
        if (listening) { try { host?.stopListening() } catch (_: Throwable) { }; listening = false }
    }

    private fun build(surface: Surface, layout: List<Slot>) {
        val ctx = appCtx ?: return
        teardown()
        try {
            val h = host(ctx)
            h.startListening(); listening = true
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val dpi = ctx.resources.displayMetrics.densityDpi
            val w = stageW; val hh = stageH
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            val display = (if (Build.VERSION.SDK_INT >= 34) {
                val cfg = android.hardware.display.VirtualDisplayConfig.Builder("youki-widgets", w, hh, dpi)
                    .setSurface(surface).setFlags(flags).setRequestedRefreshRate(30f).build()
                dm.createVirtualDisplay(cfg)
            } else dm.createVirtualDisplay("youki-widgets", w, hh, dpi, surface, flags)) ?: return
            vd = display
            val p = object : Presentation(ctx, display.display) {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    val frame = FrameLayout(context)
                    val mgr = AppWidgetManager.getInstance(context)
                    for (s in layout) {
                        val info = try { mgr.getAppWidgetInfo(s.id) } catch (_: Throwable) { null } ?: continue
                        val v = h.createView(context, s.id, info)
                        val d = context.resources.displayMetrics.density
                        val wd = (s.w / d).toInt(); val hd = (s.h / d).toInt()
                        try { v.updateAppWidgetSize(Bundle(), wd, hd, wd, hd) } catch (_: Throwable) { }
                        frame.addView(v, FrameLayout.LayoutParams(s.w, s.h, Gravity.TOP or Gravity.START).apply { topMargin = s.y })
                        views[s.id] = v
                    }
                    frame.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    setContentView(frame)
                    // no white window behind the widgets: the stage must be fully transparent
                    window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                    window?.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
                }
            }
            presentation = p
            p.show()
        } catch (_: Throwable) { teardown() }
    }

    /**
     * A tap on the wallpaper landed on widget [id] at ([nx], [ny]) of its width / height (0..1): press and release
     * on the widget view, like a finger on a launcher. Main thread.
     */
    fun tap(id: Int, nx: Float, ny: Float) {
        val v = views[id] ?: return
        val s = slots.firstOrNull { it.id == id } ?: return
        val x = nx.coerceIn(0f, 1f) * s.w; val y = ny.coerceIn(0f, 1f) * s.h
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        try { v.dispatchTouchEvent(down) } finally { down.recycle() }
        main.postDelayed({
            val t2 = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(t, t2, MotionEvent.ACTION_UP, x, y, 0)
            try { v.dispatchTouchEvent(up) } finally { up.recycle() }
        }, 70)
    }
}
