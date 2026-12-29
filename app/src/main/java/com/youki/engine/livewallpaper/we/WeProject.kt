package com.youki.engine.livewallpaper.we

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One user-adjustable property the wallpaper's author put in project.json (shown under "Extension"). */
class PropDef(
    val key: String,
    val type: String,             // bool | slider | color | combo | textinput | text
    val text: String,
    val order: Int,
    val default: Any?,
    val current: Any?,
    val min: Double,
    val max: Double,
    val step: Double,
    val options: List<Pair<String, Any?>>
)

/** What project.json says about a Wallpaper Engine wallpaper. */
class WeProject(
    val dir: File,
    val title: String,
    val type: String,          // scene | web | video | application ...
    val file: String,          // main file (scene.json / index.html / video.mp4)
    val preview: String?,
    /** name → current value (author default, or the user's own choice), shape { name: { value: … } } */
    val userProperties: JSONObject,
    val definitions: List<PropDef>,
    val rating: String = "",              // Everyone | Questionable | Mature (project.json "contentrating")
    val tags: List<String> = emptyList()
) {
    companion object {
        const val USER_FILE = "user_props.json"

        fun read(dir: File): WeProject? {
            val f = File(dir, "project.json")
            if (!f.isFile) return null
            return try {
                val o = JSONObject(f.readText())
                val overrides = WeProps.load(dir)
                val props = JSONObject()
                val defs = ArrayList<PropDef>()
                o.optJSONObject("general")?.optJSONObject("properties")?.let { p ->
                    for (k in p.keys()) {
                        val item = p.optJSONObject(k) ?: continue
                        val default = if (item.has("value")) item.get("value") else null
                        val current = if (overrides.has(k)) overrides.get(k) else default
                        if (current != null) props.put(k, JSONObject().put("value", current))
                        val options = ArrayList<Pair<String, Any?>>()
                        item.optJSONArray("options")?.let { arr: JSONArray ->
                            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let {
                                options.add(it.optString("label", it.optString("value")) to it.opt("value"))
                            }
                        }
                        defs.add(PropDef(
                            key = k,
                            type = item.optString("type", "").lowercase(),
                            text = item.optString("text", k),
                            order = item.optInt("order", item.optInt("index", 0)),
                            default = default, current = current,
                            min = item.optDouble("min", 0.0), max = item.optDouble("max", 1.0),
                            step = item.optDouble("step", 0.0), options = options
                        ))
                    }
                }
                // what this engine could not do for the scene (written by SceneContent) – shown at the end as a note
                try {
                    val rep = File(dir, WeCompat.FILE)
                    if (rep.isFile) {
                        val lines = rep.readLines().filter { it.startsWith("- ") }
                        if (lines.isNotEmpty()) defs.add(PropDef(
                            key = "__compat", type = "text", order = Int.MAX_VALUE,
                            text = "⚠ Not fully supported:\n" + lines.take(6).joinToString("\n") + if (lines.size > 6) "\n… +${lines.size - 6} more" else "",
                            default = null, current = null, min = 0.0, max = 1.0, step = 0.0, options = emptyList()
                        ))
                    }
                } catch (_: Throwable) { }
                WeProject(
                    dir = dir,
                    title = o.optString("title", dir.name),
                    type = o.optString("type", "").lowercase(),
                    file = o.optString("file", ""),
                    preview = o.optString("preview", "").ifBlank { null },
                    userProperties = props,
                    definitions = defs.sortedBy { it.order },
                    rating = o.optString("contentrating", ""),
                    tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()
                )
            } catch (_: Throwable) { null }
        }
    }
}

/** The user's own values for a project's properties, kept next to the project (user_props.json). */
object WeProps {
    fun load(dir: File): JSONObject = try {
        val f = File(dir, WeProject.USER_FILE)
        if (f.isFile) JSONObject(f.readText()) else JSONObject()
    } catch (_: Throwable) { JSONObject() }

    /** Atomic write (temp file + rename) so watchers in the other process see one clean change. */
    fun save(dir: File, key: String, value: Any?) {
        val all = load(dir)
        all.put(key, value)
        val tmp = File(dir, WeProject.USER_FILE + ".tmp")
        tmp.writeText(all.toString())
        tmp.renameTo(File(dir, WeProject.USER_FILE))
    }

    fun reset(dir: File) { File(dir, WeProject.USER_FILE).delete() }
}
