package com.youki.engine.livewallpaper.we

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads the files of a project, either loose in the folder or packed inside a Wallpaper Engine `.pkg` or `.mpkg`.
 *
 * .pkg layout (little endian): [int len][version text] [int fileCount]
 *   then per file: [int len][path text] [int offset] [int length];
 *   the data of every file follows the table, `offset` counted from the end of the table.
 */
class WeFiles(private val dir: File) {

    private class Entry(val pkg: File, val offset: Long, val length: Int)

    private val index = HashMap<String, Entry>()

    init {
        dir.listFiles { f -> f.isFile && (f.extension.equals("pkg", true) || f.extension.equals("mpkg", true)) }
            ?.forEach { try { readIndex(it) } catch (_: Throwable) { } }
    }

    private fun readIndex(pkg: File) {
        RandomAccessFile(pkg, "r").use { r ->
            fun i32(): Int {
                val b = ByteArray(4); r.readFully(b)
                return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
            }
            fun str(): String {
                val n = i32()
                require(n in 0..4096) { "bad string" }
                val b = ByteArray(n); r.readFully(b)
                return String(b, Charsets.UTF_8)
            }
            str()                                   // "PKGV00xx"
            val count = i32()
            require(count in 0..200_000) { "bad count" }
            val names = ArrayList<String>(count)
            val offs = IntArray(count); val lens = IntArray(count)
            for (i in 0 until count) { names.add(str()); offs[i] = i32(); lens[i] = i32() }
            val base = r.filePointer
            for (i in 0 until count) index[names[i].lowercase()] = Entry(pkg, base + offs[i], lens[i])
        }
    }

    private fun norm(path: String) = path.replace('\\', '/').trimStart('/')

    /** The same file in the user's shared assets folder. `models/util/` stays with our own compose layers. */
    private fun shared(p: String): File? {
        if (p.startsWith("models/util/") || p.split('/').contains("..")) return null
        val root = WeAssets.dir ?: return null
        return File(root, p).takeIf { it.isFile }
    }

    fun exists(path: String): Boolean {
        val p = norm(path)
        return File(dir, p).isFile || index.containsKey(p.lowercase()) || shared(p) != null
    }

    fun read(path: String): ByteArray? {
        val p = norm(path)
        val loose = File(dir, p)
        if (loose.isFile) return loose.readBytes()
        val e = index[p.lowercase()] ?: return shared(p)?.readBytes()
        RandomAccessFile(e.pkg, "r").use { r ->
            r.seek(e.offset)
            val b = ByteArray(e.length)
            r.readFully(b)
            return b
        }
    }

    fun readText(path: String): String? = read(path)?.toString(Charsets.UTF_8)
}
