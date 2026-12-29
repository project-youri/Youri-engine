package com.youki.engine.livewallpaper.we

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The shared `assets` folder of Wallpaper Engine, supplied by the user from their own installation
 * (zipped). Scenes fall back to it for materials, textures, shaders and particles they don't ship.
 */
object WeAssets {
    private const val MAX_BYTES = 4L shl 30   // guard against zip bombs
    private const val MAX_FILES = 100_000

    /** Set once per process by the Application (the wallpaper may run in its own process). */
    @Volatile var dir: File? = null
        private set

    fun init(context: Context) { dir = File(context.filesDir, "we_assets") }

    fun isInstalled() = dir?.let { File(it, "materials").isDirectory } == true

    /** Unpacks [zip] and swaps it in only if it really is an assets folder. Call off the main thread. */
    @Synchronized
    fun importZip(context: Context, zip: Uri) {
        val target = dir ?: error("WeAssets not initialised")
        val tmp = File(context.filesDir, "we_assets.tmp")
        tmp.deleteRecursively()
        check(tmp.mkdirs()) { "Cannot create temp folder" }
        try {
            val rootPath = tmp.canonicalPath + File.separator
            var total = 0L
            var count = 0
            val input = context.contentResolver.openInputStream(zip) ?: error("Cannot open the file")
            ZipInputStream(input.buffered()).use { z ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val e = z.nextEntry ?: break
                    val out = File(tmp, e.name.replace('\\', '/'))
                    require(out.canonicalPath.startsWith(rootPath)) { "Unsafe path in zip" }
                    if (e.isDirectory) continue
                    require(++count <= MAX_FILES) { "Too many files" }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        while (true) {
                            val n = z.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= MAX_BYTES) { "Archive too large" }
                            o.write(buf, 0, n)
                        }
                    }
                }
            }
            // The zip may hold "materials/..." directly, or "assets/materials/..." (or deeper).
            val root = tmp.walkTopDown().maxDepth(4).firstOrNull {
                it.isDirectory && File(it, "materials").isDirectory && File(it, "shaders").isDirectory
            } ?: error("This is not a Wallpaper Engine assets folder (materials + shaders missing)")
            target.deleteRecursively()
            check(root.renameTo(target)) { "Cannot install the assets" }
        } finally {
            tmp.deleteRecursively()
        }
    }

    fun delete() { dir?.deleteRecursively() }
}
