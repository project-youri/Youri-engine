package com.youki.engine.engine

import android.content.Context
import android.os.Process
import com.youki.engine.livewallpaper.we.WeProject
import com.youki.engine.livewallpaper.we.WeSupport
import java.io.File

/**
 * Decides whether a wallpaper is drawn by the native engine (every Wallpaper Engine scene is). The crash note is a
 * plain file because the wallpaper runs in its own process.
 */
object NativeSwitch {
    private fun marker(c: Context) = File(c.filesDir, "native_loading")

    /** The scene's folder when the native engine should draw [uri], else null. */
    fun sceneFor(c: Context, uri: String): File? {
        if (!WeSupport.isProject(uri)) return null
        val dir = WeSupport.projectDir(uri) ?: return null
        val type = WeProject.read(dir)?.type?.lowercase()
        if (type == "web" || type == "video") return null
        if (crashedOn(c, dir) || !NativeEngine.load(c)) return null
        return dir
    }

    // If the process dies while a scene is loading, the note stays and that scene goes back to the old engine.
    private fun crashedOn(c: Context, dir: File): Boolean {
        // a crash blocks the scene for ten minutes: long enough to break a restart loop
        if (System.currentTimeMillis() - marker(c).lastModified() > 600_000L) return false
        val lines = runCatching { marker(c).readLines() }.getOrNull() ?: return false
        return lines.size == 2 && lines[1] == dir.absolutePath && lines[0] != Process.myPid().toString()
    }

    fun markLoading(c: Context, dir: File) = marker(c).writeText("${Process.myPid()}\n${dir.absolutePath}")
    fun markDrawn(c: Context) { marker(c).delete() }
}
