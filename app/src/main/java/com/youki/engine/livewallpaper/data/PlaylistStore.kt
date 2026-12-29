package com.youki.engine.livewallpaper.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A playlist the user made: wallpapers in order, how often to change, and whether to shuffle. */
data class PlaylistDef(
    var name: String,
    var uris: MutableList<String> = mutableListOf(),
    var minutes: Int = 15,
    var shuffle: Boolean = false
)

/** All playlists, in one small JSON file. The running one is handled by [Playlist]. */
object PlaylistStore {
    private fun file(c: Context) = File(c.filesDir, "playlists.json")

    fun load(c: Context): MutableList<PlaylistDef> = try {
        val arr = JSONArray(file(c).readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            PlaylistDef(
                name = o.optString("name", "Playlist"),
                uris = o.optJSONArray("uris")?.let { a -> (0 until a.length()).map { a.getString(it) }.toMutableList() } ?: mutableListOf(),
                minutes = o.optInt("minutes", 15),
                shuffle = o.optBoolean("shuffle", false)
            )
        }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    fun save(c: Context, list: List<PlaylistDef>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("name", it.name).put("uris", JSONArray(it.uris)).put("minutes", it.minutes).put("shuffle", it.shuffle))
        }
        val tmp = File(c.filesDir, "playlists.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file(c))
    }
}
