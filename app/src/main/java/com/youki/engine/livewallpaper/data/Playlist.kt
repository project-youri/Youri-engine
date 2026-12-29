package com.youki.engine.livewallpaper.data

import android.content.Context
import android.net.Uri
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One running playlist, kept in a plain file so the UI and the ":wallpaper" process both see it.
 * Lines: interval in minutes, time of the last switch, then one wallpaper uri per line.
 */
object Playlist {
    private val lock = Mutex()
    private fun file(c: Context) = File(c.filesDir, "playlist.txt")

    fun isRunning(c: Context) = file(c).isFile

    fun start(c: Context, uris: List<String>, minutes: Int, shuffle: Boolean = false) =
        write(c, minutes, System.currentTimeMillis(), uris, shuffle)

    fun stop(c: Context) { file(c).delete() }

    private fun write(c: Context, minutes: Int, last: Long, uris: List<String>, shuffle: Boolean) {
        val tmp = File(c.filesDir, "playlist.tmp")
        tmp.writeText((listOf("$minutes ${if (shuffle) 1 else 0}", last.toString()) + uris).joinToString("\n"))
        tmp.renameTo(file(c))
    }

    /**
     * Moves to the next wallpaper when the interval has passed. Only slots that still show a
     * playlist item are changed, so a wallpaper the user picked by hand stays.
     */
    suspend fun advanceIfDue(c: Context, force: Boolean = false) = lock.withLock {
        val lines = try { file(c).readLines() } catch (_: Exception) { return@withLock }
        if (lines.size < 4) return@withLock // nothing to rotate with fewer than two items
        val head = lines[0].split(" ")
        val minutes = head[0].toIntOrNull() ?: return@withLock
        val shuffle = head.getOrNull(1) == "1"
        val last = lines[1].toLongOrNull() ?: return@withLock
        val now = System.currentTimeMillis()
        if (!force && now - last in 0 until minutes * 60_000L) return@withLock

        val uris = lines.drop(2)
        val repo = WallpaperConfigRepository.get(c)
        val assigned = repo.getAssignments()
        val current = uris.indexOfFirst { assigned.slotsOf(it).isNotEmpty() }
        if (current < 0) return@withLock
        val slots = uris.flatMap { assigned.slotsOf(it) }.toSet()
        val others = (1 until uris.size).map { uris[(current + it) % uris.size] }
            .filter { File(Uri.parse(it).path.orEmpty()).exists() }
        val next = (if (shuffle) others.randomOrNull() else others.firstOrNull()) ?: return@withLock
        repo.assign(next, slots)
        write(c, minutes, now, uris, shuffle)
    }
}
