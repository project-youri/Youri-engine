package com.youki.engine.engine

import android.content.Context
import android.os.Process
import com.youki.engine.livewallpaper.we.WeProject
import com.youki.engine.livewallpaper.we.WeSupport
import java.io.File

/**
 * Decides whether a wallpaper is drawn by the native engine. Plain files (not SharedPreferences) because the
 * wallpaper runs in its own process.
 */
object NativeSwitch {
    private fun flag(c: Context) = File(c.filesDir, "native_engine_on")
    private fun marker(c: Context) = File(c.filesDir, "native_loading")

    fun isEnabled(c: Context) = flag(c).isFile

    fun setEnabled(c: Context, on: Boolean) {
        if (on) flag(c).writeText("1") else flag(c).delete()
        marker(c).delete()   // turning it off and on again gives a scene that crashed another chance
    }

    /** The scene's folder when the native engine should draw [uri], else null. */
    fun sceneFor(c: Context, uri: String): File? {
        if (!isEnabled(c) || !WeSupport.isProject(uri)) return null
        val dir = WeSupport.projectDir(uri) ?: return null
        val type = WeProject.read(dir)?.type?.lowercase()
        if (type == "web" || type == "video") return null
        if (crashedOn(c, dir) || !NativeEngine.load(c)) return null
        return dir
    }

    // If the process dies while a scene is loading, the note stays and that scene goes back to the old engine.
    private fun crashedOn(c: Context, dir: File): Boolean {
        val lines = runCatching { marker(c).readLines() }.getOrNull() ?: return false
        return lines.size == 2 && lines[1] == dir.absolutePath && lines[0] != Process.myPid().toString()
    }

    fun markLoading(c: Context, dir: File) = marker(c).writeText("${Process.myPid()}\n${dir.absolutePath}")
    fun markDrawn(c: Context) { marker(c).delete() }
}
