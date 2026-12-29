package com.youki.engine.livewallpaper.ui.gallery

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.youki.engine.R
import com.youki.engine.library.LibraryFilter
import com.youki.engine.library.SortBy
import com.youki.engine.library.Wallpaper
import com.youki.engine.library.WallpaperType
import com.youki.engine.livewallpaper.data.VideoFile
import com.youki.engine.livewallpaper.data.VideoFileStore
import com.youki.engine.livewallpaper.data.WallpaperConfig
import com.youki.engine.livewallpaper.data.WallpaperConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GalleryViewModel — prepares all the data for the main gallery screen.
 *
 * No video playback is allowed here (by design) — we only display a simple
 * VideoFile that the Adapter converts into a thumbnail WebP image via Coil.
 * The ViewModel itself knows nothing about rendering, it only manages the
 * lists and state.
 */
class GalleryViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = WallpaperConfigRepository.get(app)

    private val _videos = MutableStateFlow<List<VideoFile>>(emptyList())
    val videos: StateFlow<List<VideoFile>> = _videos.asStateFlow()

    /** Every video that holds at least one of the 4 slots (gets the check badge in the grid). */
    val assignedUris: StateFlow<Set<String>> = repo.observeAssignments()
        .map { it.assignedUris }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    // ── Library filter (ported from WE Manager) ──────────────────────────
    private val prefs = app.getSharedPreferences("library", android.content.Context.MODE_PRIVATE)
    private val favorites = MutableStateFlow(prefs.getStringSet("favorites", emptySet())!!.toSet())
    val filter = MutableStateFlow(
        LibraryFilter(sort = SortBy.values()[prefs.getInt("sort", 0).coerceIn(0, 2)], descending = prefs.getBoolean("desc", true))
    )

    // ── Folders: virtual, the files never move ───────────────────────────
    /** wallpaper uri -> folder name */
    val folderOf = MutableStateFlow(
        prefs.all.filterKeys { it.startsWith("f:") }.map { it.key.drop(2) to it.value.toString() }.toMap()
    )
    val openFolder = MutableStateFlow<String?>(null)

    fun folderNames(): List<String> = folderOf.value.values.distinct().sorted()

    /** [folder] = null takes the wallpaper out of its folder. An emptied folder disappears. */
    fun moveToFolder(uri: String, folder: String?) {
        val next = if (folder == null) folderOf.value - uri else folderOf.value + (uri to folder)
        if (openFolder.value !in next.values) openFolder.value = null
        folderOf.value = next
        prefs.edit().apply { if (folder == null) remove("f:$uri") else putString("f:$uri", folder) }.apply()
    }

    // Declared BEFORE `visible`: that property reads them while the class is being constructed.
    private val resolutions = MutableStateFlow(
        prefs.all.filterKeys { it.startsWith("r:") }.map { it.key.drop(2) to it.value.toString() }.toMap()
    )
    val allTags = MutableStateFlow<List<String>>(emptyList())

    /** What the grid shows: the files on disk, described once per refresh, then filtered. */
    val visible: Flow<List<VideoFile>> =
        combine(
            _videos.map { list -> list.map { it to describe(it) } }
                .onEach { items -> allTags.value = items.flatMap { it.second.tags }.distinct().sorted() }
                .flowOn(Dispatchers.IO),
            favorites, filter, resolutions
        ) { items, favs, f, res ->
            val byUri = items.associate { it.first.uri to it.first }
            f.apply(items.map { it.second.copy(favorite = it.second.id in favs, resolutions = listOfNotNull(res[it.first.uri])) })
                .mapNotNull { byUri[it.id] }
        }.combine(combine(openFolder, folderOf) { open, map -> open to map }) { list, (open, map) ->
            if (open == null) list else list.filter { map[it.uri] == open }
        }.flowOn(Dispatchers.Default)

    private fun describe(v: VideoFile): Wallpaper {
        val path = Uri.parse(v.uri).path.orEmpty()
        val file = java.io.File(path)
        val we = com.youki.engine.livewallpaper.we.WeSupport.isProject(v.uri)
        val project = if (we) com.youki.engine.livewallpaper.we.WeProject.read(file.parentFile ?: file) else null
        val type = when {
            we -> when (project?.type) {
                "web" -> WallpaperType.WEB
                "video" -> WallpaperType.VIDEO
                else -> WallpaperType.SCENE
            }
            com.youki.engine.livewallpaper.we.WeSupport.isImage(v.uri) -> WallpaperType.IMAGE
            else -> WallpaperType.VIDEO
        }
        val rating = when (project?.rating?.lowercase()) {
            "everyone" -> com.youki.engine.library.ContentRating.EVERYONE
            "questionable" -> com.youki.engine.library.ContentRating.QUESTIONABLE
            "mature" -> com.youki.engine.library.ContentRating.MATURE
            else -> com.youki.engine.library.ContentRating.UNCATEGORIZED
        }
        return Wallpaper(
            id = v.uri, title = v.displayName, type = type, rating = rating, tags = project?.tags ?: emptyList(),
            updatedAt = file.lastModified(), sizeBytes = file.length()
        )
    }

    // ── Resolutions are read from the files one by one in the background and remembered ──

    private fun bucket(shortSide: Int) = when {
        shortSide >= 2000 -> "4K"
        shortSide >= 1400 -> "1440p"
        shortSide >= 1000 -> "1080p"
        else -> "720p"
    }

    private fun scanResolutions(list: List<VideoFile>) {
        viewModelScope.launch(Dispatchers.IO) {
            val todo = list.filter { v ->
                v.uri !in resolutions.value &&
                    !com.youki.engine.livewallpaper.we.WeSupport.isProject(v.uri) &&
                    !com.youki.engine.livewallpaper.we.WeSupport.isImage(v.uri)
            }
            for (chunk in todo.chunked(8)) {
                val found = HashMap<String, String>()
                for (v in chunk) {
                    val r = android.media.MediaMetadataRetriever()
                    try {
                        r.setDataSource(Uri.parse(v.uri).path)
                        val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        if (w > 0 && h > 0) found[v.uri] = bucket(minOf(w, h))
                    } catch (_: Throwable) {
                    } finally { try { r.release() } catch (_: Throwable) {} }
                }
                if (found.isNotEmpty()) {
                    prefs.edit().apply { found.forEach { (k, v) -> putString("r:$k", v) } }.apply()
                    resolutions.value = resolutions.value + found
                }
            }
        }
    }

    /** Remembers how the library is sorted. */
    fun setSort(sort: SortBy, descending: Boolean) {
        filter.value = filter.value.copy(sort = sort, descending = descending)
        prefs.edit().putInt("sort", sort.ordinal).putBoolean("desc", descending).apply()
    }

    fun isFavorite(uri: String) = uri in favorites.value

    fun toggleFavorite(uri: String) {
        val next = if (isFavorite(uri)) favorites.value - uri else favorites.value + uri
        favorites.value = next
        prefs.edit().putStringSet("favorites", next).apply()
    }

    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)

    init { refresh() }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            isLoading.value = true
            try {
                val list = VideoFileStore.listVideos(getApplication())
                // Settings that exist only in the "Data" folder (new install / copied wallpaper) are put back first.
                try { repo.restoreMissing(list.map { it.uri }) } catch (_: Throwable) { }
                _videos.value = list
                scanResolutions(list)
            } catch (e: Exception) {
                // Before: an error here left the spinner spinning forever with an empty list and no clue why.
                com.youki.engine.crash.CrashReporter.logNonFatal(getApplication(), "Gallery.refresh", e)
                errorMessage.value = e.message ?: e.javaClass.simpleName
            } finally {
                isLoading.value = false
            }
        }
    }

    /** Imports a Wallpaper Engine project from a .zip / .mpkg / .pkg file. */
    fun importWeFile(uri: Uri) = importWe { com.youki.engine.livewallpaper.we.WeImporter.importFile(getApplication(), uri) }

    /**
     * Unpacks a package (.zip / .pkg / .mpkg — whatever its name says) that is already in the YoukiEngine
     * folder, e.g. one downloaded from the Workshop. On success the package file is removed (the unpacked
     * project replaces it); on failure it is left alone.
     */
    fun unpack(file: java.io.File, onDone: (com.youki.engine.livewallpaper.we.WeImporter.Result) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            isLoading.value = true
            val r = com.youki.engine.livewallpaper.we.WeImporter.importLocal(
                getApplication(), file, file.nameWithoutExtension, file.extension)
            if (r is com.youki.engine.livewallpaper.we.WeImporter.Result.Ok) {
                val ours = com.youki.engine.utils.YoukiStorage.allRoots(getApplication())
                    .any { file.absolutePath.startsWith(it.absolutePath + java.io.File.separator) }
                if (ours) file.delete()
            }
            isLoading.value = false
            refresh()
            withContext(Dispatchers.Main) { onDone(r) }
        }
    }

    /** Imports a Wallpaper Engine project folder. */
    fun importWeTree(uri: Uri) = importWe { com.youki.engine.livewallpaper.we.WeImporter.importTree(getApplication(), uri) }

    private fun importWe(block: () -> com.youki.engine.livewallpaper.we.WeImporter.Result) {
        viewModelScope.launch(Dispatchers.IO) {
            isLoading.value = true
            val r = block()
            isLoading.value = false
            val app = getApplication<Application>()
            when (r) {
                is com.youki.engine.livewallpaper.we.WeImporter.Result.Ok -> refresh()
                is com.youki.engine.livewallpaper.we.WeImporter.Result.Unsupported ->
                    errorMessage.value = app.getString(R.string.ye_we_unsupported, r.type.ifBlank { "?" })
                com.youki.engine.livewallpaper.we.WeImporter.Result.Failed ->
                    errorMessage.value = app.getString(R.string.ye_we_import_failed)
            }
        }
    }

    /** Imports a video the user picked from the system picker into the app's folder */
    fun importVideo(sourceUri: Uri, displayName: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            isLoading.value = true
            val imported = VideoFileStore.importVideo(getApplication(), sourceUri, displayName)
            isLoading.value = false
            if (imported != null) {
                refresh()
            } else {
                // No All-files access = nothing can be linked or copied → say that, don't just fail.
                val app = getApplication<Application>()
                errorMessage.value = app.getString(
                    if (com.youki.engine.utils.StorageAccess.hasAccess(app)) R.string.gallery_import_video_failed
                    else R.string.ye_storage_needed
                )
            }
        }
    }

    /**
     * Adds a video that already exists in the app's folder without copying it (from InternalFilePicker).
     * Called when the user picks a file directly from within YoukiDEX_Wallpapers.
     */
    fun addVideoFile(file: java.io.File, displayName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val video = VideoFileStore.addExistingFile(file, displayName)
            if (video != null) refresh()
            else errorMessage.value = getApplication<Application>().getString(R.string.gallery_add_video_failed)
        }
    }

    /** Activates a wallpaper immediately from the gallery screen (a quick apply without opening the Editor) */
    fun deleteVideo(video: VideoFile) {
        viewModelScope.launch(Dispatchers.IO) {
            VideoFileStore.delete(getApplication(), video.uri)
            repo.delete(video.uri)
            refresh()
        }
    }
}
