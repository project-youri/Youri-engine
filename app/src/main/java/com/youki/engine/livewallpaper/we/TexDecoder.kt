package com.youki.engine.livewallpaper.we

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes a Wallpaper Engine `.tex` texture into a Bitmap.
 *
 * Header: "TEXV…" "TEXI…" format flags texW texH imgW imgH unk, then "TEXB000n" container:
 * imageCount, (v3+) freeImageFormat, (v4) videoFlag; per image: mipCount; per mip: width height
 * (v2+: lz4Flag decompressedSize) byteCount bytes. Only the first (largest) mip is used.
 * Pixels are either an embedded PNG/JPG, raw RGBA / 2-channel / 1-channel, or DXT1/3/5.
 */
object TexDecoder {

    /**
     * @param maxSide pictures stored larger than this are decoded smaller (embedded PNG/JPG only).
     * Bitmaps come back with STRAIGHT (non-premultiplied) alpha, which is what effect shaders expect.
     */
    fun decode(data: ByteArray, maxSide: Int = 0): Bitmap? = try { decodeInternal(data, maxSide) } catch (_: Throwable) { null }

    private fun decodeInternal(data: ByteArray, maxSide: Int): Bitmap? {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun cstr(): String {
            val sb = StringBuilder()
            while (bb.hasRemaining()) { val c = bb.get().toInt(); if (c == 0) break; sb.append(c.toChar()) }
            return sb.toString()
        }
        if (!cstr().startsWith("TEXV")) return null
        if (!cstr().startsWith("TEXI")) return null
        val format = bb.int
        bb.int                                   // flags
        val texW = bb.int; val texH = bb.int     // padded (multiple of 4) texture size
        val imgW = bb.int; val imgH = bb.int
        bb.int                                   // unknown

        val container = cstr()
        if (!container.startsWith("TEXB")) return null
        val ver = container.substring(4).toIntOrNull() ?: return null
        val imageCount = bb.int
        var freeImage = -1
        if (ver >= 3) freeImage = bb.int
        var isVideo = false
        if (ver >= 4) isVideo = bb.int == 1
        if (imageCount < 1 || isVideo) return null

        bb.int                                   // mip count (we only need the first)
        val w = bb.int; val h = bb.int
        val raw: ByteArray
        if (ver >= 2) {
            val lz4 = bb.int
            val decSize = bb.int
            val size = bb.int
            val comp = ByteArray(size); bb.get(comp)
            raw = if (lz4 == 1) Lz4.decompress(comp, decSize) else comp
        } else {
            val size = bb.int
            raw = ByteArray(size); bb.get(raw)
        }

        // An embedded normal picture (PNG, JPG…)
        if (freeImage != -1) {
            val opts = BitmapFactory.Options().apply { inPremultiplied = false }
            if (maxSide > 0) {
                val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, b)
                var sample = 1
                while (maxOf(b.outWidth, b.outHeight) / sample > maxSide) sample *= 2
                opts.inSampleSize = sample
            }
            return BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        }
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384) return null

        val px = IntArray(w * h)
        val dxtSize1 = ((w + 3) / 4) * ((h + 3) / 4) * 8
        when {
            format == 5 -> Etc2.decodeRgba8(raw, w, h, px)         // mobile (.mpkg) textures
            raw.size == dxtSize1 && format == 7 -> Dxt.decode(raw, w, h, 1, px)
            format == 7 -> Dxt.decode(raw, w, h, 1, px)
            format == 6 -> Dxt.decode(raw, w, h, 3, px)
            format == 4 -> Dxt.decode(raw, w, h, 5, px)
            raw.size >= w * h * 4 -> for (i in 0 until w * h) {       // RGBA8888
                val o = i * 4
                px[i] = (raw[o + 3].toInt() and 255 shl 24) or (raw[o].toInt() and 255 shl 16) or
                        (raw[o + 1].toInt() and 255 shl 8) or (raw[o + 2].toInt() and 255)
            }
            raw.size >= w * h * 2 -> for (i in 0 until w * h) {       // 2 channels: grey + alpha
                val g = raw[i * 2].toInt() and 255; val a = raw[i * 2 + 1].toInt() and 255
                px[i] = (a shl 24) or (g shl 16) or (g shl 8) or g
            }
            raw.size >= w * h -> for (i in 0 until w * h) {           // 1 channel
                val g = raw[i].toInt() and 255
                px[i] = (255 shl 24) or (g shl 16) or (g shl 8) or g
            }
            else -> return null
        }
        // The stored texture is padded to a multiple of 4 (and the .mpkg version is also stored at
        // half size). Keep only the real picture area, scaled by how much smaller the mip is.
        var cw = w; var ch = h
        if (texW > 0 && texH > 0 && imgW > 0 && imgH > 0) {
            cw = (imgW * w.toFloat() / texW).toInt().coerceIn(1, w)
            ch = (imgH * h.toFloat() / texH).toInt().coerceIn(1, h)
        }
        val bmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        bmp.isPremultiplied = false                       // keep the colours exactly as stored
        bmp.setPixels(px, 0, w, 0, 0, cw, ch)             // stride = w, so cropping is free
        return bmp
    }
}

/** LZ4 block decompression. */
object Lz4 {
    fun decompress(src: ByteArray, outSize: Int): ByteArray {
        val dst = ByteArray(outSize)
        var s = 0; var d = 0
        while (s < src.size && d < outSize) {
            val token = src[s++].toInt() and 255
            var lit = token ushr 4
            if (lit == 15) { while (s < src.size) { val b = src[s++].toInt() and 255; lit += b; if (b != 255) break } }
            val n = minOf(lit, outSize - d, src.size - s)
            System.arraycopy(src, s, dst, d, n); s += n; d += n
            if (s >= src.size || d >= outSize) break
            val off = (src[s].toInt() and 255) or ((src[s + 1].toInt() and 255) shl 8); s += 2
            var ml = token and 15
            if (ml == 15) { while (s < src.size) { val b = src[s++].toInt() and 255; ml += b; if (b != 255) break } }
            ml += 4
            if (off == 0) break
            var from = d - off
            var left = minOf(ml, outSize - d)
            while (left-- > 0 && from >= 0) dst[d++] = dst[from++]
        }
        return dst
    }
}

/** DXT1 / DXT3 / DXT5 block decompression into ARGB ints. */
object Dxt {
    fun decode(src: ByteArray, w: Int, h: Int, kind: Int, out: IntArray) {
        val bw = (w + 3) / 4; val bh = (h + 3) / 4
        val blockBytes = if (kind == 1) 8 else 16
        var p = 0
        val col = IntArray(4)
        val alpha = IntArray(16)
        for (by in 0 until bh) for (bx in 0 until bw) {
            if (p + blockBytes > src.size) return
            // Alpha part (DXT3 / DXT5)
            if (kind == 3) {
                for (i in 0 until 8) {
                    val b = src[p + i].toInt() and 255
                    alpha[i * 2] = (b and 15) * 17; alpha[i * 2 + 1] = (b ushr 4) * 17
                }
            } else if (kind == 5) {
                val a0 = src[p].toInt() and 255; val a1 = src[p + 1].toInt() and 255
                val pal = IntArray(8)
                pal[0] = a0; pal[1] = a1
                if (a0 > a1) for (i in 1..6) pal[i + 1] = ((7 - i) * a0 + i * a1) / 7
                else { for (i in 1..4) pal[i + 1] = ((5 - i) * a0 + i * a1) / 5; pal[6] = 0; pal[7] = 255 }
                var bits = 0L
                for (i in 0 until 6) bits = bits or ((src[p + 2 + i].toLong() and 255) shl (8 * i))
                for (i in 0 until 16) alpha[i] = pal[((bits ushr (3 * i)) and 7).toInt()]
            }
            val c = if (kind == 1) p else p + 8
            val c0 = (src[c].toInt() and 255) or ((src[c + 1].toInt() and 255) shl 8)
            val c1 = (src[c + 2].toInt() and 255) or ((src[c + 3].toInt() and 255) shl 8)
            col[0] = rgb565(c0); col[1] = rgb565(c1)
            if (kind != 1 || c0 > c1) { col[2] = mix(col[0], col[1], 2, 1, 3); col[3] = mix(col[0], col[1], 1, 2, 3) }
            else { col[2] = mix(col[0], col[1], 1, 1, 2); col[3] = 0 }
            var idx = (src[c + 4].toInt() and 255) or ((src[c + 5].toInt() and 255) shl 8) or
                    ((src[c + 6].toInt() and 255) shl 16) or ((src[c + 7].toInt() and 255) shl 24)
            for (i in 0 until 16) {
                val x = bx * 4 + (i and 3); val y = by * 4 + (i shr 2)
                val ci = idx and 3; idx = idx ushr 2
                if (x >= w || y >= h) continue
                var argb = col[ci]
                argb = if (kind == 1) { if (ci == 3 && c0 <= c1) 0 else argb }
                       else (argb and 0x00FFFFFF) or (alpha[i] shl 24)
                out[y * w + x] = argb
            }
            p += blockBytes
        }
    }

    private fun rgb565(v: Int): Int {
        val r = ((v shr 11) and 31) * 255 / 31
        val g = ((v shr 5) and 63) * 255 / 63
        val b = (v and 31) * 255 / 31
        return (255 shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun mix(a: Int, b: Int, wa: Int, wb: Int, div: Int): Int {
        fun ch(s: Int) = ((((a shr s) and 255) * wa + ((b shr s) and 255) * wb) / div)
        return (255 shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}


/**
 * ETC2 RGBA8 (EAC alpha block + ETC2 colour block, 16 bytes per 4×4) → ARGB ints.
 * This is the texture format of the mobile-friendly `.mpkg` packages (texture format code 5).
 */
object Etc2 {
    private val T1 = arrayOf(
        intArrayOf(2, 8), intArrayOf(5, 17), intArrayOf(9, 29), intArrayOf(13, 42),
        intArrayOf(18, 60), intArrayOf(24, 80), intArrayOf(33, 106), intArrayOf(47, 183)
    )
    private val TD = intArrayOf(3, 6, 11, 16, 23, 32, 41, 64)
    private val EAC = arrayOf(
        intArrayOf(-3, -6, -9, -15, 2, 5, 8, 14), intArrayOf(-3, -7, -10, -13, 2, 6, 9, 12),
        intArrayOf(-2, -5, -8, -13, 1, 4, 7, 12), intArrayOf(-2, -4, -6, -13, 1, 3, 5, 12),
        intArrayOf(-3, -6, -8, -12, 2, 5, 7, 11), intArrayOf(-3, -7, -9, -11, 2, 6, 8, 10),
        intArrayOf(-4, -7, -8, -11, 3, 6, 7, 10), intArrayOf(-3, -5, -8, -11, 2, 4, 7, 10),
        intArrayOf(-2, -6, -8, -10, 1, 5, 7, 9), intArrayOf(-2, -5, -8, -10, 1, 4, 7, 9),
        intArrayOf(-2, -4, -8, -10, 1, 3, 7, 9), intArrayOf(-2, -5, -7, -10, 1, 4, 6, 9),
        intArrayOf(-2, -4, -7, -10, 1, 3, 6, 9), intArrayOf(-1, -2, -3, -10, 0, 1, 2, 9),
        intArrayOf(-4, -6, -8, -9, 3, 5, 7, 8), intArrayOf(-3, -5, -7, -9, 2, 4, 6, 8)
    )

    private fun cl(v: Int) = if (v < 0) 0 else if (v > 255) 255 else v
    private fun e4(x: Int) = (x shl 4) or x
    private fun e5(x: Int) = (x shl 3) or (x shr 2)
    private fun e6(x: Int) = (x shl 2) or (x shr 4)
    private fun e7(x: Int) = (x shl 1) or (x shr 6)
    private fun pack(r: Int, g: Int, b: Int, a: Int) = (a shl 24) or (cl(r) shl 16) or (cl(g) shl 8) or cl(b)

    fun decodeRgba8(src: ByteArray, w: Int, h: Int, out: IntArray) {
        val bw = (w + 3) / 4; val bh = (h + 3) / 4
        val alpha = IntArray(16)
        val col = IntArray(16)          // RGB packed, index = x*4 + y
        for (by in 0 until bh) for (bx in 0 until bw) {
            val p = (by * bw + bx) * 16
            if (p + 16 > src.size) return
            eac(src, p, alpha)
            colorBlock(src, p + 8, col)
            for (x in 0 until 4) for (y in 0 until 4) {
                val X = bx * 4 + x; val Y = by * 4 + y
                if (X < w && Y < h) out[Y * w + X] = (alpha[x * 4 + y] shl 24) or (col[x * 4 + y] and 0xFFFFFF)
            }
        }
    }

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 255

    private fun eac(b: ByteArray, p: Int, out: IntArray) {
        val base = u(b, p); val mul = u(b, p + 1) shr 4; val tab = u(b, p + 1) and 15
        var bits = 0L
        for (i in 0 until 6) bits = (bits shl 8) or u(b, p + 2 + i).toLong()
        for (i in 0 until 16) out[i] = cl(base + EAC[tab][((bits shr (45 - 3 * i)) and 7).toInt()] * mul)
    }

    private fun colorBlock(b: ByteArray, p: Int, out: IntArray) {
        val b0 = u(b, p); val b1 = u(b, p + 1); val b2 = u(b, p + 2); val b3 = u(b, p + 3)
        val b4 = u(b, p + 4); val b5 = u(b, p + 5); val b6 = u(b, p + 6); val b7 = u(b, p + 7)
        val diff = (b3 shr 1) and 1; val flip = b3 and 1
        val lsb = (b6 shl 8) or b7; val msb = (b4 shl 8) or b5
        fun pidx(i: Int) = (((msb shr i) and 1) shl 1) or ((lsb shr i) and 1)

        var mode = 0     // 0 = ETC1-style, 1 = T, 2 = H, 3 = planar
        var r1 = 0; var g1 = 0; var bl1 = 0; var r2 = 0; var g2 = 0; var bl2 = 0
        if (diff == 1) {
            r1 = b0 shr 3; g1 = b1 shr 3; bl1 = b2 shr 3
            var dr = b0 and 7; var dg = b1 and 7; var db = b2 and 7
            if (dr >= 4) dr -= 8; if (dg >= 4) dg -= 8; if (db >= 4) db -= 8
            r2 = r1 + dr; g2 = g1 + dg; bl2 = bl1 + db
            mode = if (r2 < 0 || r2 > 31) 1 else if (g2 < 0 || g2 > 31) 2 else if (bl2 < 0 || bl2 > 31) 3 else 0
        }
        when (mode) {
            0 -> {
                val c1r: Int; val c1g: Int; val c1b: Int; val c2r: Int; val c2g: Int; val c2b: Int
                if (diff == 0) {
                    c1r = e4(b0 shr 4); c1g = e4(b1 shr 4); c1b = e4(b2 shr 4)
                    c2r = e4(b0 and 15); c2g = e4(b1 and 15); c2b = e4(b2 and 15)
                } else {
                    c1r = e5(r1); c1g = e5(g1); c1b = e5(bl1); c2r = e5(r2); c2g = e5(g2); c2b = e5(bl2)
                }
                val t1 = T1[(b3 shr 5) and 7]; val t2 = T1[(b3 shr 2) and 7]
                for (x in 0 until 4) for (y in 0 until 4) {
                    val i = x * 4 + y
                    val second = if (flip == 1) y >= 2 else x >= 2
                    val t = if (second) t2 else t1
                    val m = when (pidx(i)) { 0 -> t[0]; 1 -> t[1]; 2 -> -t[0]; else -> -t[1] }
                    out[i] = if (second) pack(c2r + m, c2g + m, c2b + m, 0) else pack(c1r + m, c1g + m, c1b + m, 0)
                }
            }
            1 -> {
                val R1 = (((b0 shr 3) and 3) shl 2) or (b0 and 3); val G1 = b1 shr 4; val B1 = b1 and 15
                val R2 = b2 shr 4; val G2 = b2 and 15; val B2 = b3 shr 4
                val d = TD[(((b3 shr 2) and 3) shl 1) or (b3 and 1)]
                val c1 = intArrayOf(e4(R1), e4(G1), e4(B1)); val c2 = intArrayOf(e4(R2), e4(G2), e4(B2))
                val paint = intArrayOf(
                    pack(c1[0], c1[1], c1[2], 0),
                    pack(c2[0] + d, c2[1] + d, c2[2] + d, 0),
                    pack(c2[0], c2[1], c2[2], 0),
                    pack(c2[0] - d, c2[1] - d, c2[2] - d, 0)
                )
                for (i in 0 until 16) out[i] = paint[pidx(i)]
            }
            2 -> {
                val R1 = (b0 shr 3) and 15; val G1 = ((b0 and 7) shl 1) or ((b1 shr 4) and 1)
                val B1 = (b1 and 8) or ((b1 and 3) shl 1) or ((b2 shr 7) and 1)
                val R2 = (b2 shr 3) and 15; val G2 = ((b2 and 7) shl 1) or ((b3 shr 7) and 1); val B2 = (b3 shr 3) and 15
                var da = (b3 and 4) or ((b3 and 1) shl 1)
                if (((R1 shl 8) or (G1 shl 4) or B1) >= ((R2 shl 8) or (G2 shl 4) or B2)) da = da or 1
                val d = TD[da]
                val c1 = intArrayOf(e4(R1), e4(G1), e4(B1)); val c2 = intArrayOf(e4(R2), e4(G2), e4(B2))
                val paint = intArrayOf(
                    pack(c1[0] + d, c1[1] + d, c1[2] + d, 0), pack(c1[0] - d, c1[1] - d, c1[2] - d, 0),
                    pack(c2[0] + d, c2[1] + d, c2[2] + d, 0), pack(c2[0] - d, c2[1] - d, c2[2] - d, 0)
                )
                for (i in 0 until 16) out[i] = paint[pidx(i)]
            }
            else -> {
                val ro = e6((b0 shr 1) and 63)
                val go = e7(((b0 and 1) shl 6) or ((b1 shr 1) and 63))
                val bo = e6(((b1 and 1) shl 5) or (b2 and 24) or ((b2 and 3) shl 1) or ((b3 shr 7) and 1))
                val rh = e6(((b3 and 124) shr 1) or (b3 and 1))
                val gh = e7((b4 shr 1) and 127)
                val bh = e6(((b4 and 1) shl 5) or ((b5 shr 3) and 31))
                val rv = e6(((b5 and 7) shl 3) or ((b6 shr 5) and 7))
                val gv = e7(((b6 and 31) shl 2) or ((b7 shr 6) and 3))
                val bv = e6(b7 and 63)
                for (x in 0 until 4) for (y in 0 until 4) {
                    out[x * 4 + y] = pack(
                        (x * (rh - ro) + y * (rv - ro) + 4 * ro + 2) shr 2,
                        (x * (gh - go) + y * (gv - go) + 4 * go + 2) shr 2,
                        (x * (bh - bo) + y * (bv - bo) + 4 * bo + 2) shr 2, 0)
                }
            }
        }
    }
}
