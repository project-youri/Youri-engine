package com.youki.engine.livewallpaper.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow

/**
 * WallpaperConfigRepository — the exact same interface as before, no external code changes.
 *
 * FIX (real live updates): previously observeXxx() used to pass the DAO's
 * Flow directly, and that Flow only emitted its value once at first
 * subscription, then stayed open forever with no further notification — so
 * any settings edit (changing the video, saving a new wallpaper...) only
 * reflected on the actually running service after a Force Stop (since that
 * was the only thing that rebuilt the Engine from scratch and requested the
 * current value again).
 *
 * The fix: [changePulse] is an internal pulse (SharedFlow) that fires
 * automatically after any write (save/delete/assign), and every
 * observeXxx() immediately re-queries the disk on every pulse via
 * flatMapLatest — so any new save becomes visible instantly on the actually
 * running live wallpaper, with no need to restart the app at all.
 *
 * FIX (cross-process): the wallpaper service runs in its own ":wallpaper"
 * process (AndroidManifest), but that pulse is an in-memory flow — it never
 * leaves the process that fired it. So "Apply" / editor changes written to
 * youki_wallpaper.db by the UI process were NEVER seen by the running
 * service (the database itself is shared, the "something changed" signal
 * was not). Now every write also sends a package-private broadcast, and
 * every process that has a repository listens for it and re-queries the DB.
 */
class WallpaperConfigRepository private constructor(context: Context) {

    private val dao = WallpaperConfigDao(context)

    private val changePulse = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ).apply { tryEmit(Unit) } // an initial pulse so the first subscriber gets the current value immediately

    private val appContext = context.applicationContext

    /** Wakes up observers in THIS process when another process (UI ↔ :wallpaper) changed the DB. */
    private val changeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            changePulse.tryEmit(Unit)
        }
    }

    init {
        ContextCompat.registerReceiver(
            appContext, changeReceiver, IntentFilter(ACTION_CONFIG_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED   // only our own app can send this
        )
    }

    private fun notifyChanged() {
        changePulse.tryEmit(Unit)   // this process
        // The other process: explicit, package-restricted broadcast (never leaves our app).
        appContext.sendBroadcast(Intent(ACTION_CONFIG_CHANGED).setPackage(appContext.packageName))
    }

    suspend fun get(videoUri: String): WallpaperConfig =
        dao.get(videoUri) ?: WallpaperConfig.default(videoUri)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(videoUri: String): Flow<WallpaperConfig?> =
        changePulse.flatMapLatest { flow { emit(dao.get(videoUri)) } }

    // ── The 4 slots (home/lock × portrait/landscape) ──────────────────────────

    suspend fun getAssignments(): SlotAssignments = SlotAssignments(dao.getSlotMap())

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeAssignments(): Flow<SlotAssignments> =
        changePulse.flatMapLatest { flow { emit(SlotAssignments(dao.getSlotMap())) } }

    suspend fun hasAnyAssignment(): Boolean = dao.getSlotMap().isNotEmpty()

    /** Puts [videoUri] into [slots]; the other slots keep whatever they had. */
    suspend fun assign(videoUri: String, slots: Set<WallpaperSlot>) {
        if (slots.isEmpty()) return
        if (dao.get(videoUri) == null) dao.upsert(WallpaperConfig.default(videoUri))
        dao.assignSlots(videoUri, slots)
        notifyChanged()
    }

    suspend fun assignAll(videoUri: String) = assign(videoUri, WallpaperSlot.values().toSet())

    /**
     * Same job the old "fallback to the newest wallpaper" had: if the user opens the live wallpaper
     * from the system settings before ever applying a video inside the app, there must still be
     * something to play (otherwise the system "Set wallpaper" screen waits forever).
     */
    suspend fun ensureAssignments() {
        if (hasAnyAssignment()) return
        val fallback = dao.getMostRecent() ?: return
        assignAll(fallback.videoUri)
    }

    /**
     * The config to play for EACH slot, fallbacks already applied. Empty map = nothing assigned.
     * Re-emits on every change (assignment OR settings edit), from either process.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSlotConfigs(): Flow<Map<WallpaperSlot, WallpaperConfig>> =
        changePulse.flatMapLatest { flow { emit(loadSlotConfigs()) } }

    private suspend fun loadSlotConfigs(): Map<WallpaperSlot, WallpaperConfig> {
        val assignments = SlotAssignments(dao.getSlotMap())
        val cache = HashMap<String, WallpaperConfig>()
        val out = HashMap<WallpaperSlot, WallpaperConfig>()
        for (slot in WallpaperSlot.values()) {
            val uri = assignments.effectiveUri(slot) ?: continue
            val cfg = cache[uri] ?: (dao.get(uri) ?: WallpaperConfig.default(uri)).also { cache[uri] = it }
            out[slot] = cfg
        }
        return out
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeAll(): Flow<List<WallpaperConfig>> =
        changePulse.flatMapLatest { flow { emit(dao.getAll()) } }

    /**
     * Saves settings only. It must NOT decide where the wallpaper is used — that lives in the
     * slots table and changes only through [assign]. (The old isActive column is legacy.)
     */
    suspend fun save(config: WallpaperConfig) {
        val storedActive = dao.get(config.videoUri)?.isActive ?: false
        dao.upsert(config.copy(isActive = storedActive))
        notifyChanged()
        // readable copy in the "Data" folder (settings.json + info.json)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WallpaperData.mirror(appContext, config) }
    }

    /** Wallpapers that have no settings in the database but have a settings.json in "Data" get them back. */
    suspend fun restoreMissing(uris: List<String>) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            for (u in uris) {
                if (dao.get(u) != null) continue
                WallpaperData.readSettings(appContext, u)?.let { dao.upsert(it) }
            }
        }
    }

    suspend fun delete(videoUri: String) {
        dao.delete(videoUri)
        WallpaperData.delete(appContext, videoUri)
        notifyChanged()
    }

    companion object {
        /** Sent after every write so the ":wallpaper" process re-reads youki_wallpaper.db. */
        const val ACTION_CONFIG_CHANGED = "com.youki.engine.action.WALLPAPER_CONFIG_CHANGED"

        @Volatile private var instance: WallpaperConfigRepository? = null

        fun get(context: Context): WallpaperConfigRepository =
            instance ?: synchronized(this) {
                instance ?: WallpaperConfigRepository(context.applicationContext)
                    .also { instance = it }
            }
    }
}
