package com.youki.engine.livewallpaper.we

import java.io.File

/**
 * Looks at the first bytes of a file to tell what it REALLY is, whatever its name says.
 * (The Workshop used to save a downloaded .pkg / .mpkg as ".mp4", and the importer trusted the name.)
 */
object WePackage {

    enum class Kind { ZIP, PKG, OTHER }

    /** Extensions that mean "a Wallpaper Engine package that still has to be unpacked". */
    val PACKAGE_EXTS = setOf("zip", "pkg", "mpkg", "youki")

    fun sniff(file: File): Kind = try {
        file.inputStream().use { i ->
            val h = ByteArray(32)
            val n = i.read(h)
            if (n > 0) sniff(h, n) else Kind.OTHER
        }
    } catch (_: Throwable) { Kind.OTHER }

    fun sniff(h: ByteArray, n: Int = h.size): Kind {
        // ZIP: "PK" 03 04 (normal), 05 06 (empty), 07 08 (spanned)
        if (n >= 4 && h[0] == 0x50.toByte() && h[1] == 0x4B.toByte() &&
            (h[2].toInt() == 3 || h[2].toInt() == 5 || h[2].toInt() == 7)) return Kind.ZIP
        // PKG / MPKG: [int32 length][version text such as "PKGV0001"]
        if (n >= 8) {
            val len = (h[0].toInt() and 255) or ((h[1].toInt() and 255) shl 8) or
                ((h[2].toInt() and 255) shl 16) or ((h[3].toInt() and 255) shl 24)
            if (len in 4..24) {
                val take = minOf(len, n - 4)
                if (take > 0 && String(h, 4, take, Charsets.ISO_8859_1).uppercase().contains("PKG")) return Kind.PKG
            }
        }
        return Kind.OTHER
    }

    /** The extension a downloaded file should get, going by its content; null = not a package. */
    fun extensionFor(file: File, preferred: String = ""): String? = when (sniff(file)) {
        Kind.ZIP -> "zip"
        Kind.PKG -> if (preferred.equals("mpkg", true)) "mpkg" else "pkg"
        Kind.OTHER -> null
    }
}
