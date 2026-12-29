package com.youki.engine.livewallpaper.we

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.youki.engine.crash.CrashReporter
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * Brings a Wallpaper Engine project into the app (copied into the one YoukiEngine folder, one sub-folder per project).
 * Accepts: a project FOLDER, a .ZIP of a project, a single .MPKG (a full project in one file),
 * or a lone .PKG (needs a project.json, which is created from the scene inside).
 *
 * The kind of file is decided by its CONTENT (see [WePackage]), not by its name — a package that was saved
 * as "xxx.mp4" or "xxx.bin" is unpacked just the same.
 */
object WeImporter {

    sealed class Result {
        /** [uri] = what the gallery lists for the new wallpaper (so it can be opened right away). */
        data class Ok(val title: String, val type: String, val uri: String? = null) : Result()
        data class Unsupported(val type: String) : Result()
        object Failed : Result()
    }

    // ── single files (.zip / .mpkg / .pkg) ──────────────────────────────────────────

    /** A file picked with the system picker (content:// uri). */
    fun importFile(context: Context, uri: Uri): Result {
        val name = displayName(context, uri) ?: "wallpaper"
        val tmp = File(context.cacheDir, "import_${System.nanoTime()}.bin")
        return try {
            val copied = context.contentResolver.openInputStream(uri)?.use { i ->
                tmp.outputStream().use { i.copyTo(it) }; true
            } ?: false
            if (!copied) Result.Failed
            else importLocal(context, tmp, name.substringBeforeLast('.'), name.substringAfterLast('.', ""))
        } catch (e: Throwable) {
            CrashReporter.logNonFatal(context, "WeImporter.importFile", e)
            Result.Failed
        } finally { tmp.delete() }
    }

    /** A file that is already on disk (picked earlier, or downloaded by the Workshop). The file itself is not touched. */
    fun importLocal(context: Context, src: File, baseName: String, ext: String = ""): Result {
        var kind = WePackage.sniff(src)
        if (kind == WePackage.Kind.OTHER) {          // content not recognised → fall back to the name
            kind = when (ext.lowercase()) {
                "zip", "youki" -> WePackage.Kind.ZIP
                "pkg", "mpkg" -> WePackage.Kind.PKG
                else -> WePackage.Kind.OTHER
            }
        }
        if (kind == WePackage.Kind.OTHER) return Result.Failed
        val dir = newDir(context, baseName)
        return try {
            val ok = if (kind == WePackage.Kind.ZIP) unzip(src, dir) else extractPackage(src, dir)
            val subs = if (ok && kind == WePackage.Kind.ZIP && !hasContent(dir) && !File(dir, "youki.json").isFile)
                (dir.listFiles { f -> f.isDirectory && hasContent(f) } ?: emptyArray<File>()) else emptyArray<File>()
            if (subs.size >= 2) importMany(context, dir, subs) else finish(context, dir, ok)
        } catch (e: Throwable) {
            CrashReporter.logNonFatal(context, "WeImporter.importLocal($kind)", e)
            dir.deleteRecursively()
            Result.Failed
        }
    }

    /** A downloaded Wallpaper Engine folder (project.json + files): copied into the library as a project. */
    fun importProjectFolder(context: Context, src: File, baseName: String): Result {
        val dir = newDir(context, baseName)
        return try {
            finish(context, dir, src.copyRecursively(dir, overwrite = true))
        } catch (e: Throwable) {
            CrashReporter.logNonFatal(context, "WeImporter.importProjectFolder", e)
            dir.deleteRecursively()
            Result.Failed
        }
    }

    /** Writes every file of a PKGV/PKGM package into [dir]. Returns false when nothing could be read. */
    internal fun extractPackage(pkg: File, dir: File): Boolean {
        RandomAccessFile(pkg, "r").use { r ->
            val total = r.length()
            fun i32(): Int { val b = ByteArray(4); r.readFully(b); return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int }
            fun str(): String { val n = i32(); if (n !in 0..4096) throw IllegalStateException("bad string length $n"); val b = ByteArray(n); r.readFully(b); return String(b, Charsets.UTF_8) }
            val version = str()
            if (!version.uppercase().contains("PKG")) return false
            val count = i32()
            if (count !in 1..200_000) return false
            val names = ArrayList<String>(count); val offs = IntArray(count); val lens = IntArray(count)
            for (i in 0 until count) { names.add(str()); offs[i] = i32(); lens[i] = i32() }
            val base = r.filePointer
            val buf = ByteArray(64 * 1024)
            var written = 0
            for (i in 0 until count) {
                if (offs[i] < 0 || lens[i] < 0 || base + offs[i] + lens[i] > total) continue   // damaged entry: skip it, keep the rest
                val out = safeFile(dir, names[i]) ?: continue
                out.parentFile?.mkdirs()
                r.seek(base + offs[i])
                var left = lens[i]
                out.outputStream().use { o ->
                    while (left > 0) {
                        val n = r.read(buf, 0, minOf(buf.size, left))
                        if (n <= 0) break
                        o.write(buf, 0, n); left -= n
                    }
                }
                written++
            }
            return written > 0
        }
    }

    private fun unzip(file: File, dir: File): Boolean {
        var any = false
        val zf = try { ZipFile(file) } catch (_: Throwable) { ZipFile(file, Charsets.ISO_8859_1) }   // odd file names
        zf.use { z ->
            val entries = z.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory || e.name.startsWith("__MACOSX")) continue
                val out = safeFile(dir, e.name) ?: continue
                out.parentFile?.mkdirs()
                z.getInputStream(e).use { i -> out.outputStream().use { i.copyTo(it) } }
                any = true
            }
        }
        if (any) liftUp(dir)
        return any
    }

    /** One zip with several wallpaper folders: every folder is opened and imported on its own. */
    private fun importMany(context: Context, outer: File, subs: Array<File>): Result {
        var n = 0
        for (s in subs) {
            val nd = newDir(context, s.name)
            s.copyRecursively(nd, overwrite = true)
            if (finish(context, nd, true) is Result.Ok) n++
        }
        outer.deleteRecursively()
        return if (n > 0) Result.Ok(n.toString(), "project", null) else Result.Failed
    }

    private fun hasContent(d: File): Boolean =
        File(d, "project.json").isFile || File(d, "scene.json").isFile ||
            (d.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("pkg", "mpkg") }?.isNotEmpty() == true)

    /** A zip often wraps everything in one folder (sometimes two) → lift it up. */
    private fun liftUp(dir: File) {
        if (File(dir, "youki.json").isFile) return   // a Youki package has its own layout
        var guard = 0
        while (!hasContent(dir) && guard++ < 3) {
            val contentDirs = dir.listFiles { f -> f.isDirectory && hasContent(f) }.orEmpty()
            if (contentDirs.size >= 2) return          // several wallpapers in one zip → importMany handles it
            val inner = contentDirs.firstOrNull()
                ?: dir.listFiles { f -> f.isDirectory && !f.name.startsWith("__") }?.singleOrNull()
                ?: return
            inner.listFiles()?.forEach { it.renameTo(File(dir, it.name)) }
            inner.deleteRecursively()
        }
    }

    // ── folder (SAF tree) ───────────────────────────────────────────────────────────

    fun importTree(context: Context, tree: Uri): Result = try {
        val rootDocId = DocumentsContract.getTreeDocumentId(tree)
        val dir = newDir(context, rootDocId.substringAfterLast('/').substringAfterLast(':'))
        copyTree(context, tree, rootDocId, dir)
        finish(context, dir, true)
    } catch (e: Throwable) {
        CrashReporter.logNonFatal(context, "WeImporter.importTree", e)
        Result.Failed
    }

    private fun copyTree(context: Context, tree: Uri, docId: String, dest: File) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        context.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0); val name = c.getString(1) ?: continue
                val target = safeFile(dest, name) ?: continue
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    target.mkdirs(); copyTree(context, tree, id, target)
                } else {
                    context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                        ?.use { i -> target.outputStream().use { i.copyTo(it) } }
                }
            }
        }
    }

    // ── shared ────────────────────────────────────────────────────────────────────

    private fun finish(context: Context, dir: File, copied: Boolean): Result {
        if (!copied) { dir.deleteRecursively(); return Result.Failed }

        // A Youki package (our own share format): wallpaper + settings + overlays in one file.
        val yk = com.youki.engine.livewallpaper.data.YoukiPackage.read(dir)
        var extra: File? = null
        if (yk != null) {
            extra = com.youki.engine.livewallpaper.data.YoukiPackage.detach(context, dir)
            if (yk.kind != "project") return com.youki.engine.livewallpaper.data.YoukiPackage.importSingle(context, dir, yk, extra)
            com.youki.engine.livewallpaper.data.YoukiPackage.unwrapProject(dir)
        }
        val result = finishProject(context, dir)
        // Restore the settings the package came with (project packages only; video/image returned above).
        if (extra != null) {
            if (result is Result.Ok && result.uri != null) com.youki.engine.livewallpaper.data.YoukiPackage.apply(context, extra, result.uri)
            else extra.deleteRecursively()
        }
        return result
    }

    private fun finishProject(context: Context, dir: File): Result {
        val projectFile = File(dir, "project.json")
        val files = WeFiles(dir)                      // also reads the .pkg / .mpkg files lying in the folder
        if (!projectFile.isFile) {
            // The project.json may still be INSIDE a package (a .mpkg is a whole project in one file).
            val inside = files.read("project.json")
            when {
                inside != null -> projectFile.writeBytes(inside)
                files.exists("scene.json") ->         // a lone .pkg has no project.json: make one so it can be listed
                    projectFile.writeText("{\"file\":\"scene.json\",\"title\":\"${dir.name.replace("\"", "'")}\",\"type\":\"scene\"}")
                else -> { dir.deleteRecursively(); return Result.Failed }
            }
        }
        val p = WeProject.read(dir) ?: run { dir.deleteRecursively(); return Result.Failed }

        // The gallery card picture may be packed too → put it next to the project.
        listOfNotNull(p.preview, "preview.jpg", "preview.png", "preview.gif").distinct().forEach { n ->
            try { if (!File(dir, n).isFile) files.read(n)?.let { b -> safeFile(dir, n)?.let { it.parentFile?.mkdirs(); it.writeBytes(b) } } }
            catch (_: Throwable) { }
        }

        // Some projects leave "type" out: guess it from the main file.
        val type = p.type.ifBlank {
            when (p.file.substringAfterLast('.', "").lowercase()) {
                "json" -> "scene"
                "html", "htm" -> "web"
                "mp4", "webm", "mkv", "mov" -> "video"
                else -> ""
            }
        }
        return when (type) {
            "scene", "web" -> Result.Ok(p.title, type, Uri.fromFile(File(dir, "project.json")).toString())
            "video" -> {                                   // just a video: hand the file over as a normal video
                val v = File(dir, p.file)
                if (v.isFile) {
                    // Name it after the wallpaper's title (not "videoplayback (2) (1).mp4") and never overwrite another file.
                    val folder = com.youki.engine.livewallpaper.data.VideoFileStore.folder(context)
                    val nice = p.title.replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1F]"), "_").trim().take(80).ifBlank { v.nameWithoutExtension }
                    val vext = v.extension.ifBlank { "mp4" }
                    var target = File(folder, "$nice.$vext")
                    var n = 1
                    while (target.exists()) target = File(folder, "${nice}_${n++}.$vext")
                    v.copyTo(target)
                    val newUri = com.youki.engine.livewallpaper.data.VideoFile.fromFile(target).uri
                    // The project's own preview (often an animated GIF) is kept in the data folder → the gallery shows it moving.
                    listOfNotNull(p.preview, "preview.gif", "preview.jpg", "preview.png").distinct()
                        .map { File(dir, it) }.firstOrNull { it.isFile }
                        ?.let { com.youki.engine.livewallpaper.data.WallpaperData.savePreview(context, newUri, it) }
                    // Nothing that came with it is thrown away: the whole folder (+ the inside of its .pkg files) is kept and read.
                    WeOriginal.keep(context, dir, p, newUri)
                    dir.deleteRecursively()
                    Result.Ok(p.title, "video", newUri)
                } else { dir.deleteRecursively(); Result.Failed }
            }
            else -> { dir.deleteRecursively(); Result.Unsupported(type) }
        }
    }

    private fun newDir(context: Context, rawName: String): File {
        val base = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60).ifBlank { "wallpaper" }
        var dir = File(WeStore.root(context), base)
        var n = 2
        while (dir.exists()) dir = File(WeStore.root(context), "${base}_${n++}")
        dir.mkdirs()
        return dir
    }

    /** Refuses paths that would escape the target folder. */
    private fun safeFile(dir: File, rel: String): File? {
        val f = File(dir, rel.replace('\\', '/').trimStart('/'))
        return if (f.canonicalPath.startsWith(dir.canonicalPath + File.separator)) f else null
    }

    private fun displayName(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
}
