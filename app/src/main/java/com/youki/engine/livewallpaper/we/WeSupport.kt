package com.youki.engine.livewallpaper.we

import android.net.Uri
import java.io.File

/** A Wallpaper Engine project lives in the gallery as an entry whose uri points at its project.json. */
object WeSupport {
    fun isProject(uri: String) = uri.endsWith("/project.json")

    /** A photo / GIF wallpaper (file:// uri of a picture file). */
    fun isImage(uri: String) = com.youki.engine.livewallpaper.gl.ImageSource.isImageName(uri.substringBefore('?'))

    /** A still picture wallpaper: a photo, but NOT a GIF (and not a video / project). */
    fun isStillImage(uri: String) = isImage(uri) && !uri.substringBefore('?').substringAfterLast('.', "").equals("gif", ignoreCase = true)

    fun imageFile(uri: String): File? {
        val path = try { android.net.Uri.parse(uri).path } catch (_: Throwable) { null } ?: return null
        return File(path).takeIf { it.isFile }
    }

    /** Anything the engine draws itself instead of the video player. */
    fun isEngineContent(uri: String) = isProject(uri) || isImage(uri)

    fun projectDir(uri: String): File? =
        Uri.parse(uri).path?.let { File(it).parentFile }?.takeIf { it.isDirectory }
}
