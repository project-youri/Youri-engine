package com.youki.engine.library

/*
 * Kotlin port of WE Manager's library filtering
 * (src/renderer/src/components/library/libraryMatch.ts and libraryFilters.ts).
 * https://github.com/WallpaperEngineLover/we_manager
 */

enum class WallpaperType { SCENE, VIDEO, WEB, APPLICATION, IMAGE }
enum class ContentRating { EVERYONE, QUESTIONABLE, MATURE, UNCATEGORIZED }
enum class Source { WORKSHOP, LOCAL, BACKUP }

data class Wallpaper(
    val id: String,
    val title: String,
    val type: WallpaperType,
    val source: Source = Source.LOCAL,
    val rating: ContentRating = ContentRating.UNCATEGORIZED,
    val tags: List<String> = emptyList(),
    val resolutions: List<String> = emptyList(),
    val videoCodec: String? = null,
    val favorite: Boolean = false,
    val hdr: Boolean = false,
    val damaged: Boolean = false,
    val updatedAt: Long = 0,
    val sizeBytes: Long = 0
)

enum class SortBy { DATE, NAME, SIZE }

/** An empty set means "no restriction". Steam-only filters (likes, votes, backups) are left out. */
data class LibraryFilter(
    val search: String = "",
    val types: Set<WallpaperType> = emptySet(),
    val ratings: Set<ContentRating> = emptySet(),
    val genres: Set<String> = emptySet(),
    val showOnly: Set<String> = emptySet(),
    val resolutions: Set<String> = emptySet(),
    val sources: Set<Source> = emptySet(),
    val favoritesOnly: Boolean = false,
    val damagedOnly: Boolean = false,
    val hdrOnly: Boolean = false,
    val h264Only: Boolean = false,
    val h265Only: Boolean = false,
    val sort: SortBy = SortBy.DATE,
    val descending: Boolean = true
) {
    fun matches(w: Wallpaper): Boolean =
        (search.isBlank() || w.title.contains(search.trim(), ignoreCase = true)) &&
        (types.isEmpty() || w.type in types) &&
        (ratings.isEmpty() || w.rating in ratings) &&
        (genres.isEmpty() || genres.any { it in w.tags }) &&
        showOnly.all { tag -> w.tags.any { it.equals(tag, ignoreCase = true) } } &&
        (resolutions.isEmpty() || resolutions.any { it in w.resolutions }) &&
        (sources.isEmpty() || w.source in sources) &&
        (!favoritesOnly || w.favorite) &&
        (!damagedOnly || w.damaged) &&
        (!hdrOnly || w.hdr) &&
        matchesCodec(w.videoCodec)

    private fun matchesCodec(codec: String?): Boolean {
        if (!h264Only && !h265Only) return true
        val c = codec?.lowercase()
        return (h264Only && (c == "h264" || c == "avc")) || (h265Only && (c == "hevc" || c == "h265"))
    }

    fun apply(all: List<Wallpaper>): List<Wallpaper> {
        val order: Comparator<Wallpaper> = when (sort) {
            SortBy.DATE -> compareBy { it.updatedAt }
            SortBy.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            SortBy.SIZE -> compareBy { it.sizeBytes }
        }
        return all.filter(::matches).sortedWith(if (descending) order.reversed() else order)
    }
}
