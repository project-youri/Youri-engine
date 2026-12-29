package com.youki.engine.livewallpaper.data

import android.content.Context
import android.net.Uri
import com.youki.engine.livewallpaper.we.WeImporter
import com.youki.engine.livewallpaper.we.WeSupport
import com.youki.engine.utils.YoukiStorage
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A Youki package (".youki" — really a ZIP) carries a wallpaper together with everything the user did to it:
 *
 *   youki.json            {"format":1,"kind":"video|image|project","title":…,"file":…}
 *   wallpaper/…           the video / image file, or the whole Wallpaper Engine project folder
 *   data/settings.json    all the editor settings        data/info.json   data/preview.*
 *   overlays/…            the pictures / GIFs placed on top of the wallpaper
 *
 * Open it on another phone (the "+" button, or tap it in the gallery) and the wallpaper comes back exactly as it was.
 */
object YoukiPackage {

    const val EXT = "youki"
    private const val MANIFEST = "youki.json"

    private fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().take(80).ifBlank { "wallpaper" }

    private fun shareDir(context: Context) = File(context.cacheDir, "share").also { it.mkdirs() }

    // ── share: the original ──────────────────────────────────────────────────────

    /** The original wallpaper: the file itself; a Wallpaper Engine project is zipped as a normal .zip. */
    fun exportOriginal(context: Context, uri: String, title: String): File? {
        val path = Uri.parse(uri).path ?: return null
        val f = File(path)
        if (!WeSupport.isProject(uri)) return f.takeIf { it.isFile }
        val dir = f.parentFile ?: return null
        val out = File(shareDir(context), "${clean(title)}.zip").also { it.delete() }
        ZipOutputStream(out.outputStream().buffered()).use { z -> addTree(z, dir, "") }
        return out
    }

    // ── share: a Youki package ──────────────────────────────────────────────────────

    fun export(context: Context, uri: String, title: String): File? {
        val path = Uri.parse(uri).path ?: return null
        val f = File(path)
        if (!f.isFile) return null
        val isProject = WeSupport.isProject(uri)
        val kind = when {
            isProject -> "project"
            com.youki.engine.livewallpaper.gl.ImageSource.isImageName(f.name) -> "image"
            else -> "video"
        }
        val cfg = runBlocking { WallpaperConfigRepository.get(context).get(uri) }
        WallpaperData.mirror(context, cfg)                         // make sure the data folder is current
        val data = WallpaperData.dirFor(context, uri)

        val out = File(shareDir(context), "${clean(title)}.$EXT").also { it.delete() }
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry(MANIFEST))
            z.write(JSONObject().put("format", 1).put("kind", kind).put("title", title)
                .put("file", if (isProject) "" else f.name).put("app", "YouriEngine").toString(2).toByteArray())
            z.closeEntry()

            if (isProject) addTree(z, f.parentFile!!, "wallpaper/") else addFile(z, f, "wallpaper/${f.name}")

            data?.let { addTree(z, it, "data/") }          // settings.json, info.json, preview, original/ …

            cfg.extras.overlays.filter { it.type == OverlayItem.MEDIA && it.src.isNotBlank() }.forEach { o ->
                File(o.src).takeIf { it.isFile }?.let { addFile(z, it, "overlays/${it.name}") }
            }
        }
        return out
    }

    private fun addFile(z: ZipOutputStream, f: File, name: String) {
        z.putNextEntry(ZipEntry(name))
        f.inputStream().use { it.copyTo(z) }
        z.closeEntry()
    }

    private fun addTree(z: ZipOutputStream, dir: File, prefix: String) {
        dir.walkTopDown().filter { it.isFile }.forEach { addFile(z, it, prefix + it.relativeTo(dir).path.replace('\\', '/')) }
    }

    // ── import (called by WeImporter when an unpacked zip contains youki.json) ───────────

    class Meta(val kind: String, val title: String, val file: String)

    fun read(dir: File): Meta? = try {
        val m = File(dir, MANIFEST)
        if (!m.isFile) null else JSONObject(m.readText()).let { Meta(it.optString("kind"), it.optString("title"), it.optString("file")) }
    } catch (_: Throwable) { null }

    /** Moves data/ + overlays/ out of the way (so they don't pollute the project) and removes the manifest. */
    fun detach(context: Context, dir: File): File {
        val tmp = File(context.cacheDir, "ykimp_${System.nanoTime()}").also { it.mkdirs() }
        File(dir, "data").takeIf { it.isDirectory }?.copyRecursively(File(tmp, "data"), overwrite = true)
        File(dir, "overlays").takeIf { it.isDirectory }?.copyRecursively(File(tmp, "overlays"), overwrite = true)
        File(dir, "data").deleteRecursively(); File(dir, "overlays").deleteRecursively(); File(dir, MANIFEST).delete()
        return tmp
    }

    /** A project package: the project files live in wallpaper/ → bring them to the top. */
    fun unwrapProject(dir: File) {
        val w = File(dir, "wallpaper")
        if (!w.isDirectory) return
        w.listFiles()?.forEach { it.renameTo(File(dir, it.name)) }
        w.deleteRecursively()
    }

    /** A video / image package: copy the file into the YoukiEngine folder, restore its settings. */
    fun importSingle(context: Context, dir: File, meta: Meta, extra: File): WeImporter.Result {
        val src = File(dir, "wallpaper").listFiles()?.firstOrNull { it.isFile } ?: run { dir.deleteRecursively(); extra.deleteRecursively(); return WeImporter.Result.Failed }
        val folder = com.youki.engine.livewallpaper.data.VideoFileStore.folder(context)
        val base = clean(meta.title.ifBlank { src.nameWithoutExtension })
        val ext = src.extension.ifBlank { "mp4" }
        var target = File(folder, "$base.$ext"); var n = 1
        while (target.exists()) target = File(folder, "${base}_${n++}.$ext")
        src.copyTo(target)
        val newUri = VideoFile.fromFile(target).uri
        apply(context, extra, newUri)
        dir.deleteRecursively()
        return WeImporter.Result.Ok(meta.title.ifBlank { base }, meta.kind, newUri)
    }

    /** Restores settings + preview + overlay pictures for the wallpaper that now lives at [newUri]. */
    fun apply(context: Context, extra: File, newUri: String) {
        try {
            val s = File(extra, "data/${WallpaperData.SETTINGS}")
            if (s.isFile) {
                var cfg = WallpaperData.configFromJson(JSONObject(s.readText()), newUri)
                val overlays = cfg.extras.overlays.map { o ->
                    val srcFile = File(extra, "overlays/${File(o.src).name}")
                    if (o.type == OverlayItem.MEDIA && srcFile.isFile) {
                        val od = YoukiStorage.overlays(context)
                        var dest = File(od, srcFile.name); var k = 1
                        while (dest.exists()) dest = File(od, "${srcFile.nameWithoutExtension}_${k++}.${srcFile.extension}")
                        srcFile.copyTo(dest)
                        o.copy(src = dest.absolutePath)
                    } else o
                }
                cfg = cfg.copy(extras = cfg.extras.copy(overlays = overlays), createdAt = System.currentTimeMillis())
                runBlocking { WallpaperConfigDao(context).upsert(cfg) }
                WallpaperData.mirror(context, cfg)
            }
            val dataIn = File(extra, "data")
            dataIn.listFiles { f -> f.name.startsWith("preview.") }?.firstOrNull()
                ?.let { WallpaperData.savePreview(context, newUri, it) }
            // what came with the original wallpaper (project.json, .pkg contents …) travels along too
            File(dataIn, "original").takeIf { it.isDirectory }?.let { o ->
                WallpaperData.dirFor(context, newUri, create = true)?.let { d -> o.copyRecursively(File(d, "original"), overwrite = true) }
            }
            File(dataIn, WallpaperData.INFO).takeIf { it.isFile }?.let { i ->
                WallpaperData.dirFor(context, newUri, create = true)?.let { d -> i.copyTo(File(d, WallpaperData.INFO), overwrite = true) }
            }
        } finally { extra.deleteRecursively() }
    }
}
