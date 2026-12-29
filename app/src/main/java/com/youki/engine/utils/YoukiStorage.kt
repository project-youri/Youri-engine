package com.youki.engine.utils

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * ONE folder for everything the engine owns:  Download/YoukiEngine/
 *
 *   • videos / photos / GIFs (picked, imported or downloaded from the Workshop)  → loose files in the folder
 *   • imported Wallpaper Engine scenes / web projects                           → one sub-folder each
 *   • GIF / picture overlays used inside the editor                             → hidden sub-folder ".overlays"
 *
 * If that public folder can't be written (no storage permission yet) we fall back to the app's own
 * external folder, so nothing is ever lost: [allRoots] lists both and the gallery reads both.
 */
object YoukiStorage {

    const val ROOT_NAME = "YoukiEngine"

    private fun publicRoot(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), ROOT_NAME)

    private fun fallbackRoot(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, ROOT_NAME) }

    /** The folder new files are written to. */
    fun root(context: Context): File {
        val pub = publicRoot()
        try {
            if (!pub.exists()) pub.mkdirs()
            if (pub.isDirectory && pub.canWrite()) return pub
        } catch (_: Throwable) { }
        val fb = fallbackRoot(context)
        if (fb != null) { fb.mkdirs(); return fb }
        return pub
    }

    /** Every place that may hold the user's files (read side). */
    fun allRoots(context: Context): List<File> =
        listOfNotNull(publicRoot(), fallbackRoot(context)).distinctBy { it.absolutePath }

    /** Editor overlay pictures / GIFs. */
    fun overlays(context: Context): File = File(root(context), ".overlays").also { it.mkdirs() }
}
