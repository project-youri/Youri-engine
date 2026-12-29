package com.youki.engine.livewallpaper.data

/**
 * The 4 places a wallpaper can be assigned to:
 *   home screen / lock screen  ×  portrait / landscape.
 *
 * Each slot holds ONE video. The service picks the slot that matches what the screen is doing
 * right now (which screen it is drawing for + the current rotation) and plays that video with that
 * video's own settings.
 */
enum class WallpaperSlot {
    HOME_PORTRAIT, HOME_LANDSCAPE, LOCK_PORTRAIT, LOCK_LANDSCAPE;

    val isLock: Boolean get() = this == LOCK_PORTRAIT || this == LOCK_LANDSCAPE

    val orientation: WallpaperConfig.Orientation
        get() = if (this == HOME_LANDSCAPE || this == LOCK_LANDSCAPE)
            WallpaperConfig.Orientation.LANDSCAPE else WallpaperConfig.Orientation.PORTRAIT

    /**
     * What to show when this slot has no wallpaper of its own. Closest first:
     * lock → the same orientation on home, landscape → portrait, and so on. So a user who only ever
     * picks ONE wallpaper still sees it everywhere.
     */
    val fallbacks: List<WallpaperSlot>
        get() = when (this) {
            HOME_PORTRAIT  -> listOf(HOME_LANDSCAPE, LOCK_PORTRAIT, LOCK_LANDSCAPE)
            HOME_LANDSCAPE -> listOf(HOME_PORTRAIT, LOCK_LANDSCAPE, LOCK_PORTRAIT)
            LOCK_PORTRAIT  -> listOf(HOME_PORTRAIT, LOCK_LANDSCAPE, HOME_LANDSCAPE)
            LOCK_LANDSCAPE -> listOf(LOCK_PORTRAIT, HOME_LANDSCAPE, HOME_PORTRAIT)
        }

    companion object {
        fun of(lock: Boolean, orientation: WallpaperConfig.Orientation): WallpaperSlot {
            val landscape = orientation == WallpaperConfig.Orientation.LANDSCAPE
            return when {
                lock && landscape  -> LOCK_LANDSCAPE
                lock               -> LOCK_PORTRAIT
                landscape          -> HOME_LANDSCAPE
                else               -> HOME_PORTRAIT
            }
        }
    }
}

/** Which video is assigned to which slot (only slots that were explicitly set). */
class SlotAssignments(private val uris: Map<WallpaperSlot, String>) {

    val isEmpty: Boolean get() = uris.isEmpty()

    /** Every video that holds at least one slot — used for the "active" badge in the gallery. */
    val assignedUris: Set<String> get() = uris.values.toSet()

    fun slotsOf(videoUri: String): Set<WallpaperSlot> =
        uris.filterValues { it == videoUri }.keys

    /** The video to play for [slot], following the fallback order when the slot itself is empty. */
    fun effectiveUri(slot: WallpaperSlot): String? =
        uris[slot] ?: slot.fallbacks.firstNotNullOfOrNull { uris[it] }
}
