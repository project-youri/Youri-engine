package com.youki.engine.livewallpaper.we

import android.content.Context
import android.net.Uri
import com.youki.engine.livewallpaper.data.VideoFile
import java.io.File

/** Imported Wallpaper Engine projects: one sub-folder each inside the one YoukiEngine folder, and how they show up in the gallery. */
object WeStore {

    fun root(context: Context): File = com.youki.engine.utils.YoukiStorage.root(context)

    /** One gallery entry per imported scene / web project. */
    fun list(context: Context): List<VideoFile> =
        com.youki.engine.utils.YoukiStorage.allRoots(context)
            .flatMap { r -> (r.listFiles { f -> f.isDirectory && !f.name.startsWith(".") } ?: emptyArray()).toList() }
            .sortedByDescending { it.lastModified() }
            .mapNotNull { dir ->
                val project = WeProject.read(dir) ?: return@mapNotNull null
                if (project.type != "scene" && project.type != "web") return@mapNotNull null
                VideoFile(
                    uri = Uri.fromFile(File(dir, "project.json")).toString(),
                    displayName = project.title,
                    sizeBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                )
            }

    fun delete(uri: String): Boolean = WeSupport.projectDir(uri)?.deleteRecursively() ?: false

    /** The picture to show on the gallery card, if the project has one. */
    fun previewFile(uri: String): File? {
        val dir = WeSupport.projectDir(uri) ?: return null
        val name = WeProject.read(dir)?.preview
        return listOfNotNull(name?.let { File(dir, it) }, File(dir, "preview.jpg"), File(dir, "preview.png"), File(dir, "preview.gif"))
            .firstOrNull { it.isFile }
    }
}
