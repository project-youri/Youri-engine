package com.youki.engine.livewallpaper.we

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.opengl.GLES20
import com.youki.engine.livewallpaper.gl.GLProgram
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Where the object sits on the screen – everything a particle system needs to place itself. */
class PlaceInfo(
    val ox: Float, val oy: Float, val rotDeg: Float, val sx: Float, val sy: Float,
    val sw: Float, val sh: Float, val pw: Float, val ph: Float, val k: Float,
    val r: Float, val g: Float, val b: Float, val alpha: Float
)

/**
 * One Wallpaper Engine particle system (an object with a `particle` file): emitters, initializers, operators and a
 * sprite / sprite-trail renderer, simulated on the CPU and drawn in one batch. Supports the operators creators use
 * most (movement, fade, size/alpha/colour change, rotation). Whatever else a system uses is reported to [note].
 */
class WeParticles(
    private val def: JSONObject,
    private val ovr: JSONObject?,
    private val files: WeFiles,
    private val resolve: (Any?) -> Any?,
    private val note: (String) -> Unit,
    depth: Int = 0
) {
    private class P {
        var x = 0f; var y = 0f; var vx = 0f; var vy = 0f
        var rot = 0f; var av = 0f; var size = 1f; var alpha = 1f
        var r = 1f; var g = 1f; var b = 1f
        // values the initializers chose; size/alpha/colour are re-derived from them every step (operators multiply)
        var bSize = 20f; var bAlpha = 1f; var bR = 1f; var bG = 1f; var bB = 1f
        var age = 0f; var life = 1f
        var frame = 0 // picture cell for "randomframe" sprite sheets
        var seed = 0f // fixed 0..1 per particle: picks its own frequency / phase / speed
    }
    private class Emitter(
        val name: String, val origin: FloatArray, val dirs: FloatArray,
        val dmin: FloatArray, val dmax: FloatArray, val rate: Float, var burst: Int
    ) { var acc = 0f }

    private val rnd = Random(System.nanoTime())
    private fun rand(a: Float, b: Float) = if (a == b) a else a + (b - a) * rnd.nextFloat()

    // ── tiny value helpers ───────────────────────────────────────────────────────
    private fun nums(v: Any?): List<Float>? = when (val r = resolve(v)) {
        is Number -> listOf(r.toFloat())
        is Boolean -> listOf(if (r) 1f else 0f)
        is String -> r.trim().split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }.takeIf { it.isNotEmpty() }
        is JSONArray -> (0 until r.length()).map { r.optDouble(it).toFloat() }
        else -> null
    }
    private fun num(v: Any?, def: Float): Float = nums(v)?.first() ?: def
    private fun vec3(v: Any?, def: Float = 0f): FloatArray {
        val l = nums(v) ?: return floatArrayOf(def, def, def)
        return FloatArray(3) { l.getOrElse(it) { l.last() } }
    }
    private fun o(name: String, def: Float) = num(ovr?.opt(name), def)

    // ── configuration ──────────────────────────────────────────────────────────
    private val lifeMul = o("lifetime", 1f)
    private val speedMul = o("speed", 1f)
    private val sizeMul = o("size", 1f)
    private val alphaMul = o("alpha", 1f)
    private val rateMul = o("rate", 1f)
    private val maxCount = (num(def.opt("maxcount"), 100f) * o("count", 1f)).toInt().coerceIn(1, 1500)
    private val tintOverride: FloatArray? =
        (nums(ovr?.opt("colorn")) ?: nums(ovr?.opt("color")))?.let { l -> FloatArray(3) { l.getOrElse(it) { l.last() } } }

    private val emitters = ArrayList<Emitter>()
    private val inits = ArrayList<(P) -> Unit>()
    private val ops = ArrayList<(P, Float) -> Unit>()
    private var trail = false
    private var trailLen = 0.05f
    private var trailMax = 10f
    var supported = true; private set
    private var additive = false
    private var texName = ""
    private var bmp: Bitmap? = null
    private var tex = 0
    private val pool = Array(maxCount) { P() }
    private var alive = 0
    private val children = ArrayList<WeParticles>()
    private val verts = FloatArray(maxCount * 4 * 8)

    init {
        parseEmitters(); parseInitializers(); parseOperators(); parseRenderer(); parseMaterial()
        if (depth < 2) def.optJSONArray("children")?.let { arr ->
            for (i in 0 until arr.length()) {
                val name = arr.optJSONObject(i)?.optString("name").orEmpty()
                val j = files.readText(name)?.let { try { JSONObject(it) } catch (_: Throwable) { null } } ?: continue
                children.add(WeParticles(j, ovr, files, resolve, note, depth + 1))
            }
        }
        if (supported) {
            var t = min(num(def.opt("starttime"), 0f), 8f)         // the system is already "running" when the scene opens
            while (t > 0f) { step(1f / 15f); t -= 1f / 15f }
        }
    }

    private fun parseEmitters() {
        val arr = def.optJSONArray("emitter") ?: return
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val name = e.optString("name")
            if (name != "sphererandom" && name != "boxrandom") note("particle emitter \"$name\" approximated as a sphere")
            emitters.add(Emitter(name, vec3(e.opt("origin")), vec3(e.opt("directions"), 1f),
                vec3(e.opt("distancemin")), vec3(e.opt("distancemax")),
                num(e.opt("rate"), 5f) * rateMul, num(e.opt("instantaneous"), 0f).toInt()))
        }
    }

    private fun parseInitializers() {
        val arr = def.optJSONArray("initializer") ?: return
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            val lo = d.opt("min"); val hi = d.opt("max")
            when (d.optString("name")) {
                "lifetimerandom" -> { val a = num(lo, 1f); val b = num(hi, a); inits.add { it.life = rand(a, b) * lifeMul } }
                "sizerandom" -> { val a = num(lo, 20f); val b = num(hi, a); inits.add { it.bSize = rand(a, b) * sizeMul } }
                "alpharandom" -> { val a = num(lo, 1f); val b = num(hi, 1f); inits.add { it.bAlpha = rand(a, b) } }
                "velocityrandom" -> {
                    val a = vec3(lo); val b = vec3(hi)
                    inits.add { it.vx += rand(a[0], b[0]) * speedMul; it.vy += rand(a[1], b[1]) * speedMul }
                }
                "colorrandom" -> {
                    val a = vec3(lo, 1f); val b = vec3(hi, 1f)
                    val div = if (max(a.max(), b.max()) > 1.5f) 255f else 1f
                    inits.add { it.bR = rand(a[0], b[0]) / div; it.bG = rand(a[1], b[1]) / div; it.bB = rand(a[2], b[2]) / div }
                }
                "rotationrandom" -> {
                    val has = lo != null || hi != null
                    val a = vec3(lo); val b = vec3(hi)
                    inits.add { it.rot = if (has) rand(a[2], b[2]) else rand(0f, (2 * PI).toFloat()) }
                }
                "angularvelocityrandom" -> { val a = vec3(lo); val b = vec3(hi); inits.add { it.av = rand(a[2], b[2]) } }
                "turbulentvelocityrandom" -> {
                    val lo2 = num(d.opt("speedmin"), 0f); val hi2 = num(d.opt("speedmax"), lo2)
                    inits.add {
                        val ang = rand(0f, (2 * PI).toFloat()); val s = rand(lo2, hi2) * speedMul
                        it.vx += cos(ang) * s; it.vy += sin(ang) * s
                    }
                }
                else -> note("particle initializer \"${d.optString("name")}\" ignored")
            }
        }
    }

    private fun parseOperators() {
        val arr = def.optJSONArray("operator") ?: return
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            when (d.optString("name")) {
                "movement" -> {
                    val g = vec3(d.opt("gravity")); val drag = num(d.opt("drag"), 0f)
                    ops.add { p, dt ->
                        p.vx += g[0] * dt; p.vy += g[1] * dt
                        if (drag > 0f) { val f = max(0f, 1f - drag * dt); p.vx *= f; p.vy *= f }
                        p.x += p.vx * dt; p.y += p.vy * dt
                    }
                }
                "angularmovement" -> {
                    val f = vec3(d.opt("force")); val drag = num(d.opt("drag"), 0f)
                    ops.add { p, dt ->
                        p.av += f[2] * dt
                        if (drag > 0f) p.av *= max(0f, 1f - drag * dt)
                        p.rot += p.av * dt
                    }
                }
                "alphafade" -> {
                    val fin = num(d.opt("fadeintime"), 0.5f); val fout = num(d.opt("fadeouttime"), 0.5f)
                    ops.add { p, _ ->
                        val t = p.age / p.life
                        var m = 1f
                        if (fin > 0f && t < fin) m = t / fin
                        if (fout < 1f && t > fout) m = min(m, (1f - t) / (1f - fout))
                        p.alpha *= m.coerceIn(0f, 1f)
                    }
                }
                "sizechange" -> { val w = window(d, 1f, 0f); ops.add { p, _ -> p.size *= w(p.age / p.life) } }
                "alphachange" -> { val w = window(d, 1f, 0f); ops.add { p, _ -> p.alpha *= w(p.age / p.life) } }
                "colorchange" -> {
                    val a = vec3(d.opt("startvalue"), 1f); val b = vec3(d.opt("endvalue"), 1f)
                    val t0 = num(d.opt("starttime"), 0f); val t1 = num(d.opt("endtime"), 1f)
                    ops.add { p, _ ->
                        val f = ((p.age / p.life - t0) / max(0.0001f, t1 - t0)).coerceIn(0f, 1f)
                        p.r *= a[0] + (b[0] - a[0]) * f; p.g *= a[1] + (b[1] - a[1]) * f; p.b *= a[2] + (b[2] - a[2]) * f
                    }
                }
                "oscillatealpha" -> { val o = oscillator(d); ops.add { p, _ -> p.alpha *= o.value(p) } }
                "oscillatesize" -> { val o = oscillator(d, 0.8f, 1.2f); ops.add { p, _ -> p.size *= max(0f, o.value(p)) } }
                "oscillateposition" -> {
                    // WE: the move is the wave's change since the last frame; y's wave runs 2*PI*seed ahead
                    val o = oscillator(d, 0f, 10f); val mask = vec3(d.opt("mask"), 1f)
                    ops.add { p, dt ->
                        val f = o.freq(p); val t = o.time(p); val sc = o.scale(p)
                        val shifted = p.seed * (2 * PI).toFloat() + t
                        p.x += (sin(t * f) - sin((t - dt) * f)) * sc * mask[0]
                        p.y += (sin(shifted * f) - sin((shifted - dt) * f)) * sc * mask[1]
                    }
                }
                "turbulence" -> {
                    // WE (2D scenes): velocity += noise * mask * dt * strength, strength = seed*(max-min)+min
                    val lo = num(d.opt("speedmin"), 500f) * speedMul; val hi = num(d.opt("speedmax"), 1000f) * speedMul
                    val scale = num(d.opt("scale"), 0.01f); val time = num(d.opt("timescale"), 20f)
                    val ph = num(d.opt("phasemax"), 0.1f) - num(d.opt("phasemin"), 0f)
                    val mask = vec3(d.opt("mask"), 1f).also { if (d.opt("mask") == null) it[2] = 0f }
                    ops.add { p, dt ->
                        val phase = p.seed * ph + clock * time
                        val x = scale * (phase + p.x); val y = scale * (phase + p.y); val z = scale * phase
                        val strength = (p.seed * (hi - lo) + lo) * dt
                        p.vx += noise3(x, y, z) * mask[0] * strength
                        p.vy += noise3(z, x, y) * mask[1] * strength
                    }
                }
                "vortex", "vortex_v2" -> {
                    // WE: velocity += cross(radialDirection, axis) * (t*speedRange + innerSpeed), axis = +Z for 2D scenes
                    val c = controlPoint(d)
                    val inner = num(d.opt("distanceinner"), 0f); val outer = num(d.opt("distanceouter"), inner + 1f)
                    val si = num(d.opt("speedinner"), 0f); val so = num(d.opt("speedouter"), 0f)
                    ops.add { p, dt ->
                        val dx = p.x - c[0]; val dy = p.y - c[1]
                        val dist = sqrt(dx * dx + dy * dy)
                        if (dist > 0f) {
                            val t = ((dist - inner) / max(0.001f, outer - inner)).coerceIn(0f, 1f)
                            val change = (t * (so - si) + si) * speedMul * dt / dist
                            p.vx += dy * change; p.vy += -dx * change
                        }
                    }
                }
                "controlpointattract" -> {
                    // WE: pull fades linearly to 0 at the threshold: (1 - dist/threshold) * scale * dt
                    val c = controlPoint(d)
                    val force = num(d.opt("scale"), 512f) * speedMul; val reach = num(d.opt("threshold"), 512f)
                    ops.add { p, dt ->
                        val dx = c[0] - p.x; val dy = c[1] - p.y
                        val dist = sqrt(dx * dx + dy * dy)
                        if (dist > 0f && dist < reach) {
                            val pull = (1f - dist / reach) * force * dt / dist
                            p.vx += dx * pull; p.vy += dy * pull
                        }
                    }
                }
                "capvelocity" -> {
                    val cap = num(d.opt("maxspeed"), 1000f) * speedMul
                    ops.add { p, _ ->
                        val sp = sqrt(p.vx * p.vx + p.vy * p.vy)
                        if (sp > cap && sp > 0f) { p.vx *= cap / sp; p.vy *= cap / sp }
                    }
                }
                else -> note("particle operator \"${d.optString("name")}\" ignored")
            }
        }
    }

    /** start/end value + time window of sizechange / alphachange: a multiplier over the particle's life. */
    private inner class Oscillator(
        val f0: Float, val f1: Float, val s0: Float, val s1: Float, val ph0: Float, val ph1: Float
    ) {
        /** WE: (sin((phase + age) * freq) + 1) * (seed * scaleRange / 2) + scaleMin — frequency in rad/s. */
        fun value(p: P): Float {
            val freq = f0 + (f1 - f0) * p.seed
            val phase = ph0 + (ph1 - ph0) * p.seed
            return (sin((phase + p.age) * freq) + 1f) * (p.seed * (s1 - s0) * 0.5f) + s0
        }
        fun scale(p: P) = s0 + (s1 - s0) * p.seed
        fun time(p: P) = ph0 + (ph1 - ph0) * p.seed + p.age
        fun freq(p: P) = f0 + (f1 - f0) * p.seed
    }

    private fun oscillator(d: JSONObject, scaleMin: Float = 0f, scaleMax: Float = 1f) = Oscillator(
        num(d.opt("frequencymin"), 1f), num(d.opt("frequencymax"), 10f),
        num(d.opt("scalemin"), scaleMin), num(d.opt("scalemax"), scaleMax),
        num(d.opt("phasemin"), 0f), num(d.opt("phasemax"), (2 * PI).toFloat())
    )

    /** Smooth 3D gradient noise in -1..1 (stand-in for WE's simplex noise: same range and feel). */
    private fun noise3(x: Float, y: Float, z: Float): Float {
        fun fade(t: Float) = t * t * t * (t * (t * 6 - 15) + 10)
        fun grad(ix: Int, iy: Int, iz: Int, dx: Float, dy: Float, dz: Float): Float {
            var h = ix * 374761393 + iy * 668265263 + iz * 1274126177
            h = (h xor (h ushr 13)) * 1274126177
            h = h xor (h ushr 16)
            return when (h and 7) {
                0 -> dx + dy; 1 -> dx - dy; 2 -> -dx + dy; 3 -> -dx - dy
                4 -> dx + dz; 5 -> -dx + dz; 6 -> dy + dz; else -> dy - dz
            }
        }
        val x0 = kotlin.math.floor(x); val y0 = kotlin.math.floor(y); val z0 = kotlin.math.floor(z)
        val ix = x0.toInt(); val iy = y0.toInt(); val iz = z0.toInt()
        val fx = x - x0; val fy = y - y0; val fz = z - z0
        val u = fade(fx); val v = fade(fy); val w = fade(fz)
        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
        fun g(dx: Int, dy: Int, dz: Int) = grad(ix + dx, iy + dy, iz + dz, fx - dx, fy - dy, fz - dz)
        return lerp(
            lerp(lerp(g(0, 0, 0), g(1, 0, 0), u), lerp(g(0, 1, 0), g(1, 1, 0), u), v),
            lerp(lerp(g(0, 0, 1), g(1, 0, 1), u), lerp(g(0, 1, 1), g(1, 1, 1), u), v), w
        ) * 0.7f
    }

    /** A fixed control point of this system (pointer-following points stay at their offset), plus the operator's offset. */
    private fun controlPoint(d: JSONObject): FloatArray {
        val id = num(d.opt("controlpoint"), 0f).toInt()
        val list = def.optJSONArray("controlpoint")
        val point = (0 until (list?.length() ?: 0)).mapNotNull { list?.optJSONObject(it) }
            .firstOrNull { it.optInt("id") == id }
        val base = vec3(point?.opt("offset")); val extra = vec3(d.opt("origin"))
        return floatArrayOf(base[0] + extra[0], base[1] + extra[1])
    }

    private fun window(d: JSONObject, defStart: Float, defEnd: Float): (Float) -> Float {
        val a = num(d.opt("startvalue"), defStart); val b = num(d.opt("endvalue"), defEnd)
        val t0 = num(d.opt("starttime"), 0f); val t1 = num(d.opt("endtime"), 1f)
        return { t -> a + (b - a) * ((t - t0) / max(0.0001f, t1 - t0)).coerceIn(0f, 1f) }
    }

    private fun parseRenderer() {
        val r = def.optJSONArray("renderer")?.optJSONObject(0) ?: return
        when (r.optString("name")) {
            "spritetrail" -> { trail = true; trailLen = num(r.opt("length"), 0.05f); trailMax = num(r.opt("maxlength"), 10f) }
            "sprite" -> {}
            else -> note("particle renderer \"${r.optString("name")}\" drawn as plain sprites")
        }
    }

    private fun parseMaterial() {
        val matText = files.readText(def.optString("material")) ?: return
        val pass = try { JSONObject(matText).optJSONArray("passes")?.optJSONObject(0) } catch (_: Throwable) { null } ?: return
        additive = pass.optString("blending").equals("additive", ignoreCase = true)
        texName = pass.optJSONArray("textures")?.optString(0, "").orEmpty()
        if (def.optString("animationmode") == "sequence" || texName.contains("sprite sheet", ignoreCase = true)) {
            supported = false
            note("animated sprite-sheet particles (\"$texName\") are not supported yet")
        }
    }

    // Sprite sheet (WE: material .tex-json "spritesheetsequences"): one picture holding many frames.
    private var sheetFrames = 0
    private var cellW = 0
    private var cellH = 0
    private val randomFrame = def.optString("animationmode") == "randomframe"
    private val sequenceMul = num(def.opt("sequencemultiplier"), 1f)

    private fun readSheet(texPath: String) {
        val json = files.read(texPath.removeSuffix(".tex") + ".tex-json") ?: return
        val seq = try { JSONObject(String(json)).optJSONArray("spritesheetsequences")?.optJSONObject(0) } catch (_: Exception) { null }
        seq ?: return
        sheetFrames = seq.optInt("frames"); cellW = seq.optInt("width"); cellH = seq.optInt("height")
    }

    /** Worker thread: decode the particle picture (or paint a stand-in when it is one of WE's built-in ones). */
    fun loadTexture() {
        if (supported && bmp == null) {
            val path = listOf("materials/$texName.tex", "$texName.tex").firstOrNull { files.exists(it) }
            path?.let { readSheet(it) }
            // A sheet keeps its full size: cell positions are fractions of the original picture.
            bmp = (path?.let { files.read(it) }?.let { TexDecoder.decode(it, if (sheetFrames > 0) 0 else 1024) })
                ?: run {
                    note("particle texture \"$texName\" is not in the package – a generic stand-in is used")
                    standIn(texName)
                }
        }
        children.forEach { it.loadTexture() }
    }

    // ── simulation (any thread; the GL thread calls it from draw) ───────────────
    private var clock = 0f // seconds this system has run; moves the turbulence field

    fun update(dt: Float) {
        clock += dt
        if (!supported) return
        step(min(dt, 0.05f))
        children.forEach { it.update(dt) }
    }

    private fun step(dt: Float) {
        for (e in emitters) {
            var n = e.burst; e.burst = 0
            e.acc += e.rate * dt
            while (e.acc >= 1f) { n++; e.acc -= 1f }
            repeat(n) { spawn(e) }
        }
        var w = 0
        for (i in 0 until alive) {
            val p = pool[i]
            p.age += dt
            if (p.age >= p.life) continue
            p.size = p.bSize; p.alpha = p.bAlpha; p.r = p.bR; p.g = p.bG; p.b = p.bB
            for (op in ops) op(p, dt)
            if (w != i) { pool[i] = pool[w]; pool[w] = p }
            w++
        }
        alive = w
    }

    private fun spawn(e: Emitter) {
        if (alive >= maxCount) return
        val p = pool[alive++]
        p.age = 0f; p.seed = rnd.nextFloat(); p.frame = if (sheetFrames > 0) rnd.nextInt(sheetFrames) else 0; p.life = 1f; p.bSize = 20f; p.bAlpha = 1f; p.bR = 1f; p.bG = 1f; p.bB = 1f
        p.vx = 0f; p.vy = 0f; p.rot = 0f; p.av = 0f
        if (e.name == "boxrandom") {
            p.x = e.origin[0] + rand(-e.dmax[0], e.dmax[0]) * e.dirs[0]
            p.y = e.origin[1] + rand(-e.dmax[1], e.dmax[1]) * e.dirs[1]
        } else {
            val a = rand(0f, (2 * PI).toFloat())
            val d = if (e.dmax[0] > e.dmin[0]) e.dmin[0] + (e.dmax[0] - e.dmin[0]) * sqrt(rnd.nextFloat()) else e.dmax[0]
            p.x = e.origin[0] + cos(a) * d * e.dirs[0]
            p.y = e.origin[1] + sin(a) * d * e.dirs[1]
        }
        for (init in inits) init(p)
        tintOverride?.let { p.bR = it[0]; p.bG = it[1]; p.bB = it[2] }
        p.bAlpha *= alphaMul
        p.size = p.bSize; p.alpha = p.bAlpha; p.r = p.bR; p.g = p.bG; p.b = p.bB
        if (p.life <= 0f) p.life = 0.001f
    }

    // ── GL thread: draw ─────────────────────────────────────────────────────────
    fun draw(batch: ParticleBatch, pl: PlaceInfo) {
        if (!supported) return
        if (tex == 0) bmp?.let { tex = WeQuad.upload(it) }
        if (tex != 0 && alive > 0) {
            val a = Math.toRadians(pl.rotDeg.toDouble())
            val c = cos(a).toFloat(); val s = sin(a).toFloat()
            val scl = (abs(pl.sx) + abs(pl.sy)) / 2f
            var n = 0
            for (i in 0 until alive) {
                val p = pool[i]
                val al = p.alpha; val sz = p.size
                if (al <= 0.003f || sz <= 0f) continue
                val lx = p.x * pl.sx; val ly = p.y * pl.sy
                val wx = pl.ox + lx * c - ly * s; val wy = pl.oy + lx * s + ly * c
                val cxp = pl.sw / 2f + (wx - pl.pw / 2f) * pl.k          // centre in pixels
                val cyp = pl.sh / 2f + (wy - pl.ph / 2f) * pl.k
                val half = sz * scl * pl.k / 2f
                val ux: Float; val uy: Float; val vx: Float; val vy: Float     // pixel axes of the quad
                if (trail) {
                    var dx = p.vx * pl.sx; var dy = p.vy * pl.sy
                    val rdx = dx * c - dy * s; val rdy = dx * s + dy * c
                    val sp = sqrt(rdx * rdx + rdy * rdy).coerceAtLeast(0.0001f)
                    dx = rdx / sp; dy = rdy / sp
                    val len = min(sp * trailLen * sz, trailMax * 10f).coerceAtLeast(sz) * pl.k / 2f
                    ux = -dy * half; uy = dx * half                      // width (perpendicular)
                    vx = dx * len; vy = dy * len                         // length (along the motion)
                } else {
                    val rr = p.rot + a.toFloat()
                    val cosR = cos(rr); val sinR = sin(rr)
                    ux = cosR * half; uy = sinR * half
                    vx = -sinR * half; vy = cosR * half
                }
                val o = n * 32
                val cs = floatArrayOf(-1f, 1f, -1f, 1f); val ts = floatArrayOf(-1f, -1f, 1f, 1f)
                var us = floatArrayOf(0f, 1f, 0f, 1f); var vs = floatArrayOf(1f, 1f, 0f, 0f)
                if (sheetFrames > 0 && cellW > 0 && cellH > 0) {
                    val bw = bmp?.width ?: 0; val bh = bmp?.height ?: 0
                    val cols = (bw / cellW).coerceAtLeast(1)
                    // WE: random mode picks one cell; otherwise the sheet plays once per (life / multiplier)
                    val idx = if (randomFrame) p.frame else {
                        val t = p.age / p.life * sequenceMul
                        ((t - kotlin.math.floor(t)) * sheetFrames).toInt().coerceIn(0, sheetFrames - 1)
                    }
                    val c0 = idx % cols; val r0 = idx / cols
                    val fw = cellW.toFloat() / bw; val fh = cellH.toFloat() / bh
                    us = floatArrayOf((c0) * fw, (c0 + 1) * fw, c0 * fw, (c0 + 1) * fw)
                    vs = floatArrayOf((r0 + 1) * fh, (r0 + 1) * fh, r0 * fh, r0 * fh)
                }
                val colR = p.r * pl.r; val colG = p.g * pl.g; val colB = p.b * pl.b; val colA = al * pl.alpha
                for (q in 0..3) {
                    val px = cxp + ux * cs[q] + vx * ts[q]
                    val py = cyp + uy * cs[q] + vy * ts[q]
                    val i8 = o + q * 8
                    verts[i8] = px / pl.sw * 2f - 1f; verts[i8 + 1] = py / pl.sh * 2f - 1f
                    verts[i8 + 2] = us[q]; verts[i8 + 3] = vs[q]
                    verts[i8 + 4] = colR; verts[i8 + 5] = colG; verts[i8 + 6] = colB; verts[i8 + 7] = colA
                }
                n++
            }
            if (n > 0) batch.draw(tex, additive, verts, n)
        }
        children.forEach { it.draw(batch, pl) }
    }

    /** For tests / diagnostics: how many particles live right now (this system + children). */
    fun debugAlive(): Int = alive + children.sumOf { it.debugAlive() }

    fun onGlContextLost() { tex = 0; children.forEach { it.onGlContextLost() } }
    fun glRelease() { WeQuad.delete(tex); tex = 0; children.forEach { it.glRelease() }; try { bmp?.recycle() } catch (_: Throwable) { }; bmp = null }

    companion object {
        /** WE's built-in particle pictures are not shipped inside a wallpaper: paint a similar-looking stand-in. */
        fun standIn(name: String): Bitmap {
            val n = name.lowercase()
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            if (n.contains("leaf") || n.contains("leaves")) {
                p.color = Color.WHITE
                c.save(); c.rotate(-35f, 32f, 32f)
                c.drawOval(12f, 22f, 52f, 42f, p)
                p.color = Color.argb(255, 200, 200, 200); p.strokeWidth = 1.5f
                c.drawLine(12f, 32f, 52f, 32f, p)
                c.restore()
            } else {
                p.shader = RadialGradient(32f, 32f, 31f, intArrayOf(Color.WHITE, Color.argb(120, 255, 255, 255), 0),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(32f, 32f, 32f, p)
            }
            return bmp
        }
    }
}

/** Draws many coloured, textured quads with one draw call. GL thread only. */
class ParticleBatch {
    private val cap = 1500
    private var program = 0
    private var aPos = 0; private var aUV = 0; private var aCol = 0; private var uTex = 0
    private val buf: FloatBuffer = ByteBuffer.allocateDirect(cap * 4 * 8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val idx: ShortBuffer = ByteBuffer.allocateDirect(cap * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer().also {
        for (i in 0 until cap) {
            val b = (i * 4).toShort()
            it.put(b).put((b + 1).toShort()).put((b + 2).toShort()).put((b + 1).toShort()).put((b + 3).toShort()).put((b + 2).toShort())
        }
        it.position(0)
    }

    private object Src {
        const val VS = """
            attribute vec2 aPos; attribute vec2 aUV; attribute vec4 aCol;
            varying vec2 vUV; varying vec4 vCol;
            void main() { gl_Position = vec4(aPos, 0.0, 1.0); vUV = aUV; vCol = aCol; }
        """
        const val FS = """
            precision mediump float;
            varying vec2 vUV; varying vec4 vCol;
            uniform sampler2D uTex;
            void main() { vec4 t = texture2D(uTex, vUV); gl_FragColor = vec4(t.rgb * vCol.rgb, t.a) * vCol.a; }
        """
    }

    fun reset() { program = 0 }
    fun release() { if (program != 0) { GLES20.glDeleteProgram(program); program = 0 } }

    private fun ensure(): Boolean {
        if (program != 0) return true
        return try {
            program = GLProgram.build(Src.VS, Src.FS)
            aPos = GLES20.glGetAttribLocation(program, "aPos"); aUV = GLES20.glGetAttribLocation(program, "aUV")
            aCol = GLES20.glGetAttribLocation(program, "aCol"); uTex = GLES20.glGetUniformLocation(program, "uTex")
            true
        } catch (_: Throwable) { program = 0; false }
    }

    /** [data] = per vertex: x, y (NDC), u, v, r, g, b, a – 4 vertices per particle. */
    fun draw(tex: Int, additive: Boolean, data: FloatArray, count: Int) {
        if (!ensure()) return
        val n = min(count, cap)
        buf.clear(); buf.put(data, 0, n * 32)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, if (additive) GLES20.GL_ONE else GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        buf.position(0); GLES20.glEnableVertexAttribArray(aPos); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 32, buf)
        buf.position(2); GLES20.glEnableVertexAttribArray(aUV); GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 32, buf)
        buf.position(4); GLES20.glEnableVertexAttribArray(aCol); GLES20.glVertexAttribPointer(aCol, 4, GLES20.GL_FLOAT, false, 32, buf)
        idx.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, n * 6, GLES20.GL_UNSIGNED_SHORT, idx)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aUV); GLES20.glDisableVertexAttribArray(aCol)
        GLES20.glDisable(GLES20.GL_BLEND)
    }
}
