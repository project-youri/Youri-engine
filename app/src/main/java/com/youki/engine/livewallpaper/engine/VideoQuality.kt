package com.youki.engine.livewallpaper.engine

import android.content.Context
import java.io.File

/** Wallpaper video output limits. A plain file (not SharedPreferences) so the ":wallpaper" process sees changes. */
object VideoQuality {
    val SIDES = intArrayOf(720, 1080, 1440, 0)          // cap on the SHORT side, 0 = original
    val PROFILES = arrayOf("fast", "default", "high-quality")   // low / medium / high

    private fun file(c: Context) = File(c.filesDir, "video_quality.txt")

    /** (short side cap, profile index); default is 1080p + medium. */
    fun load(c: Context): Pair<Int, Int> = try {
        val (side, profile) = file(c).readText().trim().split(' ').map { it.toInt() }
        side to profile.coerceIn(0, PROFILES.lastIndex)
    } catch (_: Exception) { 1080 to 1 }

    private fun infoFile(c: Context) = File(c.filesDir, "video_info.txt")

    /** What mpv really did with the last video (written by VideoEngine, shown in Settings). */
    fun saveInfo(c: Context, text: String) = try { infoFile(c).writeText(text) } catch (_: Exception) {}
    fun loadInfo(c: Context): String? = try { infoFile(c).readText().takeIf { it.isNotBlank() } } catch (_: Exception) { null }

    fun save(c: Context, side: Int, profile: Int) = file(c).writeText("$side $profile")
}
