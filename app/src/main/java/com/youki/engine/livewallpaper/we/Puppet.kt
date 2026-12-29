package com.youki.engine.livewallpaper.we

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/**
 * A Wallpaper Engine "puppet" (`.mdl`): a triangle mesh bound to a few bones, plus the animation data
 * the author made in the editor (position / angle / scale of every bone for every frame).
 * Read as-is from the file, no conversion step.
 *
 * File layout (little endian), as found by reading real files:
 *  MDLV00xx  : 3×u32, material path (NUL), zero padding, u32 flag, u32 vertexBytes, vertices (80 B each:
 *              pos3 normal3 tangent4 boneIndex4(u32) weight4(f32) uv2), u32 indexBytes, u16 indices
 *  MDLS000x  : u32 end, u32 boneCount, 1 byte, then per bone: u32 flag, i32 parent, u32 64,
 *              mat4 (column-major, local bind pose), JSON text (NUL) + 1 byte
 *  MDLA000x  : u32 end, u32 animationCount, then per animation: i32 id, u32, name (NUL), mode (NUL),
 *              f32 fps, u32 frames, u32, u32 trackCount, then per bone track: u32, u32 bytes,
 *              (frames+1) × 9 floats = pos3 euler-angles3 scale3, then 36 bytes of trailer.
 */
class Puppet(
    val pos: FloatArray,            // x,y per vertex (object units, y up)
    val uv: FloatArray,             // u,v per vertex (v = 0 at the TOP, like our bitmaps)
    private val boneIdx: IntArray,  // 4 per vertex
    private val boneW: FloatArray,  // 4 per vertex
    val indices: ShortArray,
    private val parents: IntArray,
    private val bindLocal: Array<FloatArray>,
    val anims: Map<Int, Anim>
) {
    class Anim(val name: String, val mode: String, val fps: Float, val frames: Int, val tracks: List<FloatArray>)

    val vertexCount get() = pos.size / 2
    private val bones get() = parents.size

    private val invBindWorld: Array<FloatArray> = run {
        val w = worldOf(bindLocal)
        Array(bones) { invertAffine(w[it]) }
    }

    private fun worldOf(local: Array<FloatArray>): Array<FloatArray> {
        val out = arrayOfNulls<FloatArray>(bones)
        for (i in 0 until bones) out[i] = if (parents[i] < 0) local[i] else mul(out[parents[i]]!!, local[i])
        return Array(bones) { out[it]!! }
    }

    /** Skin matrices (animated pose × inverse bind pose) for [animId] at [timeSec]. */
    fun skinMatrices(animId: Int, timeSec: Float, rate: Float): Array<FloatArray>? {
        val a = anims[animId] ?: return null
        if (a.frames <= 0 || a.tracks.size < bones) return null
        val f = timeSec * rate * a.fps
        val span = a.frames.toFloat()
        val ft = when (a.mode) {
            "mirror" -> { val m = f % (2 * span); if (m < span) m else 2 * span - m }
            "single" -> f.coerceIn(0f, span)
            else -> ((f % span) + span) % span                // loop
        }
        val i0 = ft.toInt()
        val k = ft - i0
        val local = Array(bones) { b ->
            val t = a.tracks[b]
            val maxFrame = t.size / 9 - 1
            val o0 = i0.coerceAtMost(maxFrame) * 9
            val o1 = (i0 + 1).coerceAtMost(maxFrame) * 9
            fun l(j: Int) = t[o0 + j] + (t[o1 + j] - t[o0 + j]) * k
            trs(l(0), l(1), l(2), l(3), l(4), l(5), l(6), l(7), l(8))
        }
        val w = worldOf(local)
        return Array(bones) { mul(w[it], invBindWorld[it]) }
    }

    /** Moves every vertex by the bones it is bound to. Writes x,y pairs into [out]. */
    fun skin(mats: Array<FloatArray>?, out: FloatArray) {
        if (mats == null) { System.arraycopy(pos, 0, out, 0, pos.size); return }
        for (v in 0 until vertexCount) {
            val x = pos[v * 2]; val y = pos[v * 2 + 1]
            var ox = 0f; var oy = 0f
            for (k in 0 until 4) {
                val w = boneW[v * 4 + k]
                if (w <= 0f) continue
                val m = mats[boneIdx[v * 4 + k].coerceIn(0, bones - 1)]
                ox += (m[0] * x + m[4] * y + m[12]) * w          // column-major mat4
                oy += (m[1] * x + m[5] * y + m[13]) * w
            }
            out[v * 2] = ox; out[v * 2 + 1] = oy
        }
    }

    companion object {
        fun parse(data: ByteArray): Puppet? = try { parseInternal(data) } catch (_: Throwable) { null }

        private fun parseInternal(d: ByteArray): Puppet? {
            val version = String(d, 0, 8, Charsets.US_ASCII)
            if (!version.startsWith("MDLV")) return null
            if ((version.substring(4).toIntOrNull() ?: 0) < 23) return null      // older layouts: not read yet
            val bb = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
            var p = 9 + 12
            while (d[p].toInt() != 0) p++; p++                                    // material path
            while (d[p].toInt() == 0) p++                                         // padding
            p += 4                                                                // flag
            val vbytes = bb.getInt(p); p += 4
            val nv = vbytes / 80
            val pos = FloatArray(nv * 2); val uv = FloatArray(nv * 2)
            val bi = IntArray(nv * 4); val bw = FloatArray(nv * 4)
            for (i in 0 until nv) {
                val o = p + i * 80
                pos[i * 2] = bb.getFloat(o); pos[i * 2 + 1] = bb.getFloat(o + 4)
                for (k in 0 until 4) { bi[i * 4 + k] = bb.getInt(o + 40 + k * 4); bw[i * 4 + k] = bb.getFloat(o + 56 + k * 4) }
                uv[i * 2] = bb.getFloat(o + 72); uv[i * 2 + 1] = bb.getFloat(o + 76)
            }
            p += vbytes
            val ibytes = bb.getInt(p); p += 4
            val idx = ShortArray(ibytes / 2) { bb.getShort(p + it * 2) }
            p += ibytes

            // skeleton
            val s = indexOf(d, "MDLS", p)
            if (s < 0) return null
            var q = s + 9 + 4
            val nb = bb.getInt(q); q += 4
            q += 1
            val parents = IntArray(nb); val bind = ArrayList<FloatArray>()
            for (i in 0 until nb) {
                q += 4
                parents[i] = bb.getInt(q); q += 4
                q += 4
                bind.add(FloatArray(16) { bb.getFloat(q + it * 4) }); q += 64
                while (d[q].toInt() != 0) q++
                q += 2                                                            // NUL + 1 byte
            }

            // animations
            val a = indexOf(d, "MDLA", s)
            val anims = HashMap<Int, Anim>()
            if (a >= 0) {
                var r = a + 9 + 4
                val n = bb.getInt(r); r += 4
                try {
                    for (ai in 0 until n) {
                        val id = bb.getInt(r); r += 8
                        var e = r; while (d[e].toInt() != 0) e++
                        val name = String(d, r, e - r, Charsets.UTF_8); r = e + 1
                        e = r; while (d[e].toInt() != 0) e++
                        val mode = String(d, r, e - r, Charsets.US_ASCII); r = e + 1
                        val fps = bb.getFloat(r); val frames = bb.getInt(r + 4); val tracks = bb.getInt(r + 12); r += 16
                        val list = ArrayList<FloatArray>()
                        for (t in 0 until tracks) {
                            r += 4
                            val size = bb.getInt(r); r += 4
                            list.add(FloatArray(size / 4) { bb.getFloat(r + it * 4) }); r += size
                        }
                        r += 36                                                   // trailer
                        anims[id] = Anim(name, mode, fps, frames, list)
                    }
                } catch (_: Throwable) { /* keep the animations read so far */ }
            }
            return Puppet(pos, uv, bi, bw, idx, parents, bind.toTypedArray(), anims)
        }

        private fun indexOf(d: ByteArray, s: String, from: Int): Int {
            val b = s.toByteArray(Charsets.US_ASCII)
            outer@ for (i in from..d.size - b.size) {
                for (j in b.indices) if (d[i + j] != b[j]) continue@outer
                return i
            }
            return -1
        }

        // ── 4×4 matrices, column-major ─────────────────────────────────────────

        fun mul(a: FloatArray, b: FloatArray): FloatArray {
            val o = FloatArray(16)
            for (c in 0 until 4) for (r in 0 until 4) {
                var s = 0f
                for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
                o[c * 4 + r] = s
            }
            return o
        }

        /** Translate · RotateZ·RotateY·RotateX · Scale (angles in radians) */
        fun trs(px: Float, py: Float, pz: Float, ax: Float, ay: Float, az: Float, sx: Float, sy: Float, sz: Float): FloatArray {
            val cx = cos(ax); val sxn = sin(ax); val cy = cos(ay); val syn = sin(ay); val cz = cos(az); val szn = sin(az)
            // R = Rz * Ry * Rx
            val r00 = cz * cy;  val r01 = cz * syn * sxn - szn * cx;  val r02 = cz * syn * cx + szn * sxn
            val r10 = szn * cy; val r11 = szn * syn * sxn + cz * cx;  val r12 = szn * syn * cx - cz * sxn
            val r20 = -syn;     val r21 = cy * sxn;                   val r22 = cy * cx
            return floatArrayOf(
                r00 * sx, r10 * sx, r20 * sx, 0f,
                r01 * sy, r11 * sy, r21 * sy, 0f,
                r02 * sz, r12 * sz, r22 * sz, 0f,
                px, py, pz, 1f
            )
        }

        /** Inverse of a matrix whose last row is (0,0,0,1) (rotation/scale + translation). */
        fun invertAffine(m: FloatArray): FloatArray {
            val a = m[0]; val b = m[4]; val c = m[8]
            val d = m[1]; val e = m[5]; val f = m[9]
            val g = m[2]; val h = m[6]; val i = m[10]
            val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
            if (kotlin.math.abs(det) < 1e-12f) return floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
            val id = 1f / det
            val i00 = (e * i - f * h) * id; val i01 = (c * h - b * i) * id; val i02 = (b * f - c * e) * id
            val i10 = (f * g - d * i) * id; val i11 = (a * i - c * g) * id; val i12 = (c * d - a * f) * id
            val i20 = (d * h - e * g) * id; val i21 = (b * g - a * h) * id; val i22 = (a * e - b * d) * id
            val tx = m[12]; val ty = m[13]; val tz = m[14]
            return floatArrayOf(
                i00, i10, i20, 0f,
                i01, i11, i21, 0f,
                i02, i12, i22, 0f,
                -(i00 * tx + i01 * ty + i02 * tz), -(i10 * tx + i11 * ty + i12 * tz), -(i20 * tx + i21 * ty + i22 * tz), 1f
            )
        }
    }
}
