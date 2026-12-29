package com.youki.engine.livewallpaper.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.youki.engine.utils.YoukiStorage
import java.io.File

/**
 * VideoFileStore — everything lives in ONE folder: Download/YoukiEngine/  (see [YoukiStorage]).
 *
 *   • videos / photos / GIFs: picked from the picker (always COPIED in), imported, or downloaded
 *     from the Workshop — all mixed together in that one folder.
 *   • Wallpaper Engine scenes / web pages: one sub-folder each, listed by [WeStore].
 *
 * Old layouts (YoukiEngine_Wallpapers/, YoukiEngine/Wallpapers/, filesDir/we/) are moved into the
 * new folder automatically the first time the gallery loads, and the saved wallpaper settings are
 * re-pointed, so nothing is lost.
 *
 * Videos "linked" by an older version (read in place from DCIM etc.) still work, but the list of
 * them is NEVER rewritten automatically any more — that auto-cleanup was what made imported
 * files vanish after the app was closed (a moment without storage access = list wiped).
 */
object VideoFileStore {

    /** Strips characters unsafe for filesystem filenames and caps the length. */
    private fun sanitizeVideoFilename(name: String): String {
        val cleaned = name.trim().replace(Regex("""[/\\:*?"<>|\x00-\x1F]"""), "_")
        return cleaned.take(200).ifBlank { "video_${System.currentTimeMillis()}" }
    }

    /** The one folder. */
    fun folder(context: Context): File = YoukiStorage.root(context)

    private val videoExts = setOf("mp4", "mkv", "webm", "3gp", "mov", "m4v") +
        com.youki.engine.livewallpaper.gl.ImageSource.EXTENSIONS      // photos / GIFs are wallpapers too

    /** Every video / photo / GIF in the one folder (+ old linked files), newest first, then WE projects. */
    fun listVideos(context: Context): List<VideoFile> {
        migrateLegacy(context)

        val inFolder = YoukiStorage.allRoots(context)
            .flatMap { root ->
                root.takeIf { it.isDirectory }
                    ?.listFiles { f -> f.isFile && !f.name.startsWith(".") &&
                        (f.extension.lowercase() in videoExts ||
                         f.extension.lowercase() in com.youki.engine.livewallpaper.we.WePackage.PACKAGE_EXTS) }   // packages are unpacked when tapped
                    ?.toList() ?: emptyList()
            }

        // Old "linked" files: shown while they exist, but never forgotten automatically.
        val linked = readLinked(context).map { File(it) }.filter { it.isFile }

        val videos = (inFolder + linked)
            .distinctBy { it.absolutePath }
            .sortedByDescending { it.lastModified() }
            .map { VideoFile.fromFile(it) }
        // Imported Wallpaper Engine scenes / web pages appear in the same grid.
        return com.youki.engine.livewallpaper.we.WeStore.list(context) + videos
    }

    // ── Move old layouts into the one folder ────────────────────────────────
    private val migrateLock = Any()

    private fun legacyFolders(): List<File> {
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return listOf(File(dl, "YoukiEngine_Wallpapers"), File(dl, "YoukiEngine/Wallpapers"))
    }

    fun migrateLegacy(context: Context) = synchronized(migrateLock) {
        try {
            val root = YoukiStorage.root(context)
            // 1) loose files from the two old folders
            for (old in legacyFolders()) {
                if (old.absolutePath == root.absolutePath) continue
                old.listFiles()?.forEach { f ->
                    if (f.isFile && !f.name.endsWith(".part")) moveFileInto(context, f, root)
                }
                old.listFiles()?.let { if (it.isEmpty()) old.delete() }
            }
            // 2) Wallpaper Engine projects that used to be private (filesDir/we/<id>)
            val oldWe = File(context.filesDir, "we")
            oldWe.listFiles { f -> f.isDirectory }?.forEach { dir -> moveDirInto(context, dir, root) }
            oldWe.listFiles()?.let { if (it.isEmpty()) oldWe.delete() }
        } catch (e: Throwable) {
            com.youki.engine.crash.CrashReporter.logNonFatal(context, "VideoFileStore.migrateLegacy", e)
        }
    }

    /** Copies (or renames) [src] into [root]; the original is removed ONLY after a verified copy. */
    private fun moveFileInto(context: Context, src: File, root: File) {
        try {
            val dest = uniqueFile(root, src.name)
            if (!src.renameTo(dest)) {
                val tmp = File(root, dest.name + ".part")
                src.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                if (tmp.length() != src.length() || !tmp.renameTo(dest)) { tmp.delete(); return }
                src.delete()
            }
            repointUri(context, Uri.fromFile(src).toString(), Uri.fromFile(dest).toString())
        } catch (_: Throwable) { /* leave the original where it is */ }
    }

    private fun moveDirInto(context: Context, src: File, root: File) {
        try {
            var dest = File(root, src.name)
            var n = 2
            while (dest.exists()) dest = File(root, "${src.name}_${n++}")
            if (!src.renameTo(dest)) {
                if (!src.copyRecursively(dest, overwrite = false) ||
                    dest.walkTopDown().filter { it.isFile }.sumOf { it.length() } !=
                    src.walkTopDown().filter { it.isFile }.sumOf { it.length() }) {
                    dest.deleteRecursively(); return
                }
                src.deleteRecursively()
            }
            repointUri(context,
                Uri.fromFile(File(src, "project.json")).toString(),
                Uri.fromFile(File(dest, "project.json")).toString())
        } catch (_: Throwable) { }
    }

    /** The saved settings / slots point at the old location: re-point them at the new one. */
    private fun repointUri(context: Context, old: String, new: String) {
        if (old == new) return
        val d = com.youki.engine.livewallpaper.data.YoukiWallpaperDatabase.get(context).writableDatabase
        with(com.youki.engine.livewallpaper.data.YoukiWallpaperDatabase) {
            d.execSQL("UPDATE OR REPLACE $TABLE SET $COL_VIDEO_URI = ? WHERE $COL_VIDEO_URI = ?", arrayOf(new, old))
            d.execSQL("UPDATE OR REPLACE $TABLE_SLOTS SET $COL_SLOT_URI = ? WHERE $COL_SLOT_URI = ?", arrayOf(new, old))
        }
    }

    // ── Linked (external) videos ────────────────────────────────────────────
    private const val PREFS = "youki_engine_prefs"
    private const val KEY_LINKED = "linked_videos"

    private fun readLinked(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_LINKED, emptySet()) ?: emptySet()

    private fun writeLinked(context: Context, paths: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_LINKED, HashSet(paths)).apply()
    }

    private fun isLinked(context: Context, path: String) = path in readLinked(context)

    /**
     * Brings a picked video / photo / GIF into the one folder (always copied — so it never depends
     * on a file somewhere else). Returns null on failure (e.g. no storage permission at all).
     */
    fun importVideo(context: Context, sourceUri: Uri, suggestedName: String?): VideoFile? {
        return try {
            val resolver: ContentResolver = context.contentResolver
            val baseName = (suggestedName?.takeIf { it.isNotBlank() }
                ?: "video_${System.currentTimeMillis()}")
                .let { sanitizeVideoFilename(it) }

            // FIX: the gallery only lists files with a video extension. The old code saved the
            // copy under the display name WITHOUT ".mp4", so the copy succeeded but the file
            // never showed up. Always make sure the saved name ends with a real video extension.
            val dest = uniqueFile(folder(context), withVideoExtension(resolver, sourceUri, baseName))

            // Write to "<name>.part" first and rename at the end, so a half-copied file
            // (cancelled / out of space) is never picked up as a wallpaper.
            val tmp = File(dest.parentFile, dest.name + ".part")
            try {
                resolver.openInputStream(sourceUri)?.use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                } ?: return null
                if (!tmp.renameTo(dest)) return null
            } finally {
                if (tmp.exists()) tmp.delete()
            }

            VideoFile.fromFile(dest)
        } catch (e: Exception) {
            null
        }
    }

    /** Keeps the name if it already has a video extension; otherwise derives it from the MIME type (default mp4). */
    private fun withVideoExtension(resolver: ContentResolver, uri: Uri, name: String): String {
        if (name.substringAfterLast('.', "").lowercase() in videoExts) return name
        val fromMime = resolver.getType(uri)
            ?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?.lowercase()
        val ext = if (fromMime != null && fromMime in videoExts) fromMime else "mp4"
        return "$name.$ext"
    }

    /** Never overwrite an existing wallpaper: "name.mp4" → "name_1.mp4" → "name_2.mp4" … */
    private fun uniqueFile(dir: File, fileName: String): File {
        var f = File(dir, fileName)
        if (!f.exists()) return f
        val base = fileName.substringBeforeLast('.')
        val ext = fileName.substringAfterLast('.', "")
        var n = 1
        while (f.exists()) { f = File(dir, "${base}_$n.$ext"); n++ }
        return f
    }

    /**
     * Adds a video that already exists on disk (without copying) — used
     * when the user picks a file from within the app's own folders via InternalFilePicker.
     */
    fun addExistingFile(file: File, displayName: String): VideoFile? {
        return try {
            if (!file.exists() || !file.isFile) return null
            VideoFile.fromFile(file)
        } catch (e: Exception) {
            null
        }
    }

    /** Linked videos are only forgotten (the original file stays); everything else is deleted. */
    fun delete(context: Context, videoUri: String): Boolean {
        if (com.youki.engine.livewallpaper.we.WeSupport.isProject(videoUri))
            return com.youki.engine.livewallpaper.we.WeStore.delete(videoUri)
        return try {
            val path = Uri.parse(videoUri).path ?: return false
            if (isLinked(context, path)) {
                writeLinked(context, readLinked(context) - path)
                true
            } else {
                File(path).delete()
            }
        } catch (e: Exception) {
            false
        }
    }
}
