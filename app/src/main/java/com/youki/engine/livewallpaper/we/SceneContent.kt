package com.youki.engine.livewallpaper.we

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLUtils
import com.youki.engine.livewallpaper.gl.GLProgram
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Calendar
import java.util.Random
import android.graphics.Typeface
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A Wallpaper Engine SCENE: a stack of picture layers, each optionally run through the project's own
 * effect shaders (waves, foliage sway, iris movement, opacity masks…).
 *
 * Effects use the shaders from the project itself ([WeShaderLib] converts them to GLSL ES) and are
 * rendered into off-screen textures (ping-pong), then the finished picture is composed on screen.
 * Supported: layer transform / tint / opacity / additive blend, effect chains with masks, user-property
 * bindings (visibility, alpha, colour, effect values), puppet animation, text layers (clock/date scripts),
 * particles, ambient sound, audio-reactive effects. What a scene uses that we cannot do is listed in compat_report.txt.
 */
class SceneContent(private var project: WeProject) : WeContent {

    @Volatile override var animated = false

    // ── model ───────────────────────────────────────────────────────────────────

    private class Fx(
        val vertSrc: String, val fragSrc: String,
        val combos: Map<String, Int>,
        val constants: JSONObject,
        val textures: List<String?>,
        val bind: List<Pair<Int, String>>,
        val target: String?,
        val uniforms: List<WeShaderLib.Uniform>,
        val name: String,
        val scales: Map<String, Float>
    ) {
        val usesAudio = fragSrc.contains("g_AudioSpectrum") || vertSrc.contains("g_AudioSpectrum")
        val usesTime = usesAudio || fragSrc.contains("g_Time") || vertSrc.contains("g_Time")
        var program = 0
        var failed = false
        val locs = HashMap<String, Int>()
        var aPos = -1
        var aUV = -1
        @Volatile var values: Map<String, FloatArray> = emptyMap()
    }

    private class Effect(val node: JSONObject, val passes: List<Fx>) { @Volatile var enabled = true }

    /** A text layer: what to show, and how to paint it. */
    private class TextState(
        val source: TextSource?, val staticText: String, val face: Typeface?, val point: Float, val pad: Float,
        val align: String, val boxW: Float, val boxH: Float, val ps: Float
    ) {
        var last: String? = null
        fun current(now: Calendar) = source?.text(now) ?: staticText
        fun render(text: String): Bitmap { last = text; return WeTextRender.render(text, face, point, align, boxW, boxH, pad, ps) }
    }

    private class SoundSpec(val obj: JSONObject, val file: File)

    private class Fbo(val tex: Int, val fb: Int, val w: Int = 0, val h: Int = 0)

    private class Layer(
        val obj: JSONObject, var bmp: Bitmap, val effects: List<Effect>,
        val puppet: Puppet?, val animId: Int, val animRate: Float
    ) {
        @Volatile var sx = 1f; @Volatile var sy = 1f
        val moves get() = puppet != null && animId >= 0
        var meshOut = FloatArray(0)
        var meshBuf: FloatBuffer? = null
        var idxBuf: java.nio.ShortBuffer? = null
        @Volatile var visible = true
        @Volatile var x = 0f; @Volatile var y = 0f; @Volatile var w = 0f; @Volatile var h = 0f; @Volatile var rot = 0f
        @Volatile var r = 1f; @Volatile var g = 1f; @Volatile var b = 1f; @Volatile var alpha = 1f
        @Volatile var additive = false
        @Volatile var needsFx = true
        var particles: WeParticles? = null
        var scripted = false
        val overrides = HashMap<String, Any?>()          // values a script wrote into thisLayer.*
        var depthX = 1f; var depthY = 1f                  // parallaxDepth
        var text: TextState? = null
        var texScale = 1f
        var compose = false
        var tex = 0
        var outTex = 0
        var ping: Array<Fbo?> = arrayOfNulls(3)
        val named = HashMap<String, Fbo>()
        val activeEffects get() = effects.filter { it.enabled }
    }

    @Volatile private var layers: List<Layer> = emptyList()
    private var pw = 1920f
    private var ph = 1080f
    private var clear = floatArrayOf(0f, 0f, 0f)
    private var files: WeFiles? = null
    private val compat = WeCompat(project.dir)
    @Volatile private var audio = FloatArray(0)
    @Volatile private var frame = 33L
    override val frameMs: Long get() = frame
    private val soundSpecs = ArrayList<SoundSpec>()
    private val sounds = ArrayList<WeSound>()
    private var soundsVisible = true
    private val batch = ParticleBatch()

    // camera parallax (phone tilt)
    private var parOn = false
    private var parAmount = 0.5f
    private var parDelay = 0.1f
    @Volatile private var tiltX = 0f
    @Volatile private var tiltY = 0f
    private var parX = 0f
    private var parY = 0f
    override val wantsTilt: Boolean get() = parOn
    override fun setTilt(x: Float, y: Float) { tiltX = x; tiltY = y }

    // property scripts (SceneScript on origin / alpha / visible …)
    private class ScriptInst(val js: WeJs.Script, val owner: Layer?) { var inited = false }
    private val scripts = java.util.IdentityHashMap<JSONObject, ScriptInst>()
    private val failedScripts = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<JSONObject, Boolean>())
    private val sharedObj = WeJs.JsObj()
    private var curLayer: Layer? = null
    private var curDt = 0f

    // GL-thread state
    private val quad = WeQuad()
    private val xy = FloatArray(8)
    private val fxBuf: FloatBuffer = ByteBuffer.allocateDirect(20 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val texCache = HashMap<String, Pair<Int, IntArray>>()          // name → (gl id, [w, h])
    private var lastNanos = 0L

    // Adaptive quality: effect pictures start at a size matched to the screen and shrink when frames come late.
    private var maxFbo = 1024
    private var sizedForScreen = false
    private var slowFrames = 0
    private var simTime = 0f
    @Volatile private var speed = 1f

    // ── worker thread: load ───────────────────────────────────────────────────

    /** Some script reads the cursor: the launcher's touches then move it (finger = cursor). */
    @Volatile var usesCursor = false
    @Volatile private var cursorX = Float.NaN   // scene units, y up; NaN = no touch yet → centre
    @Volatile private var cursorY = Float.NaN

    // ── touch → SceneScript cursor events (same order and rules as the desktop engine) ──────────
    private val pressedLayers = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Layer, Boolean>())
    private val insideLayers = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Layer, Boolean>())
    @Volatile private var fingerDown = false

    /** Cursor position in the layer's own space; y down from its top-left corner, in picture pixels. */
    private fun hitTest(l: Layer, cx: Float, cy: Float): FloatArray? {
        if (l.w <= 0f || l.h <= 0f) return null
        val r = Math.toRadians(l.rot.toDouble())
        val dx = cx - l.x; val dy = cy - l.y
        val lx = (dx * kotlin.math.cos(r) + dy * kotlin.math.sin(r)).toFloat()
        val ly = (-dx * kotlin.math.sin(r) + dy * kotlin.math.cos(r)).toFloat()
        val hw = l.w * kotlin.math.abs(l.sx) / 2f; val hh = l.h * kotlin.math.abs(l.sy) / 2f
        if (hw <= 0f || hh <= 0f || kotlin.math.abs(lx) > hw || kotlin.math.abs(ly) > hh) return null
        return floatArrayOf((lx / hw / 2f + 0.5f) * l.w, (0.5f - ly / hh / 2f) * l.h)
    }

    private fun fire(l: Layer, name: String, local: FloatArray?) {
        synchronized(scripts) {
            val saved = curLayer
            curLayer = l
            try {
                for (inst in scripts.values) {
                    if (inst.owner !== l || !inst.inited || !inst.js.hasFunction(name)) continue
                    val ev = WeJs.JsObj()
                    ev.map["button"] = 0.0
                    ev.map["worldPosition"] = WeJs.JsVec(doubleArrayOf(cursorX.toDouble(), cursorY.toDouble(), 0.0))
                    ev.map["localPosition"] = WeJs.JsVec(doubleArrayOf((local?.get(0) ?: 0f).toDouble(), (local?.get(1) ?: 0f).toDouble(), 0.0))
                    try { inst.js.call(name, ev) } catch (t: Throwable) {
                        compat.note("a cursor script stopped (" + (t.message ?: t.javaClass.simpleName).take(80) + ")")
                        compat.flush()
                    }
                }
            } finally { curLayer = saved }
        }
    }

    /**
     * Main thread. A finger is a cursor that only exists while it touches: down = enter + down, move = move
     * (only on layers that were pressed), up = up + click on the pressed layers, then leave.
     */
    fun handleTouch(e: android.view.MotionEvent, screenW: Int, screenH: Int): Boolean {
        if (!usesCursor || screenW <= 0 || screenH <= 0) return false
        val action = e.actionMasked
        if (action != android.view.MotionEvent.ACTION_DOWN && action != android.view.MotionEvent.ACTION_MOVE &&
            action != android.view.MotionEvent.ACTION_UP && action != android.view.MotionEvent.ACTION_CANCEL) return true
        val k = max(screenW / pw, screenH / ph)               // the same "cover" fit the scene is drawn with
        cursorX = pw / 2f + (e.x - screenW / 2f) / k
        cursorY = ph / 2f + ((screenH - e.y) - screenH / 2f) / k
        val top = layers.asReversed().filter { truthy(rv(it, "solid"), false) }   // only "solid" layers hear the cursor

        when (action) {
            android.view.MotionEvent.ACTION_DOWN -> {
                fingerDown = true
                for (l in top) {
                    val local = hitTest(l, cursorX, cursorY) ?: continue
                    if (insideLayers.add(l)) fire(l, "cursorEnter", local)
                    fire(l, "cursorDown", local)
                    pressedLayers.add(l)
                    if (truthy(rv(l, "disablePropagation"), false)) break   // a layer that swallows the touch
                }
            }
            android.view.MotionEvent.ACTION_MOVE ->
                for (l in top) if (l in pressedLayers) fire(l, "cursorMove", hitTest(l, cursorX, cursorY))
            else -> {
                fingerDown = false
                for (l in top) {
                    val local = hitTest(l, cursorX, cursorY)
                    val wasPressed = l in pressedLayers
                    if (local != null || wasPressed) fire(l, "cursorUp", local)
                    if (local != null && wasPressed && action == android.view.MotionEvent.ACTION_UP) fire(l, "cursorClick", local)
                }
                for (l in insideLayers.toList()) fire(l, "cursorLeave", null)   // no hover without a finger
                insideLayers.clear(); pressedLayers.clear()
            }
        }
        return true
    }

    override fun prepareBackground() {
        val f = WeFiles(project.dir)
        files = f
        val text = f.readText(project.file.ifBlank { "scene.json" }) ?: f.readText("scene.json") ?: return
        val root = JSONObject(text)
        usesCursor = listOf("cursorWorldPosition", "cursorScreenPosition", "cursorClick", "cursorDown", "cursorUp", "cursorEnter", "cursorLeave", "cursorMove")
            .any { text.contains(it) }
        val gen = root.optJSONObject("general")
        gen?.optJSONObject("orthogonalprojection")?.let {
            pw = it.optDouble("width", 1920.0).toFloat().coerceAtLeast(1f)
            ph = it.optDouble("height", 1080.0).toFloat().coerceAtLeast(1f)
        }
        vec(resolve(gen?.opt("clearcolor")), 3)?.let { clear = it }
        if (gen?.optBoolean("bloom") == true) compat.note("scene bloom (glow post-processing) is not supported")
        parOn = truthy(resolve(gen?.opt("cameraparallax")), false)
        parAmount = vec(resolve(gen?.opt("cameraparallaxamount")), 1)?.get(0) ?: 0.5f
        parDelay = vec(resolve(gen?.opt("cameraparallaxdelay")), 1)?.get(0) ?: 0.1f

        val out = ArrayList<Layer>()
        val objs: JSONArray = root.optJSONArray("objects") ?: JSONArray()
        for (i in 0 until objs.length()) {
            val o = objs.optJSONObject(i) ?: continue
            try { buildLayer(f, o)?.let { it.scripted = hasScript(o); out.add(it) } }
            catch (t: Throwable) { compat.note("object \"${o.optString("name")}\" could not be loaded (${t.javaClass.simpleName})") }
        }
        out.forEach { refresh(it) }
        layers = out
        updateAnimated()
        compat.flush()
    }

    private fun buildLayer(files: WeFiles, o: JSONObject): Layer? {
        val image = o.optString("image", "")
        if (image.isBlank()) {
            val particle = o.optString("particle", "")
            if (particle.isNotBlank()) return buildParticles(files, o, particle)
            if (o.has("text")) return buildText(files, o)
            if (o.has("sound")) { collectSound(files, o); return null }
            compat.note("object \"${o.optString("name")}\" (unknown type) is not supported")
            return null
        }

        val modelText = files.readText(image) ?: return if (image.startsWith("models/util/")) buildCompose(files, o) else {
            compat.note("model \"$image\" is missing from the package")
            null
        }
        val model = JSONObject(modelText)
        val matText = when {
            model.has("material") -> files.readText(model.optString("material"))
            model.has("passes") -> modelText
            else -> null
        } ?: return null
        val pass = JSONObject(matText).optJSONArray("passes")?.optJSONObject(0) ?: return null
        val texName = pass.optJSONArray("textures")?.optString(0, "").orEmpty()
        if (texName.isBlank() || texName == "null") return null
        val texPath = listOf(
            if (texName.endsWith(".tex")) texName else "materials/$texName.tex", "$texName.tex"
        ).firstOrNull { files.exists(it) } ?: return null

        val bmp = TexDecoder.decode(files.read(texPath) ?: return null, MAX_TEX) ?: return null

        // The author's own animation: a puppet mesh with bones + the animation the layer plays.
        var puppet: Puppet? = null
        var animId = -1
        var rate = 1f
        model.optString("puppet").takeIf { it.isNotBlank() }?.let { path ->
            puppet = files.read(path)?.let { Puppet.parse(it) }
        }
        val pp = puppet
        if (pp != null) {
            val layersArr = o.optJSONArray("animationlayers")
            if (layersArr != null) for (i in 0 until layersArr.length()) {
                val al = layersArr.optJSONObject(i) ?: continue
                if (!truthy(resolve(al.opt("visible")), true)) continue
                val id = al.optInt("animation", -1)
                if (pp.anims.containsKey(id)) { animId = id; rate = al.optDouble("rate", 1.0).toFloat(); break }
            }
        }
        val layer = Layer(o, bmp, buildEffects(files, o), puppet, animId, rate)
        layer.additive = pass.optString("blending", "").equals("additive", ignoreCase = true)
        return layer
    }

    /** A layer without a picture of its own (compose / fullscreen): effects run on a blank canvas, e.g. audio bars. */
    private fun buildCompose(files: WeFiles, o: JSONObject): Layer? {
        val effects = buildEffects(files, o)
        if (effects.isEmpty()) return null
        val size = vec(resolve(o.opt("size")), 2) ?: floatArrayOf(pw, ph)
        val k = minOf(1f, 1024f / max(size[0], size[1]))
        val bmp = Bitmap.createBitmap((size[0] * k).toInt().coerceAtLeast(2), (size[1] * k).toInt().coerceAtLeast(2), Bitmap.Config.ARGB_8888)
        return Layer(o, bmp, effects, null, -1, 1f).also { it.compose = true }
    }

    private fun buildParticles(files: WeFiles, o: JSONObject, path: String): Layer? {
        val text = files.readText(path) ?: run { compat.note("particle file \"$path\" is missing"); return null }
        val sys = WeParticles(JSONObject(text), o.optJSONObject("instanceoverride"), files, ::resolve, { compat.note(it) })
        if (!sys.supported) return null
        sys.loadTexture()
        val bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        return Layer(o, bmp, emptyList(), null, -1, 1f).also { it.particles = sys }
    }

    private fun buildText(files: WeFiles, o: JSONObject): Layer? {
        val t = o.optJSONObject("text") ?: return null
        val size = vec(resolve(o.opt("size")), 2) ?: floatArrayOf(300f, 100f)
        val point = vec(resolve(o.opt("pointsize")), 1)?.get(0) ?: 32f
        val pad = vec(resolve(o.opt("padding")), 1)?.get(0) ?: 0f
        val scale = vec(resolve(o.opt("scale")), 3) ?: floatArrayOf(1f, 1f, 1f)
        val align = (resolve(o.opt("horizontalalign")) as? String) ?: "center"
        val ps = minOf(max(scale[0], scale[1]).coerceIn(1f, 4f), 2048f / max(size[0], size[1])).coerceAtLeast(0.25f)
        val script = t.optString("script", "")
        val sp = t.optJSONObject("scriptproperties")
        val source = if (script.isNotBlank()) WeTextScripts.create(script) { n -> resolve(sp?.opt(n)) } else null
        if (script.isNotBlank() && source == null) compat.note("text script of \"${o.optString("name")}\" is not recognised – its static text is shown")
        val st = TextState(source, resolve(t.opt("value"))?.toString().orEmpty(), loadFont(files, o.optString("font")),
            point, pad, align, size[0], size[1], ps)
        val bmp = st.render(st.current(Calendar.getInstance()))
        return Layer(o, bmp, buildEffects(files, o), null, -1, 1f).also { it.text = st; it.texScale = ps }
    }

    private fun loadFont(files: WeFiles, path: String): Typeface? {
        if (path.isBlank()) return null
        return try {
            val f = File(project.dir, ".fonts/" + path.replace('/', '_'))
            if (!f.exists()) { f.parentFile?.mkdirs(); f.writeBytes(files.read(path) ?: return null) }
            Typeface.createFromFile(f)
        } catch (_: Throwable) { compat.note("font \"$path\" could not be loaded"); null }
    }

    private fun collectSound(files: WeFiles, o: JSONObject) {
        val first = o.optJSONArray("sound")?.optString(0, "").orEmpty()
        if (first.isBlank()) return
        try {
            val f = File(project.dir, ".sounds/" + first.replace('/', '_'))
            if (!f.exists()) { f.parentFile?.mkdirs(); f.writeBytes(files.read(first) ?: return) }
            soundSpecs.add(SoundSpec(o, f))
        } catch (_: Throwable) { compat.note("sound \"$first\" could not be loaded") }
    }

    private fun soundVolume(o: JSONObject): Float = (vec(resolve(o.opt("volume")), 1)?.get(0) ?: 1f).coerceIn(0f, 1f)

    override fun attachMain(context: android.content.Context) {
        for (sp in soundSpecs) sounds.add(WeSound(sp.file, soundVolume(sp.obj)).also {
            it.setPlayback(playback.first, playback.second, playback.third); it.start(); it.setVisible(soundsVisible)
        })
    }

    override fun contentSize(): IntArray = intArrayOf(pw.toInt().coerceAtLeast(1), ph.toInt().coerceAtLeast(1))

    override fun applyPlayback(muted: Boolean, speed: Float, pitch: Float) {
        this.speed = speed.coerceIn(0.1f, 4f)
        playback = Triple(muted, this.speed, pitch)
        sounds.forEach { it.setPlayback(muted, this.speed, pitch) }
    }
    private var playback = Triple(false, 1f, 1f)

    override fun setVisible(visible: Boolean) {
        soundsVisible = visible
        sounds.forEach { it.setVisible(visible) }
    }

    private fun buildEffects(files: WeFiles, o: JSONObject): List<Effect> {
        val list = ArrayList<Effect>()
        val arr = o.optJSONArray("effects") ?: return list
        for (i in 0 until arr.length()) {
            val node = arr.optJSONObject(i) ?: continue
            try {
                val def = JSONObject(files.readText(node.optString("file")) ?: run {
                    compat.note("effect \"${node.optString("file")}\" is missing from the package"); null
                } ?: continue)
                val scales = HashMap<String, Float>()
                def.optJSONArray("fbos")?.let { fa ->
                    for (q in 0 until fa.length()) fa.optJSONObject(q)?.let { scales[it.optString("name")] = it.optDouble("scale", 1.0).toFloat().coerceAtLeast(1f) }
                }
                val defPasses = def.optJSONArray("passes") ?: continue
                val scenePasses = node.optJSONArray("passes")
                val fxs = ArrayList<Fx>()
                for (j in 0 until defPasses.length()) {
                    val pj = defPasses.optJSONObject(j) ?: continue
                    val mat = JSONObject(files.readText(pj.optString("material")) ?: continue)
                        .optJSONArray("passes")?.optJSONObject(0) ?: continue
                    val shader = mat.optString("shader")
                    val vert = files.readText("shaders/$shader.vert")
                    val frag = files.readText("shaders/$shader.frag")
                    if (vert == null || frag == null) { compat.note("shader \"$shader\" is missing from the package"); continue }
                    val sp = scenePasses?.optJSONObject(j)

                    val constants = JSONObject()
                    for (src in listOf(mat.optJSONObject("constantshadervalues"), pj.optJSONObject("constantshadervalues"),
                        sp?.optJSONObject("constantshadervalues"))) {
                        if (src == null) continue
                        for (key in src.keys()) constants.put(key, src.get(key))
                    }

                    val textures = ArrayList<String?>()
                    for (src in listOf(mat.optJSONArray("textures"), sp?.optJSONArray("textures"))) {
                        if (src == null) continue
                        for (k in 0 until src.length()) {
                            val s = if (src.isNull(k)) null else src.optString(k).takeIf { it.isNotBlank() && it != "null" }
                            while (textures.size <= k) textures.add(null)
                            if (s != null) textures[k] = s
                        }
                    }
                    val combos = HashMap<String, Int>()
                    for (src in listOf(mat.optJSONObject("combos"), sp?.optJSONObject("combos"))) {
                        if (src == null) continue
                        for (key in src.keys()) combos[key] = comboInt(src.get(key))
                    }

                    val bind = ArrayList<Pair<Int, String>>()
                    pj.optJSONArray("bind")?.let { b ->
                        for (k in 0 until b.length()) b.optJSONObject(k)?.let { bind.add(it.optInt("index") to it.optString("name")) }
                    }
                    val bound = textures.indices.filter { it > 0 && textures[it] != null }.toSet()
                    val allCombos = WeShaderLib.collectCombos(listOf(vert, frag), combos, bound)
                    fxs.add(Fx(vert, frag, allCombos, constants, textures, bind,
                        pj.optString("target").takeIf { it.isNotBlank() }, WeShaderLib.uniforms(vert, frag), shader, scales))
                }
                if (fxs.isNotEmpty()) list.add(Effect(node, fxs))
            } catch (t: Throwable) { compat.note("effect \"${node.optString("file")}\" is broken (${t.javaClass.simpleName})") }
        }
        return list
    }

    private fun comboInt(v: Any?): Int = when (v) { is Boolean -> if (v) 1 else 0; is Number -> v.toInt(); else -> 0 }

    // ── properties (user switches) ────────────────────────────────────────────────

    /** The user changed a project property: recompute everything that depends on it. Any thread. */
    override fun updateProperties(p: WeProject) {
        project = p
        layers.forEach { refresh(it) }
        updateAnimated()
        sounds.forEachIndexed { i, sd -> soundSpecs.getOrNull(i)?.let { sd.setVolume(soundVolume(it.obj)) } }
    }

    private fun refresh(l: Layer) {
        val o = l.obj
        curLayer = l
        l.visible = truthy(rv(l, "visible"), true)
        val origin = vec(rv(l, "origin"), 3) ?: floatArrayOf(0f, 0f, 0f)
        val scale = vec(rv(l, "scale"), 3) ?: floatArrayOf(1f, 1f, 1f)
        val angles = vec(rv(l, "angles"), 3) ?: floatArrayOf(0f, 0f, 0f)
        vec(resolve(o.opt("parallaxDepth")), 2)?.let { l.depthX = it[0]; l.depthY = it[1] }
        val size = if (l.text != null) floatArrayOf(l.bmp.width / l.texScale, l.bmp.height / l.texScale)
            else vec(rv(l, "size"), 2) ?: floatArrayOf(l.bmp.width.toFloat(), l.bmp.height.toFloat())
        val color = vec(rv(l, "color"), 3) ?: floatArrayOf(1f, 1f, 1f)
        l.x = origin[0]; l.y = origin[1]; l.rot = angles[2]
        l.sx = scale[0]; l.sy = scale[1]
        l.w = size[0] * scale[0]; l.h = size[1] * scale[1]
        l.alpha = (vec(rv(l, "alpha"), 1)?.get(0) ?: 1f).coerceIn(0f, 1f)
        val br = vec(rv(l, "brightness"), 1)?.get(0) ?: 1f
        l.r = color[0] * br; l.g = color[1] * br; l.b = color[2] * br
        for (e in l.effects) {
            e.enabled = truthy(resolve(e.node.opt("visible")), true)
            for (fx in e.passes) fx.values = uniformValues(fx)
        }
        l.needsFx = true
    }

    private fun updateAnimated() {
        val vis = layers.filter { it.visible }
        val smooth = vis.any { l ->
            l.moves || l.particles != null || l.scripted || l.activeEffects.any { e -> e.passes.any { it.usesTime } }
        }
        val ticking = vis.any { it.text?.source != null }
        animated = smooth || ticking
        frame = if (smooth) 40L else 1000L          // 25 fps: scenes look the same, the GPU works 25% less than at 33 ms
    }

    private fun uniformValues(fx: Fx): Map<String, FloatArray> {
        val m = HashMap<String, FloatArray>()
        for (u in fx.uniforms) {
            val meta = u.meta ?: continue
            val key = meta.optString("material", "").takeIf { it.isNotBlank() } ?: continue
            val raw: Any? = if (fx.constants.has(key)) fx.constants.get(key) else meta.opt("default")
            val n = when (u.type) { "vec2" -> 2; "vec3" -> 3; "vec4" -> 4; else -> 1 }
            vec(resolve(raw), n)?.let { m[u.name] = it }
        }
        return m
    }

    // ── value helpers ─────────────────────────────────────────────────────────

    /** Plain value, or { "user": propertyName, "value": default } → the user's current value if set. */
    private fun hasScript(o: JSONObject): Boolean {
        val c = JSONObject(o.toString()); c.remove("text")           // a text layer's own script is handled by TextState
        return c.toString().contains("\"script\":\"")
    }

    /** value of a layer property: what a script wrote, else the scene's value (user binding / script result). */
    private fun rv(l: Layer, key: String): Any? = if (l.overrides.containsKey(key)) l.overrides[key] else resolve(l.obj.opt(key))

    private fun resolve(v: Any?): Any? {
        if (v !is JSONObject) return v
        if (v.optString("script", "").isNotBlank()) return scriptValue(v)
        val user = v.opt("user")
        val name = when (user) { is String -> user; is JSONObject -> user.optString("name", ""); else -> "" }
        if (name.isNotBlank()) project.userProperties.optJSONObject(name)?.opt("value")?.let { return convertUserValue(it, v) }
        return if (v.has("value")) v.opt("value") else null
    }

    /** A bool property can drive a number (alpha) – and a slider/colour keeps its own shape. */
    private fun convertUserValue(userValue: Any, binding: JSONObject): Any? {
        val default = binding.opt("value")
        return if (default is Number && userValue is Boolean) (if (userValue) 1 else 0) else userValue
    }

    private fun truthy(v: Any?, default: Boolean): Boolean = when (v) {
        null, JSONObject.NULL -> default
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v != "false" && v != "0"
        else -> default
    }

    private fun vec(v: Any?, n: Int): FloatArray? {
        val parts: List<Float> = when (v) {
            is Number -> listOf(v.toFloat())
            is Boolean -> listOf(if (v) 1f else 0f)
            is String -> v.trim().split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
            is JSONArray -> (0 until v.length()).map { v.optDouble(it).toFloat() }
            else -> return null
        }
        if (parts.isEmpty()) return null
        return FloatArray(n) { parts.getOrElse(it) { parts.last() } }
    }

    override fun tick(screenW: Int, screenH: Int, audio: FloatArray) { this.audio = audio }

    /** The sound level bins, resampled to [n] values (what the audio-reactive effects ask for: 16 / 32 / 64). */
    private fun spectrum(n: Int): FloatArray {
        val src = audio
        val out = FloatArray(n)
        if (src.isEmpty()) return out
        for (i in 0 until n) {
            val a = i * src.size / n
            val b = min(max(a + 1, (i + 1) * src.size / n), src.size)
            var sum = 0f
            for (j in a until b) sum += src[j]
            out[i] = sum / (b - a).coerceAtLeast(1)
        }
        return out
    }

    // ── GL thread: draw ─────────────────────────────────────────────────────────

    override fun draw(screenW: Int, screenH: Int) {
        val list = layers
        if (!sizedForScreen && screenW > 0) {
            sizedForScreen = true
            maxFbo = (max(screenW, screenH) * 0.6f).toInt().coerceIn(640, 1280)
        }
        val nowN = System.nanoTime()
        val rawDt = if (lastNanos == 0L) 0f else ((nowN - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastNanos = nowN
        // late frames while animating = the GPU cannot keep up → draw the effects smaller (never below 448 px)
        if (animated && rawDt > frame / 1000f * 1.5f && rawDt < 0.5f) slowFrames++ else if (slowFrames > 0) slowFrames--
        if (slowFrames > 60 && maxFbo > 448) {
            maxFbo = max(448, (maxFbo * 0.75f).toInt()); slowFrames = 0
            for (l in list) {
                l.ping.forEach { it?.let { f -> WeQuad.delete(f.tex); GLES20.glDeleteFramebuffers(1, intArrayOf(f.fb), 0) } }
                l.ping = arrayOfNulls(3)
                l.named.values.forEach { f -> WeQuad.delete(f.tex); GLES20.glDeleteFramebuffers(1, intArrayOf(f.fb), 0) }
                l.named.clear(); l.needsFx = true
            }
        }
        val dt = rawDt * speed                       // "Playback speed" of the editor scales the whole scene's clock
        simTime += dt
        val time = simTime
        curDt = dt
        if (parOn) {                                           // ease towards the phone's tilt
            val f = 1f - kotlin.math.exp(-dt / max(parDelay, 0.03f))
            parX += (tiltX - parX) * f; parY += (tiltY - parY) * f
        }
        val now = Calendar.getInstance()

        // 1) effects → off-screen textures
        var usedFbo = false
        for (l in list) {
            if (!l.visible) continue
            if (l.scripted) refresh(l)
            val sys = l.particles
            if (sys != null) { sys.update(dt); continue }
            val ts = l.text
            if (ts != null) {
                val cur = ts.current(now)
                if (cur != ts.last) {                               // the clock ticked: paint the new text
                    val old = l.bmp
                    l.bmp = ts.render(cur)
                    if (l.tex != 0) { WeQuad.delete(l.tex); l.tex = 0 }
                    l.w = l.bmp.width / l.texScale * l.sx; l.h = l.bmp.height / l.texScale * l.sy
                    l.needsFx = true
                    try { old.recycle() } catch (_: Throwable) { }
                }
            }
            if (l.compose && l.activeEffects.isEmpty()) continue
            if (l.tex == 0) l.tex = WeQuad.upload(l.bmp)
            val active = l.activeEffects
            if (active.isEmpty()) { l.outTex = l.tex; continue }
            val dynamic = active.any { e -> e.passes.any { it.usesTime } }
            if (l.needsFx || dynamic || l.outTex == 0) {
                try { runEffects(l, active, time); usedFbo = true } catch (_: Throwable) { l.outTex = l.tex }
                l.needsFx = false
            }
        }
        if (usedFbo) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, WeTarget.fbo)
            GLES20.glViewport(0, 0, screenW, screenH)
        }

        // 2) compose on screen
        GLES20.glClearColor(clear[0], clear[1], clear[2], 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (list.isEmpty() || screenW <= 0 || screenH <= 0) return
        val sw = screenW.toFloat(); val sh = screenH.toFloat()
        val k = max(sw / pw, sh / ph)                       // "cover" the screen with the scene
        for (l in list) {
            if (!l.visible || l.alpha <= 0f) continue
            if (l.compose && l.activeEffects.isEmpty()) continue
            val pz = l.particles
            if (pz != null) {
                pz.draw(batch, PlaceInfo(l.x + parOffX(l), l.y + parOffY(l), l.rot, l.sx, l.sy, sw, sh, pw, ph, k, l.r, l.g, l.b, l.alpha))
                continue
            }
            val a = Math.toRadians(l.rot.toDouble())
            val c = cos(a).toFloat(); val s = sin(a).toFloat()
            val hw = l.w / 2f; val hh = l.h / 2f
            val cx = floatArrayOf(-hw, hw, -hw, hw)
            val cy = floatArrayOf(-hh, -hh, hh, hh)
            for (i in 0..3) {
                val rx = cx[i] * c - cy[i] * s
                val ry = cx[i] * s + cy[i] * c
                xy[i * 2] = (sw / 2f + (l.x + parOffX(l) + rx - pw / 2f) * k) / sw * 2f - 1f
                xy[i * 2 + 1] = (sh / 2f + (l.y + parOffY(l) + ry - ph / 2f) * k) / sh * 2f - 1f
            }
            val tex = if (l.outTex != 0) l.outTex else l.tex
            if (l.moves) drawPuppet(l, tex, time, sw, sh, k) else quad.draw(tex, xy, l.r, l.g, l.b, l.alpha, l.additive)
        }
    }

    /** The author's bone animation: skin the mesh for this moment, place it like the layer, draw it. */
    private fun drawPuppet(l: Layer, tex: Int, time: Float, sw: Float, sh: Float, k: Float) {
        val pu = l.puppet ?: return
        val n = pu.vertexCount
        if (l.meshBuf == null) {
            l.meshOut = FloatArray(n * 2)
            l.meshBuf = ByteBuffer.allocateDirect(n * 16).order(ByteOrder.nativeOrder()).asFloatBuffer()
            l.idxBuf = ByteBuffer.allocateDirect(pu.indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
                .also { it.put(pu.indices); it.position(0) }
        }
        val out = l.meshOut
        pu.skin(pu.skinMatrices(l.animId, time, l.animRate), out)
        val a = Math.toRadians(l.rot.toDouble())
        val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val buf = l.meshBuf!!
        buf.clear()
        for (v in 0 until n) {
            val lx = out[v * 2] * l.sx; val ly = out[v * 2 + 1] * l.sy
            val rx = lx * c - ly * s; val ry = lx * s + ly * c
            val px = sw / 2f + (l.x + parOffX(l) + rx - pw / 2f) * k
            val py = sh / 2f + (l.y + parOffY(l) + ry - ph / 2f) * k
            buf.put(px / sw * 2f - 1f).put(py / sh * 2f - 1f).put(pu.uv[v * 2]).put(pu.uv[v * 2 + 1])
        }
        buf.position(0)
        quad.drawMesh(tex, buf, l.idxBuf!!, pu.indices.size, l.r, l.g, l.b, l.alpha, l.additive)
    }

    private fun parOffX(l: Layer) = if (parOn) l.depthX * parX * parAmount * pw * 0.04f else 0f
    private fun parOffY(l: Layer) = if (parOn) l.depthY * parY * parAmount * pw * 0.04f else 0f

    // ── SceneScript on properties ──────────────────────────────────────────────

    /** JSON value → JS value: "x y z" strings become vectors. */
    private fun toJs(v: Any?): Any? = when (v) {
        is Number -> v.toDouble()
        is Boolean -> v
        is String -> {
            val p = v.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
            if (p.size in 2..4 && p.size == v.trim().split(Regex("\\s+")).size) WeJs.vec(*p.toDoubleArray()) else v
        }
        else -> WeJs.Undefined
    }

    private fun scriptHosts(js: WeJs.Script) {
        val h = WeJs
        js.define("shared", sharedObj)
        js.define("engine", WeJs.JsHost(get = { k ->
            when (k) {
                "frametime" -> curDt.toDouble()
                "runtime" -> simTime.toDouble()
                "timeOfDay" -> Calendar.getInstance().let { (it.get(Calendar.HOUR_OF_DAY) * 3600 + it.get(Calendar.MINUTE) * 60 + it.get(Calendar.SECOND)) / 86400.0 }
                "isDesktopDevice", "isRunningInEditor" -> h.native { false }
                "isMobileDevice", "isWallpaper" -> h.native { true }
                "AUDIO_RESOLUTION_16" -> 16.0; "AUDIO_RESOLUTION_32" -> 32.0; "AUDIO_RESOLUTION_64" -> 64.0
                "registerAudioBuffers" -> h.native { a ->
                    val n = (a.getOrNull(0) as? Double)?.toInt() ?: 16
                    val sp = spectrum(n)
                    h.obj("resolution" to n.toDouble(), "average" to sp.average(),
                        "left" to WeJs.JsArr(sp.map { it.toDouble() as Any? }.toMutableList()),
                        "right" to WeJs.JsArr(sp.map { it.toDouble() as Any? }.toMutableList()))
                }
                else -> WeJs.Undefined
            }
        }))
        js.define("input", WeJs.JsHost(get = { k ->
            when (k) {
                "cursorWorldPosition" -> h.vec(
                    (if (cursorX.isNaN()) pw / 2f else cursorX).toDouble(), (if (cursorY.isNaN()) ph / 2f else cursorY).toDouble(), 0.0)
                "cursorLeftDown" -> fingerDown
                "cursorScreenPosition" -> h.vec(
                    (if (cursorX.isNaN()) pw / 2f else cursorX).toDouble(), (ph - (if (cursorY.isNaN()) ph / 2f else cursorY)).toDouble())
                else -> WeJs.Undefined
            }
        }))
        val layerHost = WeJs.JsHost(
            get = { k ->
                val l = curLayer
                if (l == null) WeJs.Undefined else when (k) {
                    "name" -> l.obj.optString("name")
                    else -> toJs(if (l.overrides.containsKey(k)) l.overrides[k] else resolveNoScript(l.obj.opt(k)))
                }
            },
            set = { k, v -> curLayer?.overrides?.put(k, WeJs.toJson(v)) }
        )
        js.define("thisLayer", layerHost); js.define("thisObject", layerHost)
        js.define("thisScene", WeJs.JsHost(get = { WeJs.Undefined }))
    }

    /** A property's plain value: user binding or default, never running its script (a script must not call itself). */
    private val stripped = java.util.IdentityHashMap<JSONObject, JSONObject>()
    private fun resolveNoScript(v: Any?): Any? {
        if (v !is JSONObject) return v
        val c = synchronized(stripped) { stripped.getOrPut(v) { JSONObject(v.toString()).also { it.remove("script") } } }
        return resolve(c)
    }

    private fun scriptValue(v: JSONObject): Any? {
        val base = resolveNoScript(v)
        synchronized(scripts) {
            if (failedScripts.contains(v)) return base
            val inst = scripts[v] ?: try {
                val src = v.optString("script")
                val sp = v.optJSONObject("scriptproperties")
                val js = WeJs.compile(src, Calendar.getInstance()) { scriptHosts(it) }
                js.properties()?.let { props -> if (sp != null) for (k in props.keys.toList()) resolve(sp.opt(k))?.let { props[k] = WeJs.fromJson(it) } }
                ScriptInst(js, curLayer).also { scripts[v] = it }
            } catch (t: Throwable) {
                failedScripts.add(v)
                compat.note("a property script is not supported (" + (t.message ?: t.javaClass.simpleName).take(80) + ")")
                compat.flush()
                return base
            }
            return try {
                inst.js.setNow(Calendar.getInstance())
                val arg = toJs(base)
                if (!inst.inited) { inst.inited = true; if (inst.js.hasFunction("init")) inst.js.call("init", arg) }
                val r = if (inst.js.hasFunction("update")) inst.js.call("update", arg) else WeJs.Undefined
                if (r === WeJs.Undefined) base else (WeJs.toJson(r) ?: base)
            } catch (t: Throwable) {
                failedScripts.add(v)
                compat.note("a property script stopped (" + (t.message ?: t.javaClass.simpleName).take(80) + ")")
                compat.flush()
                base
            }
        }
    }

    // ── effects ───────────────────────────────────────────────────────────────

    private fun runEffects(l: Layer, effects: List<Effect>, time: Float) {
        // effects run on a picture no bigger than maxFbo: GPU cost is the number of pixels, and the phone screen
        // gains nothing from more. (The picture is stretched back to the layer size when it is drawn.)
        val big = max(l.bmp.width, l.bmp.height)
        val sc = if (big > maxFbo) maxFbo.toFloat() / big else 1f
        val w = max(2, (l.bmp.width * sc).toInt()); val h = max(2, (l.bmp.height * sc).toInt())
        var current = l.tex
        var curW = w; var curH = h
        var currentFbo: Fbo? = null
        GLES20.glDisable(GLES20.GL_BLEND)

        for (e in effects) {
            val input = current; val inW = curW; val inH = curH         // "previous" inside an effect = what it started with
            val inputFbo = currentFbo
            for (fx in e.passes) {
                if (!ensureProgram(fx)) continue
                val target: Fbo = if (fx.target != null) {
                    val sc = fx.scales[fx.target] ?: 1f                  // e.g. blur works on a quarter-size buffer
                    l.named.getOrPut(fx.target) { newFbo(max(1, (w / sc).toInt()), max(1, (h / sc).toInt())) }
                } else {
                    var idx = 0
                    while (l.ping[idx] != null && (l.ping[idx] === currentFbo || l.ping[idx] === inputFbo)) idx++
                    l.ping[idx] ?: newFbo(w, h).also { l.ping[idx] = it }
                }
                val tw = target.w; val th = target.h

                // texture per slot: slot 0 = what the previous pass produced; binds / pass textures for the rest
                val slotTex = HashMap<Int, Int>()
                val slotSize = HashMap<Int, IntArray>()
                slotTex[0] = current; slotSize[0] = intArrayOf(curW, curH)
                fx.textures.forEachIndexed { i, name ->
                    if (i > 0 && name != null) texture(name)?.let { slotTex[i] = it.first; slotSize[i] = it.second }
                }
                for ((index, name) in fx.bind) {
                    if (name == "previous") { slotTex[index] = input; slotSize[index] = intArrayOf(inW, inH) }
                    else {
                        val f = l.named[name]
                        if (f != null) { slotTex[index] = f.tex; slotSize[index] = intArrayOf(f.w, f.h) }
                        else { slotTex[index] = current; slotSize[index] = intArrayOf(curW, curH) }
                    }
                }

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fb)
                GLES20.glViewport(0, 0, tw, th)
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glUseProgram(fx.program)

                for (u in fx.uniforms) setUniform(fx, u, slotTex, slotSize, time, tw, th)

                fxBuf.clear()
                val v = floatArrayOf(-1f, -1f, 0f, 0f, 0f, 1f, -1f, 0f, 1f, 0f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f, 1f, 1f)
                fxBuf.put(v)
                if (fx.aPos >= 0) { fxBuf.position(0); GLES20.glEnableVertexAttribArray(fx.aPos)
                    GLES20.glVertexAttribPointer(fx.aPos, 3, GLES20.GL_FLOAT, false, 20, fxBuf) }
                if (fx.aUV >= 0) { fxBuf.position(3); GLES20.glEnableVertexAttribArray(fx.aUV)
                    GLES20.glVertexAttribPointer(fx.aUV, 2, GLES20.GL_FLOAT, false, 20, fxBuf) }
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                if (fx.aPos >= 0) GLES20.glDisableVertexAttribArray(fx.aPos)
                if (fx.aUV >= 0) GLES20.glDisableVertexAttribArray(fx.aUV)

                current = target.tex; curW = tw; curH = th
                currentFbo = target
            }
        }
        l.outTex = current
    }

    private fun setUniform(
        fx: Fx, u: WeShaderLib.Uniform, slotTex: Map<Int, Int>, slotSize: Map<Int, IntArray>,
        time: Float, w: Int, h: Int
    ) {
        val loc = fx.locs.getOrPut(u.name) { GLES20.glGetUniformLocation(fx.program, u.name) }
        if (loc < 0) return
        val name = u.name
        if (u.arrayLen > 0) {                                           // g_AudioSpectrum16/32/64 Left/Right
            audioRe.matchEntire(name)?.let { GLES20.glUniform1fv(loc, u.arrayLen, spectrum(u.arrayLen), 0) }
            return
        }
        texRe.matchEntire(name)?.let { m ->
            val i = m.groupValues[1].toInt()
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, slotTex[i] ?: texture("util/white")?.first ?: 0)
            GLES20.glUniform1i(loc, i)
            return
        }
        texResRe.matchEntire(name)?.let { m ->
            val s = slotSize[m.groupValues[1].toInt()] ?: intArrayOf(w, h)
            GLES20.glUniform4f(loc, s[0].toFloat(), s[1].toFloat(), s[0].toFloat(), s[1].toFloat())
            return
        }
        when (name) {
            "g_Time" -> GLES20.glUniform1f(loc, time)
            "g_ModelViewProjectionMatrix", "g_EffectTextureProjectionMatrix", "g_EffectTextureProjectionMatrixInverse" ->
                GLES20.glUniformMatrix4fv(loc, 1, false,
                    floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f), 0)
            "g_Screen" -> GLES20.glUniform3f(loc, w.toFloat(), h.toFloat(), w.toFloat() / h)
            "g_ParallaxPosition", "g_PointerPosition", "g_PointerPositionLast" -> GLES20.glUniform2f(loc, 0.5f, 0.5f)
            "g_Color" -> GLES20.glUniform3f(loc, 1f, 1f, 1f)
            "g_Alpha", "g_Brightness" -> GLES20.glUniform1f(loc, 1f)
            else -> {
                if (name.startsWith("g_Texture") && name.endsWith("Rotation")) { GLES20.glUniform4f(loc, 1f, 0f, 0f, 1f); return }
                val v = fx.values[name] ?: return
                when (u.type) {
                    "float" -> GLES20.glUniform1f(loc, v[0])
                    "int" -> GLES20.glUniform1i(loc, v[0].toInt())
                    "vec2" -> GLES20.glUniform2f(loc, v[0], v[1])
                    "vec3" -> GLES20.glUniform3f(loc, v[0], v[1], v[2])
                    "vec4" -> GLES20.glUniform4f(loc, v[0], v[1], v[2], v[3])
                }
            }
        }
    }

    private fun ensureProgram(fx: Fx): Boolean {
        if (fx.program != 0) return true
        if (fx.failed) return false
        return try {
            val warn: (String) -> Unit = { compat.note("shader \"${fx.name}\": $it") }
            val vs = WeShaderLib.translate("vert", fx.vertSrc, fx.combos, warn)
            val fs = WeShaderLib.translate("frag", fx.fragSrc, fx.combos, warn)
            fx.program = GLProgram.build(vs, fs)
            fx.aPos = GLES20.glGetAttribLocation(fx.program, "a_Position")
            fx.aUV = GLES20.glGetAttribLocation(fx.program, "a_TexCoord")
            fx.locs.clear()
            true
        } catch (t: Throwable) {
            fx.failed = true; fx.program = 0
            compat.note("shader \"${fx.name}\" failed to compile on this device: " + (t.message?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(140) ?: t.javaClass.simpleName))
            compat.flush()
            false
        }
    }

    private fun newFbo(w: Int, h: Int): Fbo {
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val f = IntArray(1); GLES20.glGenFramebuffers(1, f, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0)
        return Fbo(t[0], f[0], w, h)
    }

    /** Mask / helper textures by name: `util/white|black|noise` are generated, others come from the project. */
    private fun texture(name: String): Pair<Int, IntArray>? {
        texCache[name]?.let { return it }
        val bmp: Bitmap = when (name) {
            "util/white" -> solid(Color.WHITE)
            "util/black" -> solid(Color.BLACK)
            "util/noise" -> noise()
            else -> files?.let { f ->
                listOf("materials/$name.tex", "$name.tex").firstOrNull { f.exists(it) }
                    ?.let { TexDecoder.decode(f.read(it) ?: return@let null, MAX_TEX) }
            } ?: solid(Color.WHITE)
        }
        val id = WeQuad.upload(bmp)
        val r = id to intArrayOf(bmp.width, bmp.height)
        bmp.recycle()
        texCache[name] = r
        return r
    }

    private fun solid(c: Int): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { it.setPixel(0, 0, c) }

    private fun noise(): Bitmap {
        val rnd = Random(7)
        val px = IntArray(256 * 256) { Color.rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)) }
        return Bitmap.createBitmap(px, 256, 256, Bitmap.Config.ARGB_8888)
    }

    // ── lifecycle ───────────────────────────────────────────────────────────────

    override fun onGlContextLost() {
        quad.reset(); batch.reset()
        texCache.clear()
        for (l in layers) {
            l.particles?.onGlContextLost()
            l.tex = 0; l.outTex = 0; l.ping = arrayOfNulls(3); l.named.clear(); l.needsFx = true
            l.effects.forEach { e -> e.passes.forEach { it.program = 0; it.failed = false } }
        }
    }

    override fun glRelease() {
        // Runs on the GL thread after the renderer stopped using this content → safe to free everything.
        val old = layers
        layers = emptyList()
        for (l in old) {
            WeQuad.delete(l.tex)
            l.particles?.glRelease()
            l.ping.forEach { it?.let { f -> WeQuad.delete(f.tex); GLES20.glDeleteFramebuffers(1, intArrayOf(f.fb), 0) } }
            l.named.values.forEach { f -> WeQuad.delete(f.tex); GLES20.glDeleteFramebuffers(1, intArrayOf(f.fb), 0) }
            l.effects.forEach { e -> e.passes.forEach { if (it.program != 0) GLES20.glDeleteProgram(it.program) } }
            try { l.bmp.recycle() } catch (_: Throwable) { }
        }
        texCache.values.forEach { WeQuad.delete(it.first) }
        texCache.clear()
        quad.release(); batch.release()
    }

    override fun release() {
        // GPU + bitmaps are freed in glRelease() on the GL thread; the sounds live on the main thread
        sounds.forEach { it.release() }; sounds.clear()
    }

    private companion object {
        val texRe = Regex("g_Texture(\\d+)")
        val texResRe = Regex("g_Texture(\\d+)Resolution")
        val audioRe = Regex("g_AudioSpectrum(\\d+)(Left|Right)")
        const val MAX_TEX = 2048
        const val MAX_FBO = 2048
    }
}
