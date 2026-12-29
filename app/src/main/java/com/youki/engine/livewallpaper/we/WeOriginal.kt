package com.youki.engine.livewallpaper.we

import android.content.Context
import com.youki.engine.crash.CrashReporter
import com.youki.engine.livewallpaper.data.WallpaperConfig
import com.youki.engine.livewallpaper.data.WallpaperConfigDao
import com.youki.engine.livewallpaper.data.WallpaperData
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * When a Wallpaper Engine project is only a VIDEO, the video becomes a normal wallpaper — but nothing else that
 * came in the zip is thrown away any more. The whole folder is opened and read:
 *
 *   Data/<name>/original/            every file that came with it (project.json, .pkg, preview, pdf, source.url …)
 *   Data/<name>/original/unpacked/   the inside of every .pkg / .mpkg (a .pkg alone is incomplete — its partners are here)
 *   Data/<name>/info.json  →  "original": title, description, tags, rating, properties, source link, file list …
 *
 * and the settings the author put in (brightness / contrast / saturation / speed / mute / background colour)
 * become the wallpaper's starting settings in the editor — if the user has none yet.
 */
object WeOriginal {

    fun keep(context: Context, dir: File, p: WeProject, newUri: String) {
        try {
            val d = WallpaperData.dirFor(context, newUri, create = true) ?: return
            val dest = File(d, "original").also { it.deleteRecursively(); it.mkdirs() }
            val videoRel = p.file.replace('\\', '/')

            // 1) keep every file (the video itself is already the wallpaper → not copied twice)
            val names = JSONArray()
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(dir).path.replace('\\', '/')
                names.put(rel)
                if (rel == videoRel) return@forEach
                val out = File(dest, rel); out.parentFile?.mkdirs(); f.copyTo(out, overwrite = true)
            }

            // 2) open the packages
            val unpacked = File(dest, "unpacked")
            dest.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("pkg", "mpkg") }?.forEach { pk ->
                try { WeImporter.extractPackage(pk, File(unpacked, pk.nameWithoutExtension).also { it.mkdirs() }) } catch (_: Throwable) { }
            }
            val unpackedNames = JSONArray()
            if (unpacked.isDirectory) unpacked.walkTopDown().filter { it.isFile }.forEach { unpackedNames.put(it.relativeTo(unpacked).path.replace('\\', '/')) }

            // 3) read everything
            val raw = try { JSONObject(File(dir, "project.json").readText()) } catch (_: Throwable) { JSONObject() }
            val orig = JSONObject()
            listOf("title", "description", "tags", "contentrating", "ratingsex", "ratingviolence", "version", "workshopid", "visibility", "type")
                .forEach { if (raw.has(it)) orig.put(it, raw.get(it)) }
            val props = JSONObject()
            for (k in p.userProperties.keys()) props.put(k, p.userProperties.optJSONObject(k)?.opt("value"))
            orig.put("properties", props)
            File(dir, "source.url").takeIf { it.isFile }?.readLines()
                ?.firstOrNull { it.startsWith("URL=", ignoreCase = true) }?.let { orig.put("sourceUrl", it.substring(4).trim()) }
            val sceneFile = (listOf(File(dir, "scene.json")) + (if (unpacked.isDirectory) unpacked.walkTopDown().filter { it.name == "scene.json" }.toList() else emptyList()))
                .firstOrNull { it.isFile }
            val general = try { sceneFile?.let { JSONObject(it.readText()).optJSONObject("general") } } catch (_: Throwable) { null }
            if (general != null) orig.put("sceneGeneral", general)
            orig.put("files", names)
            if (unpackedNames.length() > 0) orig.put("packageFiles", unpackedNames)

            val infoFile = File(d, WallpaperData.INFO)
            if (!infoFile.isFile) WallpaperData.writeInfo(context, newUri, d)
            val info = try { JSONObject(infoFile.readText()) } catch (_: Throwable) { JSONObject() }
            info.put("original", orig)
            infoFile.writeText(info.toString(2))

            // 4) the author's settings → the wallpaper's starting settings (never over the user's own)
            val dao = WallpaperConfigDao(context)
            if (runBlocking { dao.get(newUri) } == null) {
                val (cfg, changed) = mapSettings(WallpaperConfig.default(newUri), props, general)
                if (changed) { runBlocking { dao.upsert(cfg) }; WallpaperData.mirror(context, cfg) }
            }
        } catch (e: Throwable) { CrashReporter.logNonFatal(context, "WeOriginal.keep", e) }
    }

    /** Only settings we can recognise by name are mapped; everything else stays readable in info.json. */
    private fun mapSettings(base: WallpaperConfig, props: JSONObject, general: JSONObject?): Pair<WallpaperConfig, Boolean> {
        var c = base
        var changed = false
        fun num(v: Any?): Double? = when (v) { is Number -> v.toDouble(); is String -> v.toDoubleOrNull(); else -> null }
        fun bool(v: Any?): Boolean? = when (v) { is Boolean -> v; is Number -> v.toInt() != 0; is String -> v.equals("true", true); else -> null }
        fun color(v: Any?): String? {
            val parts = (v as? String)?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toDoubleOrNull() } ?: return null
            if (parts.size < 3) return null
            val rgb = parts.take(3).map { (it.coerceIn(0.0, 1.0) * 255).toInt() }
            return String.format("#FF%02X%02X%02X", rgb[0], rgb[1], rgb[2])
        }
        for (k in props.keys()) {
            val key = k.lowercase(); val v = props.opt(k)
            when {
                key.contains("brightness") -> num(v)?.let { c = c.copy(brightness = it.toFloat().coerceIn(0f, 2f), colorCorrectionEnabled = true); changed = true }
                key.contains("contrast") -> num(v)?.let { c = c.copy(contrast = it.toFloat().coerceIn(0f, 2f), colorCorrectionEnabled = true); changed = true }
                key.contains("saturation") -> num(v)?.let { c = c.copy(saturation = it.toFloat().coerceIn(0f, 2f), colorCorrectionEnabled = true); changed = true }
                key.contains("speed") || key.contains("playbackrate") || key == "rate" ->
                    num(v)?.let { val s = it.toFloat().coerceIn(0.25f, 3f); c = c.copy(playbackSpeed = s, playbackSpeedLandscape = s); changed = true }
                key.contains("mute") -> bool(v)?.let { c = c.copy(muted = it, mutedLandscape = it); changed = true }
                key.contains("background") || key.contains("bgcolor") || key.contains("clearcolor") ->
                    color(v)?.let { c = c.copy(backgroundColor = it); changed = true }
            }
        }
        general?.optString("clearcolor")?.let { s -> color(s)?.let { c = c.copy(backgroundColor = it); changed = true } }
        return c to changed
    }
}
