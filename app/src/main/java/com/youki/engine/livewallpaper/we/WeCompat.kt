package com.youki.engine.livewallpaper.we

import java.io.File
import java.util.Collections

/**
 * "Does this wallpaper work on our engine?" – collects everything a scene uses that we cannot (fully)
 * do. Written to compat_report.txt in the project folder after loading and whenever a new problem shows up.
 */
class WeCompat(private val dir: File) {
    private val notes: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    @Volatile private var dirty = false

    fun note(msg: String) { if (notes.add(msg)) dirty = true }
    val list: List<String> get() = synchronized(notes) { notes.toList() }

    fun flush() {
        if (!dirty) return
        dirty = false
        try {
            File(dir, FILE).writeText(
                if (notes.isEmpty()) "Everything in this wallpaper is supported.\n"
                else "Not (fully) supported by this engine:\n" + list.joinToString("\n") { "- $it" } + "\n"
            )
        } catch (_: Throwable) { }
    }

    companion object { const val FILE = "compat_report.txt" }
}
