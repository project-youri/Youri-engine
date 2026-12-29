package com.youki.engine.livewallpaper.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.youki.engine.crash.CrashReporter
import com.youki.engine.livewallpaper.we.WeSupport
import com.youki.engine.utils.YoukiStorage
import org.json.JSONObject
import java.io.File

/**
 * The "Data" folder, inside the YoukiEngine folder.
 * One sub-folder per wallpaper:
 *
 *   Data/<wallpaper name>/settings.json   every setting of the wallpaper (mirror of the database row)
 *                             info.json       title, type, size, resolution, duration, fingerprint, source …
 *                             preview.gif|jpg|png   the picture that came with the wallpaper (a GIF stays animated)
 *
 * The database stays the master copy that the engine reads. This folder is a readable, portable copy:
 * it survives a reinstall / a new phone, and it is what a Youki package carries. When a wallpaper shows up
 * without settings in the database, they are restored from here ([restoreMissing]).
 */
object WallpaperData {

    const val DIR_NAME = "Data"
    private const val OLD_DIR_NAME = "البيانات"      // the first versions used this name → renamed to "Data" once
    const val SETTINGS = "settings.json"
    const val INFO = "info.json"
    private val PREVIEW_EXTS = listOf("gif", "webp", "png", "jpg", "jpeg")

    private fun clean(s: String) =
        s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().take(100)

    /** The folder name for a wallpaper uri: file name without extension (a project: its folder's name). */
    fun keyFor(uri: String): String? {
        val path = Uri.parse(uri).path ?: return null
        val f = File(path)
        val raw = if (WeSupport.isProject(uri)) f.parentFile?.name else f.nameWithoutExtension
        return raw?.let { clean(it) }?.ifBlank { null }
    }

    @Volatile private var migrated = false

    private fun migrateOldName(context: Context) {
        if (migrated) return
        migrated = true
        try {
            YoukiStorage.allRoots(context).forEach { r ->
                val old = File(r, OLD_DIR_NAME); val now = File(r, DIR_NAME)
                if (!old.isDirectory) return@forEach
                if (!now.exists()) { old.renameTo(now) }
                else {   // both exist: move the old content in, then remove the old folder
                    old.listFiles()?.forEach { f -> if (!File(now, f.name).exists()) f.renameTo(File(now, f.name)) }
                    old.deleteRecursively()
                }
            }
        } catch (_: Throwable) { }
    }

    fun dirFor(context: Context, uri: String, create: Boolean = false): File? {
        migrateOldName(context)
        val key = keyFor(uri) ?: return null
        if (!create) {
            // look in every storage root (the data may have been written when another root was in use)
            YoukiStorage.allRoots(context).forEach { r -> File(File(r, DIR_NAME), key).let { if (it.isDirectory) return it } }
            return null
        }
        return File(File(YoukiStorage.root(context), DIR_NAME), key).also { it.mkdirs() }
    }

    fun delete(context: Context, uri: String) {
        try { dirFor(context, uri)?.deleteRecursively() } catch (_: Throwable) { }
    }

    // ── preview ──────────────────────────────────────────────────────────────────

    fun previewFor(context: Context, uri: String): File? {
        val d = dirFor(context, uri) ?: return null
        PREVIEW_EXTS.forEach { e -> File(d, "preview.$e").let { if (it.isFile) return it } }
        return null
    }

    fun savePreview(context: Context, uri: String, src: File) {
        try {
            if (!src.isFile) return
            val d = dirFor(context, uri, create = true) ?: return
            val ext = src.extension.lowercase().takeIf { it in PREVIEW_EXTS } ?: "jpg"
            PREVIEW_EXTS.forEach { File(d, "preview.$it").delete() }
            src.copyTo(File(d, "preview.$ext"), overwrite = true)
        } catch (e: Throwable) { CrashReporter.logNonFatal(context, "WallpaperData.savePreview", e) }
    }

    // ── settings ─────────────────────────────────────────────────────────────────

    /** Called after every settings save. Best effort: never throws. */
    fun mirror(context: Context, c: WallpaperConfig) {
        try {
            val d = dirFor(context, c.videoUri, create = true) ?: return
            val tmp = File(d, "$SETTINGS.tmp")
            tmp.writeText(configToJson(c).toString(2))
            tmp.renameTo(File(d, SETTINGS)).also { if (!it) { File(d, SETTINGS).writeText(tmp.readText()); tmp.delete() } }
            if (!File(d, INFO).isFile) writeInfo(context, c.videoUri, d)
        } catch (e: Throwable) { CrashReporter.logNonFatal(context, "WallpaperData.mirror", e) }
    }

    fun readSettings(context: Context, uri: String): WallpaperConfig? = try {
        val f = File(dirFor(context, uri) ?: return null, SETTINGS)
        if (f.isFile) configFromJson(JSONObject(f.readText()), uri) else null
    } catch (_: Throwable) { null }

    // ── info ─────────────────────────────────────────────────────────────────────

    fun writeInfo(context: Context, uri: String, dir: File) {
        val o = JSONObject()
        try {
            val path = Uri.parse(uri).path ?: return
            val f = File(path)
            o.put("format", 1)
            o.put("createdAt", System.currentTimeMillis())
            if (WeSupport.isProject(uri)) {
                val pd = f.parentFile
                o.put("kind", "project")
                o.put("folder", pd?.name ?: "")
                val raw = try { JSONObject(f.readText()) } catch (_: Throwable) { JSONObject() }
                listOf("title", "type", "description", "tags", "version", "file", "workshopid", "contentrating")
                    .forEach { k -> if (raw.has(k)) o.put(k, raw.get(k)) }
                o.put("sizeBytes", pd?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L)
            } else {
                o.put("kind", if (com.youki.engine.livewallpaper.gl.ImageSource.isImageName(f.name)) "image" else "video")
                o.put("fileName", f.name)
                o.put("sizeBytes", f.length())
                o.put("fingerprint", fingerprint(f))
                if (!com.youki.engine.livewallpaper.gl.ImageSource.isImageName(f.name)) {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(f.absolutePath)
                        fun m(k: Int) = r.extractMetadata(k)
                        m(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.let { o.put("width", it) }
                        m(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.let { o.put("height", it) }
                        m(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { o.put("durationMs", it) }
                        m(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.let { o.put("bitrate", it) }
                        m(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.let { o.put("mime", it) }
                        m(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)?.let { o.put("hasAudio", it == "yes") }
                        m(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()?.let { o.put("fps", it.toDouble()) }
                    } catch (_: Throwable) { } finally { try { r.release() } catch (_: Throwable) { } }
                }
            }
            File(dir, INFO).writeText(o.toString(2))
        } catch (e: Throwable) { CrashReporter.logNonFatal(context, "WallpaperData.writeInfo", e) }
    }

    /** Cheap identity of a big file: size + the first and last 64 KB (FNV-1a). Same wallpaper → same value. */
    private fun fingerprint(f: File): String {
        var h = -0x340d631b7bdddcdbL   // FNV offset basis
        fun feed(b: ByteArray, n: Int) { for (i in 0 until n) { h = h xor (b[i].toLong() and 0xff); h *= 0x100000001b3L } }
        java.io.RandomAccessFile(f, "r").use { r ->
            val len = r.length(); val buf = ByteArray(64 * 1024)
            feed(len.toString().toByteArray(), len.toString().length)
            r.seek(0); feed(buf, r.read(buf).coerceAtLeast(0))
            if (len > buf.size) { r.seek(len - buf.size); feed(buf, r.read(buf).coerceAtLeast(0)) }
        }
        return java.lang.Long.toHexString(h)
    }

    // ── WallpaperConfig ⇄ JSON (every field, readable names) ──────────────────────────

    fun configToJson(c: WallpaperConfig): JSONObject = JSONObject().apply {
        fun d(v: Float) = v.toDouble()
        put("format", 1)
        put("scaleMode", c.scaleMode)
        put("portrait", JSONObject().apply {
            put("freeScaleX", d(c.freeScaleX)); put("freeScaleY", d(c.freeScaleY))
            put("translateX", d(c.translateX)); put("translateY", d(c.translateY))
            put("rotationDeg", d(c.rotationDeg)); put("flipH", c.flipHorizontal); put("flipV", c.flipVertical)
            put("speed", d(c.playbackSpeed)); put("muted", c.muted); put("pitch", d(c.audioPitch))
        })
        put("landscape", JSONObject().apply {
            put("freeScaleX", d(c.freeScaleXLandscape)); put("freeScaleY", d(c.freeScaleYLandscape))
            put("translateX", d(c.translateXLandscape)); put("translateY", d(c.translateYLandscape))
            put("rotationDeg", d(c.rotationDegLandscape)); put("flipH", c.flipHorizontalLandscape); put("flipV", c.flipVerticalLandscape)
            put("speed", d(c.playbackSpeedLandscape)); put("muted", c.mutedLandscape); put("pitch", d(c.audioPitchLandscape))
        })
        put("backgroundColor", c.backgroundColor)
        put("colorCorrectionEnabled", c.colorCorrectionEnabled)
        put("brightness", d(c.brightness)); put("contrast", d(c.contrast)); put("saturation", d(c.saturation))
        put("maxFps", c.maxFps)
        put("visualizer", JSONObject(VisualizerSettings.pairToJson(c.visualizer, c.visualizerLandscape)))
        put("extras", JSONObject(c.extras.toJson()))
    }

    fun configFromJson(o: JSONObject, uri: String): WallpaperConfig {
        val d = WallpaperConfig.default(uri)
        val p = o.optJSONObject("portrait") ?: JSONObject()
        val l = o.optJSONObject("landscape") ?: JSONObject()
        fun f(j: JSONObject, k: String, def: Float) = j.optDouble(k, def.toDouble()).toFloat()
        val viz = VisualizerSettings.pairFromJson(o.optJSONObject("visualizer")?.toString())
        return d.copy(
            scaleMode = o.optString("scaleMode", d.scaleMode),
            freeScaleX = f(p, "freeScaleX", d.freeScaleX), freeScaleY = f(p, "freeScaleY", d.freeScaleY),
            translateX = f(p, "translateX", d.translateX), translateY = f(p, "translateY", d.translateY),
            rotationDeg = f(p, "rotationDeg", d.rotationDeg),
            flipHorizontal = p.optBoolean("flipH", d.flipHorizontal), flipVertical = p.optBoolean("flipV", d.flipVertical),
            playbackSpeed = f(p, "speed", d.playbackSpeed), muted = p.optBoolean("muted", d.muted), audioPitch = f(p, "pitch", d.audioPitch),
            freeScaleXLandscape = f(l, "freeScaleX", d.freeScaleXLandscape), freeScaleYLandscape = f(l, "freeScaleY", d.freeScaleYLandscape),
            translateXLandscape = f(l, "translateX", d.translateXLandscape), translateYLandscape = f(l, "translateY", d.translateYLandscape),
            rotationDegLandscape = f(l, "rotationDeg", d.rotationDegLandscape),
            flipHorizontalLandscape = l.optBoolean("flipH", d.flipHorizontalLandscape),
            flipVerticalLandscape = l.optBoolean("flipV", d.flipVerticalLandscape),
            playbackSpeedLandscape = f(l, "speed", d.playbackSpeedLandscape),
            mutedLandscape = l.optBoolean("muted", d.mutedLandscape), audioPitchLandscape = f(l, "pitch", d.audioPitchLandscape),
            backgroundColor = o.optString("backgroundColor", d.backgroundColor),
            colorCorrectionEnabled = o.optBoolean("colorCorrectionEnabled", d.colorCorrectionEnabled),
            brightness = f(o, "brightness", d.brightness), contrast = f(o, "contrast", d.contrast), saturation = f(o, "saturation", d.saturation),
            maxFps = o.optInt("maxFps", d.maxFps),
            visualizer = viz.first, visualizerLandscape = viz.second,
            extras = Extras.fromJson(o.optJSONObject("extras")?.toString()),
            isActive = false
        )
    }
}
