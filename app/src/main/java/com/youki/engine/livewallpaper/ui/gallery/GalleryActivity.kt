package com.youki.engine.livewallpaper.ui.gallery

import com.youki.engine.activities.BaseActivity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import coil.load
import kotlinx.coroutines.launch
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import coil.request.videoFrameMillis
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.youki.engine.R
import com.youki.engine.library.WallpaperType
import com.youki.engine.livewallpaper.ui.WallpaperDestination
import com.youki.engine.livewallpaper.data.VideoFile
import com.youki.engine.livewallpaper.ui.editor.EditorActivity
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

class GalleryActivity : BaseActivity() {

    private val viewModel: GalleryViewModel by viewModels()
    private lateinit var adapter: GalleryAdapter
    private lateinit var gridLayoutManager: GridLayoutManager

    companion object {
        // Target column width. Real column count is derived from the
        // available width so the grid grows (2 → 4 → 8 ...) on wider
        // screens/windows instead of being stuck at a fixed count.
        private const val COLUMN_TARGET_WIDTH_DP = 180
        private const val MIN_SPAN_COUNT = 2
    }

    /** Computes how many grid columns fit the current window width, with no upper cap. */
    private fun calculateSpanCount(): Int {
        val cfg = resources.configuration
        // the side rail and (on tablets) the details pane take their share first
        var widthDp = cfg.screenWidthDp
        if (widthDp >= 600) widthDp -= 80
        if (cfg.screenWidthDp >= 840 && cfg.screenHeightDp >= 500) widthDp -= 360
        // Card size (small / medium / large) is the user's choice, kept in the same prefs as favourites.
        val target = when (getSharedPreferences("library", MODE_PRIVATE).getInt("cardSize", 1)) {
            0 -> 130
            2 -> 260
            else -> COLUMN_TARGET_WIDTH_DP
        }
        val computed = widthDp / target
        return computed.coerceAtLeast(MIN_SPAN_COUNT)
    }

    // ONE picker for everything: tapping "+" opens the file picker straight away (no dialog).
    // Photos / GIFs / videos are copied into the YoukiEngine folder; anything else
    // (.zip / .mpkg / .pkg Wallpaper Engine packages) goes to the Wallpaper Engine importer.
    private lateinit var imageLoader: ImageLoader

    private val pickAnything = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode != RESULT_OK || data == null) return@registerForActivityResult
        val clip = data.clipData
        val uris = if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        uris.forEach { handlePicked(it) }
    }

    private fun handlePicked(uri: Uri) {
        val name = queryDisplayName(uri)
        val mime = contentResolver.getType(uri).orEmpty()
        val ext = (name ?: uri.lastPathSegment.orEmpty()).substringAfterLast('.', "").lowercase()
        // What the file REALLY is decides — a package called "x.mp4" is still a package.
        val isPackage = sniffUri(uri) != com.youki.engine.livewallpaper.we.WePackage.Kind.OTHER
        val isMedia = !isPackage && (mime.startsWith("video/") || mime.startsWith("image/") ||
            ext in setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "gif", "webp", "png", "jpg", "jpeg", "bmp", "heic"))
        if (isMedia) viewModel.importVideo(uri, name) else viewModel.importWeFile(uri)
    }

    private fun sniffUri(uri: Uri): com.youki.engine.livewallpaper.we.WePackage.Kind = try {
        contentResolver.openInputStream(uri)?.use { i ->
            val h = ByteArray(32); val n = i.read(h)
            if (n > 0) com.youki.engine.livewallpaper.we.WePackage.sniff(h, n) else com.youki.engine.livewallpaper.we.WePackage.Kind.OTHER
        } ?: com.youki.engine.livewallpaper.we.WePackage.Kind.OTHER
    } catch (_: Throwable) { com.youki.engine.livewallpaper.we.WePackage.Kind.OTHER }

    // "+" → first choose WHICH app to pick the file with (Always / Just once), then that app opens.
    private fun showAddDialog() {
        SourcePicker.open(this) { pickAnything.launch(it) }
    }

    /**
     * A package that was downloaded (zip / pkg / mpkg, even misnamed) is unpacked at the moment it is chosen,
     * then [action] runs on the unpacked wallpaper. Normal videos / photos / projects go straight to [action].
     */
    private fun withReady(video: VideoFile, action: (VideoFile) -> Unit) {
        if (com.youki.engine.livewallpaper.we.WeSupport.isProject(video.uri)) { action(video); return }
        val path = Uri.parse(video.uri).path
        val file = if (path != null) java.io.File(path) else null
        if (file == null || !file.isFile) { action(video); return }
        val isPackage = com.youki.engine.livewallpaper.we.WePackage.sniff(file) != com.youki.engine.livewallpaper.we.WePackage.Kind.OTHER ||
            file.extension.lowercase() in com.youki.engine.livewallpaper.we.WePackage.PACKAGE_EXTS
        if (!isPackage) { action(video); return }

        val grid = findViewById<View>(R.id.lw_grid)
        Snackbar.make(grid, R.string.ye_pkg_unpacking, Snackbar.LENGTH_SHORT).show()
        viewModel.unpack(file) { r ->
            when (r) {
                is com.youki.engine.livewallpaper.we.WeImporter.Result.Ok -> {
                    Snackbar.make(grid, getString(R.string.ye_pkg_unpacked, r.title), Snackbar.LENGTH_SHORT).show()
                    r.uri?.let { action(VideoFile(uri = it, displayName = r.title, sizeBytes = 0L)) }
                }
                is com.youki.engine.livewallpaper.we.WeImporter.Result.Unsupported ->
                    Snackbar.make(grid, getString(R.string.ye_we_unsupported, r.type.ifBlank { "?" }), Snackbar.LENGTH_LONG).show()
                com.youki.engine.livewallpaper.we.WeImporter.Result.Failed ->
                    Snackbar.make(grid, R.string.ye_we_import_failed, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lw_gallery)

        // A crash (or caught error) happened last time — most likely in the ":wallpaper" process,
        // which can't show a dialog over the home screen. Show the report now (it is cleared there).
        if (com.youki.engine.crash.CrashReporter.hasPending(this)) {
            startActivity(Intent(this, com.youki.engine.crash.CrashActivity::class.java))
        }

        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.lw_toolbar)
        setSupportActionBar(toolbar)

        imageLoader = ImageLoader.Builder(this)
            .components {
                add(VideoFrameDecoder.Factory())
                // Animated GIF / WebP previews actually move
                if (android.os.Build.VERSION.SDK_INT >= 28) add(coil.decode.ImageDecoderDecoder.Factory())
                else add(coil.decode.GifDecoder.Factory())
            }
            .build()

        adapter = GalleryAdapter(
            imageLoader    = imageLoader,
            isActive       = { uri -> uri in viewModel.assignedUris.value },
            onClick        = { video -> showDetails(video) },
            onLongClick    = { video -> showQuickActions(video) }
        )

        gridLayoutManager = GridLayoutManager(this, calculateSpanCount())
        findViewById<RecyclerView>(R.id.lw_grid).apply {
            layoutManager = gridLayoutManager
            adapter = this@GalleryActivity.adapter
        }

        findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.lw_swipe_refresh)
            .setOnRefreshListener { viewModel.refresh() }

        findViewById<View>(R.id.lw_fab_add).apply {
            setOnClickListener { showAddDialog() }
            // Long-press: forget the app chosen with "Always".
            setOnLongClickListener {
                if (SourcePicker.hasDefault(this@GalleryActivity)) {
                    MaterialAlertDialogBuilder(this@GalleryActivity)
                        .setTitle(R.string.ye_pick_reset_title)
                        .setMessage(R.string.ye_pick_reset_msg)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            SourcePicker.reset(this@GalleryActivity)
                            Snackbar.make(findViewById(R.id.lw_grid), R.string.ye_pick_reset_done, Snackbar.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    Snackbar.make(findViewById(R.id.lw_grid), R.string.ye_pick_no_default, Snackbar.LENGTH_SHORT).show()
                }
                true
            }
        }

        bindFilters()
        bindNavigation()
        bindNowBar()
        offerEngine()
        viewModel.folderOf.onEach { showFolderChips() }.launchIn(lifecycleScope)
        observeState()

        // Opened straight from a file manager / chat ("Open with Youki" or Share → Youki)
        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
        handleApplyRequest(intent)
    }

    /** A .youki / .zip / .pkg / .mpkg (or a plain video / image) opened or shared from another app. */
    private fun handleIncoming(i: Intent?) {
        if (i == null) return
        val uri: Uri? = when (i.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND ->
                if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        }
        if (uri == null) return
        // handle it once (not again after a rotation / re-launch)
        i.action = null; i.data = null
        Snackbar.make(findViewById(R.id.lw_grid), R.string.ye_pkg_unpacking, Snackbar.LENGTH_SHORT).show()
        handlePicked(uri)
    }

    private var storageSnackbar: Snackbar? = null
    private var lastMenuClickAt = 0L

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_gallery, menu)
        // Both live in the navigation bar / rail now.
        menu.findItem(R.id.action_settings)?.isVisible = false
        menu.findItem(R.id.action_workshop)?.isVisible = false
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        val target = when (item.itemId) {
            R.id.action_settings    -> com.youki.engine.settings.SettingsActivity::class.java
            R.id.action_workshop    -> com.youki.engine.workshop.WorkshopActivity::class.java
            R.id.action_permissions -> com.youki.engine.permissions.PermissionsActivity::class.java
            else -> return super.onOptionsItemSelected(item)
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastMenuClickAt > 600L) {   // ignore double-taps (would open the screen twice)
            lastMenuClickAt = now
            startActivity(Intent(this, target))
        }
        return true
    }

    // FIX: أنيميشن الرجوع موحّد مع باقي صفحات الإعدادات (Pixel-style)
    override fun finish() {
        super.finish()
        overridePendingTransition(
            R.anim.fragment_close_enter,
            R.anim.fragment_close_exit
        )
    }

    override fun onResume() {
        super.onResume()
        com.youki.engine.utils.MainNav.select(findViewById(R.id.yk_shell_root), com.youki.engine.utils.MainNav.Tab.LIBRARY)
        updateNowBar()
        viewModel.refresh()
        updateEmptyReason()
        reportDetectedDestination()
        // Wallpapers are read straight from storage → needs All-files access.
        if (com.youki.engine.utils.StorageAccess.hasAccess(this)) {
            storageSnackbar?.dismiss()
            storageSnackbar = null
        } else if (storageSnackbar?.isShownOrQueued != true) {
            storageSnackbar = Snackbar.make(findViewById(R.id.lw_grid), R.string.ye_storage_needed, Snackbar.LENGTH_INDEFINITE)
                .setAction(R.string.ye_perm_grant) {
                    startActivity(Intent(this, com.youki.engine.permissions.PermissionsActivity::class.java))
                }.also { it.show() }
        }
        adapter.notifyDataSetChanged()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        detailsSheet?.dismiss() // bottom and side sheets depend on the width
        if (newConfig.screenWidthDp < 840 || newConfig.screenHeightDp < 500) findViewById<View>(R.id.lw_detail_pane).visibility = View.GONE
        placeNavigation()
        // Window/screen width changed (rotation, or a freeform window being
        // resized) — recompute how many columns fit so the grid keeps
        // growing/shrinking instead of staying stuck at its initial count.
        val newSpanCount = calculateSpanCount()
        if (gridLayoutManager.spanCount != newSpanCount) {
            gridLayoutManager.spanCount = newSpanCount
        }
    }

    /**
     * An empty gallery has two very different causes: "you have no wallpapers yet" and "the app isn't
     * allowed to read your files" (fresh install, or after the permission was revoked). The second one
     * used to look exactly like the first — now it says so and offers the Grant button right there.
     */
    private fun updateEmptyReason() {
        val text = findViewById<android.widget.TextView>(R.id.lw_empty_text)
        val grant = findViewById<View>(R.id.lw_empty_grant)
        if (com.youki.engine.utils.StorageAccess.hasAccess(this)) {
            text.setText(R.string.lw_gallery_empty)
            grant.visibility = View.GONE
        } else {
            text.setText(R.string.ye_storage_needed)
            grant.visibility = View.VISIBLE
            grant.setOnClickListener {
                startActivity(Intent(this, com.youki.engine.permissions.PermissionsActivity::class.java))
            }
        }
    }

    private fun showFolderChips() {
        val group = findViewById<com.google.android.material.chip.ChipGroup>(R.id.lw_folders)
        group.removeAllViews()
        val names = viewModel.folderNames()
        if (names.isEmpty()) return
        (listOf<String?>(null) + names).forEach { name ->
            val chip = com.google.android.material.chip.Chip(this)
            chip.text = name ?: getString(R.string.ye_folder_all)
            chip.isCheckable = true
            chip.isChecked = viewModel.openFolder.value == name
            chip.setOnClickListener { viewModel.openFolder.value = name; showFolderChips() }
            if (name != null) chip.setOnLongClickListener { playFolder(name); true }
            group.addView(chip)
        }
    }

    /** Long press on a folder: rotate through it, or stop the running playlist. */
    private fun playFolder(folder: String) {
        val items = viewModel.videos.value.filter { viewModel.folderOf.value[it.uri] == folder }
        val minutes = listOf(5, 15, 30, 60)
        val labels = minutes.map { getString(R.string.ye_playlist_every, it) } +
            getString(R.string.ye_playlist_stop)
        MaterialAlertDialogBuilder(this)
            .setTitle(folder)
            .setItems(labels.toTypedArray()) { _, i ->
                if (i == minutes.size) {
                    com.youki.engine.livewallpaper.data.Playlist.stop(this)
                } else if (items.isNotEmpty()) {
                    com.youki.engine.livewallpaper.data.Playlist.start(this, items.map { it.uri }, minutes[i])
                    withReady(items.first()) { applyFromGallery(it) }
                }
            }
            .show()
    }

    private fun chooseFolder(video: VideoFile) {
        val names = viewModel.folderNames()
        val items = listOf(getString(R.string.ye_folder_none)) + names + getString(R.string.ye_folder_new)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_folder_move)
            .setItems(items.toTypedArray()) { _, i ->
                when (i) {
                    0 -> viewModel.moveToFolder(video.uri, null)
                    items.lastIndex -> newFolder(video)
                    else -> viewModel.moveToFolder(video.uri, names[i - 1])
                }
            }
            .show()
    }

    private fun newFolder(video: VideoFile) {
        val input = android.widget.EditText(this)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_folder_new)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) viewModel.moveToFolder(video.uri, name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun navViews() = listOf<com.google.android.material.navigation.NavigationBarView>(
        findViewById(R.id.yk_bottom_nav), findViewById(R.id.yk_rail)
    )

    /** "Play" in the Playlists tab sends the first wallpaper here to be applied. */
    private fun handleApplyRequest(i: Intent?) {
        val uri = i?.getStringExtra("apply_uri") ?: return
        i.removeExtra("apply_uri")
        viewModel.videos.value.firstOrNull { it.uri == uri }?.let { v -> withReady(v) { applyFromGallery(it) } }
    }

    /** The strip above the tabs: name of the wallpaper on screen; next / stop while a playlist runs. */
    private fun updateNowBar() {
        val bar = findViewById<View>(R.id.lw_now_bar)
        val uri = viewModel.assignedUris.value.firstOrNull()
        val name = uri?.let { u -> viewModel.videos.value.firstOrNull { it.uri == u }?.displayName }
        if (name == null) { bar.visibility = View.GONE; return }
        bar.visibility = View.VISIBLE
        findViewById<TextView>(R.id.lw_now_title).text = Uri.decode(name)
        val running = com.youki.engine.livewallpaper.data.Playlist.isRunning(this)
        findViewById<View>(R.id.lw_now_next).visibility = if (running) View.VISIBLE else View.GONE
        findViewById<View>(R.id.lw_now_stop).visibility = if (running) View.VISIBLE else View.GONE
    }

    private fun bindNowBar() {
        findViewById<View>(R.id.lw_now_next).setOnClickListener {
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                com.youki.engine.livewallpaper.data.Playlist.advanceIfDue(applicationContext, force = true)
            }
        }
        findViewById<View>(R.id.lw_now_stop).setOnClickListener {
            com.youki.engine.livewallpaper.data.Playlist.stop(this)
            updateNowBar()
        }
        viewModel.assignedUris.onEach { updateNowBar() }.launchIn(lifecycleScope)
        viewModel.videos.onEach { updateNowBar() }.launchIn(lifecycleScope)
    }

    /** Scenes need the engine: offer it when it is missing, and its update when a newer one is out. */
    private fun offerEngine() {
        val root = findViewById<View>(R.id.yk_shell_root)
        fun offer(message: String, button: Int) =
            com.google.android.material.snackbar.Snackbar.make(root, message, 10_000)
                .setAction(button) { com.youki.engine.engine.EngineUi.download(this) }
                .show()
        if (!com.youki.engine.engine.EngineManager.isInstalled(this))
            offer(getString(R.string.ye_engine_needed), R.string.ye_engine_download)
        else com.youki.engine.engine.EngineUi.checkForUpdate(this) { tag ->
            offer(getString(R.string.ye_engine_update, tag), R.string.ye_engine_download)
        }
    }

    private fun bindNavigation() =
        com.youki.engine.utils.MainNav.bind(this, findViewById(R.id.yk_shell_root), com.youki.engine.utils.MainNav.Tab.LIBRARY)

    private fun placeNavigation() = com.youki.engine.utils.MainNav.place(findViewById(R.id.yk_shell_root))

    /** Age rating, resolution and genre (tags): the same groups WE Manager's filter panel has. */
    private fun showFilters() {
        val f = viewModel.filter.value
        val dp = resources.displayMetrics.density
        val column = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
        }
        fun <T> section(title: Int, options: List<Pair<String, T>>, selected: Set<T>): () -> Set<T> {
            column.addView(TextView(this).apply {
                setText(title); setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
                setPadding(0, (14 * dp).toInt(), 0, (4 * dp).toInt())
            })
            val group = com.google.android.material.chip.ChipGroup(this)
            val chips = options.map { (label, value) ->
                com.google.android.material.chip.Chip(this).also {
                    it.text = label; it.isCheckable = true; it.isChecked = value in selected; group.addView(it)
                } to value
            }
            column.addView(group)
            return { chips.filter { it.first.isChecked }.map { it.second }.toSet() }
        }
        val ratings = com.youki.engine.library.ContentRating.values().toList()
        val ratingLabels = mapOf(
            com.youki.engine.library.ContentRating.EVERYONE to getString(R.string.ye_age_everyone),
            com.youki.engine.library.ContentRating.QUESTIONABLE to getString(R.string.ye_age_pg),
            com.youki.engine.library.ContentRating.MATURE to getString(R.string.ye_age_mature),
            com.youki.engine.library.ContentRating.UNCATEGORIZED to getString(R.string.ye_age_unknown)
        )
        val getRatings = section(R.string.ye_filters_age, ratings.map { ratingLabels.getValue(it) to it }, f.ratings)
        val getRes = section(R.string.ye_filters_resolution, listOf("720p", "1080p", "1440p", "4K").map { it to it }, f.resolutions)
        val tags = viewModel.allTags.value
        val getGenres = if (tags.isEmpty()) ({ f.genres }) else section(R.string.ye_filters_genre, tags.map { it to it }, f.genres)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_filters)
            .setView(android.widget.ScrollView(this).apply { addView(column) })
            .setPositiveButton(R.string.ye_filters_apply) { _, _ ->
                viewModel.filter.value = viewModel.filter.value.copy(
                    ratings = getRatings(), resolutions = getRes(), genres = getGenres()
                )
            }
            .setNeutralButton(R.string.ye_filters_clear) { _, _ ->
                viewModel.filter.value = viewModel.filter.value.copy(
                    ratings = emptySet(), resolutions = emptySet(), genres = emptySet()
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showTuneMenu(anchor: View) {
        val sorts = listOf(
            R.string.ye_sort_newest to (com.youki.engine.library.SortBy.DATE to true),
            R.string.ye_sort_oldest to (com.youki.engine.library.SortBy.DATE to false),
            R.string.ye_sort_name_az to (com.youki.engine.library.SortBy.NAME to false),
            R.string.ye_sort_name_za to (com.youki.engine.library.SortBy.NAME to true),
            R.string.ye_sort_largest to (com.youki.engine.library.SortBy.SIZE to true),
            R.string.ye_sort_smallest to (com.youki.engine.library.SortBy.SIZE to false)
        )
        val f = viewModel.filter.value
        val popup = androidx.appcompat.widget.PopupMenu(this, anchor)
        sorts.forEachIndexed { i, (label, _) -> popup.menu.add(1, i, i, label) }
        popup.menu.setGroupCheckable(1, true, true)
        sorts.indexOfFirst { it.second.first == f.sort && it.second.second == f.descending }
            .takeIf { it >= 0 }?.let { popup.menu.findItem(it)?.isChecked = true }
        popup.setOnMenuItemClickListener { item ->
            val (sort, desc) = sorts[item.itemId].second
            viewModel.setSort(sort, desc)
            true
        }
        popup.show()
    }

    /** One button: each tap goes to the next tile size (S, M, L). */
    private fun bindSizeToggle() {
        val prefs = getSharedPreferences("library", MODE_PRIVATE)
        val chip = findViewById<com.google.android.material.chip.Chip>(R.id.lw_chip_size)
        val labels = listOf("S", "M", "L")
        chip.text = labels[prefs.getInt("cardSize", 1).coerceIn(0, 2)]
        chip.setOnClickListener {
            val next = (prefs.getInt("cardSize", 1) + 1) % 3
            prefs.edit().putInt("cardSize", next).apply()
            chip.text = labels[next]
            gridLayoutManager.spanCount = calculateSpanCount()
        }
    }

    private fun bindFilters() {
        bindSizeToggle()
        findViewById<View>(R.id.lw_chip_tune).setOnClickListener { showTuneMenu(it) }
        val filtersChip = findViewById<com.google.android.material.chip.Chip>(R.id.lw_chip_filters)
        filtersChip.setOnClickListener { showFilters() }
        viewModel.filter.onEach { f ->
            val n = f.ratings.size + f.resolutions.size + f.genres.size
            filtersChip.text = if (n == 0) getString(R.string.ye_filters) else getString(R.string.ye_filters) + " ($n)"
        }.launchIn(lifecycleScope)
        val search = findViewById<androidx.appcompat.widget.SearchView>(R.id.lw_search)
        search.setOnQueryTextListener(object : androidx.appcompat.widget.SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean { search.clearFocus(); return true }
            override fun onQueryTextChange(newText: String?): Boolean {
                viewModel.filter.value = viewModel.filter.value.copy(search = newText.orEmpty())
                return true
            }
        })
        // The activity may be recreated while the ViewModel keeps its filter.
        search.setQuery(viewModel.filter.value.search, false)

        val types = mapOf(
            R.id.lw_chip_video to WallpaperType.VIDEO, R.id.lw_chip_scene to WallpaperType.SCENE,
            R.id.lw_chip_web to WallpaperType.WEB, R.id.lw_chip_image to WallpaperType.IMAGE
        )
        val favChip = findViewById<com.google.android.material.chip.Chip>(R.id.lw_chip_fav)
        types.forEach { (id, type) ->
            findViewById<com.google.android.material.chip.Chip>(id).apply {
                isChecked = type in viewModel.filter.value.types
                setOnCheckedChangeListener { _, on ->
                    val f = viewModel.filter.value
                    viewModel.filter.value = f.copy(types = if (on) f.types + type else f.types - type)
                }
            }
        }
        favChip.isChecked = viewModel.filter.value.favoritesOnly
        favChip.setOnCheckedChangeListener { _, on ->
            viewModel.filter.value = viewModel.filter.value.copy(favoritesOnly = on)
        }
    }

    private fun observeState() {
        viewModel.visible.onEach { list ->
            adapter.submitList(list)
            supportActionBar?.subtitle = getString(R.string.ye_status_count, list.size)
            findViewById<View>(R.id.lw_empty_state).visibility =
                if (list.isEmpty()) View.VISIBLE else View.GONE
            updateEmptyReason()
            // Wallpapers exist but the filter hides them all.
            if (list.isEmpty() && viewModel.videos.value.isNotEmpty())
                findViewById<TextView>(R.id.lw_empty_text).setText(R.string.ye_lib_no_match)
        }.launchIn(lifecycleScope)

        viewModel.isLoading.onEach { loading ->
            findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.lw_swipe_refresh)
                .isRefreshing = loading
        }.launchIn(lifecycleScope)

        viewModel.errorMessage.onEach { msg ->
            if (msg != null) Snackbar.make(findViewById(R.id.lw_grid), msg, Snackbar.LENGTH_SHORT).show()
        }.launchIn(lifecycleScope)

        viewModel.assignedUris.onEach { adapter.notifyDataSetChanged() }.launchIn(lifecycleScope)
    }

    private fun openEditor(video: VideoFile) {
        startActivity(Intent(this, EditorActivity::class.java).apply {
            putExtra(EditorActivity.EXTRA_VIDEO_URI, video.uri)
            putExtra(EditorActivity.EXTRA_VIDEO_NAME, video.displayName)
        })
    }

    /** Share: the original wallpaper, or a Youki package (wallpaper + all its settings + overlays). */
    private fun showShareDialog(video: VideoFile) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_share_title)
            .setItems(arrayOf(getString(R.string.ye_share_original), getString(R.string.ye_share_youki))) { _, which ->
                doShare(video, asPackage = which == 1)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun doShare(video: VideoFile, asPackage: Boolean) {
        val grid = findViewById<View>(R.id.lw_grid)
        // an unpacked-later package can't be shared as a wallpaper yet → unpack it first
        withReady(video) { ready ->
            Snackbar.make(grid, R.string.ye_share_preparing, Snackbar.LENGTH_SHORT).show()
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val f = try {
                    if (asPackage) com.youki.engine.livewallpaper.data.YoukiPackage.export(this@GalleryActivity, ready.uri, ready.displayName)
                    else com.youki.engine.livewallpaper.data.YoukiPackage.exportOriginal(this@GalleryActivity, ready.uri, ready.displayName)
                } catch (e: Throwable) {
                    com.youki.engine.crash.CrashReporter.logNonFatal(this@GalleryActivity, "Gallery.share", e); null
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    if (f == null) Snackbar.make(grid, R.string.ye_share_failed, Snackbar.LENGTH_LONG).show() else sendFile(f)
                }
            }
        }
    }

    private fun sendFile(f: java.io.File) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.provider", f)
            val mime = when (f.extension.lowercase()) {
                "mp4" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "mov" -> "video/quicktime"
                "gif" -> "image/gif"; "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"
                "zip", "youki" -> "application/zip"
                else -> "*/*"
            }
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                getString(R.string.ye_share_title)))
        } catch (e: Throwable) {
            com.youki.engine.crash.CrashReporter.logNonFatal(this, "Gallery.sendFile", e)
            Snackbar.make(findViewById(R.id.lw_grid), R.string.ye_share_failed, Snackbar.LENGTH_LONG).show()
        }
    }

    private var detailsSheet: android.app.Dialog? = null

    /** Wallpaper details: slides from the bottom on phones, from the side on wide screens. */
    private fun showDetails(video: VideoFile) {
        detailsSheet?.dismiss()
        val view = layoutInflater.inflate(R.layout.sheet_wallpaper, null)

        // 840dp and wider: a permanent pane beside the grid, so you can click through wallpapers.
        if (resources.configuration.screenWidthDp >= 840 && resources.configuration.screenHeightDp >= 500) {
            val pane = findViewById<android.widget.FrameLayout>(R.id.lw_detail_pane)
            pane.removeAllViews(); pane.addView(view); pane.visibility = View.VISIBLE
            populateDetails(view, video, close = {}, refresh = { showDetails(video) })
            return
        }

        val sheet: android.app.Dialog =
            if (resources.configuration.screenWidthDp >= 600) {
                com.google.android.material.sidesheet.SideSheetDialog(this).apply { setContentView(view) }
            } else {
                com.google.android.material.bottomsheet.BottomSheetDialog(this).apply {
                    setContentView(view)
                    behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
                    behavior.skipCollapsed = true
                }
            }
        populateDetails(view, video, close = { sheet.dismiss() }, refresh = {})
        sheet.setOnDismissListener { if (detailsSheet === sheet) detailsSheet = null }
        detailsSheet = sheet
        sheet.show()
    }

    /** Fills the details view (sheet or pane). [close] runs before an action; [refresh] redraws after a change. */
    private fun populateDetails(view: View, video: VideoFile, close: () -> Unit, refresh: () -> Unit) {
        view.findViewById<TextView>(R.id.sheet_title).text = Uri.decode(video.displayName)
        view.findViewById<TextView>(R.id.sheet_type).setText(GalleryAdapter.typeLabel(video.uri))
        val preview = if (com.youki.engine.livewallpaper.we.WeSupport.isProject(video.uri))
            com.youki.engine.livewallpaper.we.WeStore.previewFile(video.uri)
        else com.youki.engine.livewallpaper.data.WallpaperData.previewFor(this, video.uri)
        view.findViewById<android.widget.ImageView>(R.id.sheet_preview)
            .load(preview ?: Uri.parse(video.uri), imageLoader) { videoFrameMillis(500) }

        bindProperties(view, video)

        // Try the new native engine on this scene without touching the wallpaper itself.
        val sceneDir = if (com.youki.engine.livewallpaper.we.WeSupport.isProject(video.uri))
            com.youki.engine.livewallpaper.we.WeSupport.projectDir(video.uri) else null
        if (sceneDir != null && com.youki.engine.engine.NativeEngine.load(this)) {
            view.findViewById<View>(R.id.sheet_native).apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    startActivity(
                        Intent(this@GalleryActivity, com.youki.engine.engine.NativePreviewActivity::class.java)
                            .putExtra(com.youki.engine.engine.NativePreviewActivity.EXTRA_SCENE, sceneDir.absolutePath)
                    )
                }
            }
        }

        fun action(id: Int, run: () -> Unit) =
            view.findViewById<View>(id).setOnClickListener { close(); run() }
        action(R.id.sheet_apply) { withReady(video) { applyFromGallery(it) } }
        action(R.id.sheet_edit) { withReady(video) { openEditor(it) } }
        action(R.id.sheet_folder) { chooseFolder(video) }
        action(R.id.sheet_more) { showQuickActions(video) }
        action(R.id.sheet_fav) { viewModel.toggleFavorite(video.uri); refresh() }
        view.findViewById<TextView>(R.id.sheet_fav)
            .setText(if (viewModel.isFavorite(video.uri)) R.string.ye_lib_unfavorite else R.string.ye_lib_favorite)
    }

    /** Sound, speed and alignment, saved straight into the wallpaper's settings (both orientations). */
    private fun bindProperties(view: View, video: VideoFile) {
        val repo = com.youki.engine.livewallpaper.data.WallpaperConfigRepository.get(this)
        val audio = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.sheet_audio)
        val speed = view.findViewById<com.google.android.material.slider.Slider>(R.id.sheet_speed)
        val speedLabel = view.findViewById<TextView>(R.id.sheet_speed_label)
        val align = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.sheet_align)
        val aligns = mapOf(R.id.sheet_align_cover to "COVER", R.id.sheet_align_fit to "FIT", R.id.sheet_align_stretch to "STRETCH")
        fun label(v: Float) { speedLabel.text = getString(R.string.ye_props_speed, v) }

        lifecycleScope.launch {
            var cfg = repo.get(video.uri)
            fun save(next: com.youki.engine.livewallpaper.data.WallpaperConfig) {
                cfg = next
                lifecycleScope.launch { repo.save(next) }
            }
            audio.isChecked = !cfg.muted
            // the slider only accepts exact steps of 0.25
            speed.value = (Math.round(cfg.playbackSpeed / 0.25f) * 0.25f).coerceIn(0.25f, 3f)
            label(speed.value)
            aligns.entries.firstOrNull { it.value == cfg.scaleMode }?.let { align.check(it.key) }  // FREE stays unchecked

            audio.setOnCheckedChangeListener { _, on -> save(cfg.copy(muted = !on, mutedLandscape = !on)) }
            speed.addOnChangeListener { _, value, fromUser ->
                label(value)
                if (fromUser) save(cfg.copy(playbackSpeed = value, playbackSpeedLandscape = value))
            }
            align.setOnCheckedStateChangeListener { _, ids ->
                val mode = ids.firstOrNull()?.let { aligns[it] } ?: return@setOnCheckedStateChangeListener
                if (mode != cfg.scaleMode) save(cfg.copy(scaleMode = mode))
            }
        }
    }

    private fun showQuickActions(video: VideoFile) {
        MaterialAlertDialogBuilder(this)
            .setTitle(video.displayName)
            .setItems(arrayOf(
                getString(R.string.lw_apply),
                getString(R.string.lw_editor_title),
                getString(R.string.ye_info_title),
                getString(R.string.ye_share),
                getString(R.string.lw_delete),
                getString(if (viewModel.isFavorite(video.uri)) R.string.ye_lib_unfavorite else R.string.ye_lib_favorite)
            )) { _, which ->
                when (which) {
                    0 -> withReady(video) { applyFromGallery(it) }
                    1 -> withReady(video) { openEditor(it) }
                    2 -> showInfo(video)
                    3 -> showShareDialog(video)
                    4 -> confirmDelete(video)
                    5 -> viewModel.toggleFavorite(video.uri)
                }
            }.show()
    }

    /**
     * Info about one wallpaper: picture, name, folder, format, duration, size.
     * Portrait → bottom sheet. Landscape → a panel that slides in from the side
     * (picture on top, the details under it).
     */
    private fun showInfo(video: VideoFile) {
        val content = layoutInflater.inflate(R.layout.dialog_video_info, null)
        val isWe = com.youki.engine.livewallpaper.we.WeSupport.isProject(video.uri)
        val path = Uri.parse(video.uri).path.orEmpty()
        val file = java.io.File(path)

        content.findViewById<TextView>(R.id.info_name).text = video.displayName
        content.findViewById<TextView>(R.id.info_folder).text =
            (if (isWe) file.parentFile?.parentFile else file.parentFile)?.absolutePath
                ?: getString(R.string.ye_info_none)

        val ext = file.extension.uppercase()
        val weType = if (isWe) com.youki.engine.livewallpaper.we.WeProject.read(file.parentFile ?: file)?.type else null
        content.findViewById<TextView>(R.id.info_format).text = when {
            isWe -> "Wallpaper Engine" + (weType?.let { " ($it)" } ?: "")
            ext.isNotEmpty() -> ext
            else -> getString(R.string.ye_info_none)
        }

        val size = if (isWe) (file.parentFile?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L)
                   else video.sizeBytes
        content.findViewById<TextView>(R.id.info_size).text =
            if (size > 0) android.text.format.Formatter.formatFileSize(this, size) else getString(R.string.ye_info_none)

        val durationView = content.findViewById<TextView>(R.id.info_duration)
        durationView.text = getString(R.string.ye_info_none)
        val isStill = ext in setOf("GIF", "PNG", "JPG", "JPEG", "WEBP", "BMP", "HEIC")
        if (isStill) {
            durationView.text = getString(R.string.ye_info_image)
        } else if (!isWe) {
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val ms = try {
                    val r = android.media.MediaMetadataRetriever()
                    try {
                        r.setDataSource(path)
                        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    } finally { r.release() }
                } catch (_: Throwable) { null }
                if (ms != null) {
                    val t = ms / 1000
                    val text = if (t >= 3600) String.format("%d:%02d:%02d", t / 3600, (t % 3600) / 60, t % 60)
                               else String.format("%d:%02d", t / 60, t % 60)
                    launch(kotlinx.coroutines.Dispatchers.Main) { durationView.text = text }
                }
            }
        }

        val thumb = content.findViewById<ImageView>(R.id.info_thumb)
        val wePreview = if (isWe) com.youki.engine.livewallpaper.we.WeStore.previewFile(video.uri) else null
        thumb.load(wePreview ?: Uri.parse(video.uri), imageLoader) {
            crossfade(true)
            videoFrameMillis(500)
            placeholder(R.drawable.ic_movie)
            error(R.drawable.ic_movie)
        }

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            val dialog = android.app.Dialog(this, R.style.YoukiSideSheet)
            val panel = android.widget.FrameLayout(this).apply {
                setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                    this, com.google.android.material.R.attr.colorSurface))
                addView(content)
            }
            dialog.setContentView(panel)
            dialog.window?.apply {
                setGravity(android.view.Gravity.END)
                setLayout((resources.displayMetrics.density * 340).toInt(), android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            }
            dialog.setCanceledOnTouchOutside(true)
            dialog.show()
        } else {
            val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
            sheet.setContentView(content)
            sheet.show()
        }
    }

    /**
     * Apply from the gallery. First wallpaper → all 4 slots; later ones → "which slots?" list
     * (see SlotPicker). Then:
     *  • Youki is already the system live wallpaper → the DB write is enough, the running
     *    service picks it up (see WallpaperConfigRepository's cross-process broadcast).
     *  • It is NOT (first time, or the user switched to another wallpaper) → writing the DB
     *    alone changes nothing visible, so open the system "set live wallpaper" screen.
     */
    private fun applyFromGallery(video: VideoFile) {
        com.youki.engine.livewallpaper.ui.SlotPicker.apply(this, lifecycleScope, video.uri) { slots ->
            if (!WallpaperDestination.needsSystemScreen(this, slots)) {
                Snackbar.make(findViewById(R.id.lw_grid), R.string.lw_applied, Snackbar.LENGTH_SHORT).show()
            } else if (!WallpaperDestination.openPicker(this)) {
                Snackbar.make(findViewById(R.id.lw_grid), R.string.lw_apply_unsupported, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /** Back from the system wallpaper screen → say what the system actually applied. */
    private fun reportDetectedDestination() {
        if (!WallpaperDestination.reportPending) return
        WallpaperDestination.reportPending = false
        val text = getString(
            R.string.ye_detected,
            WallpaperDestination.describe(this, WallpaperDestination.detect(this))
        )
        Snackbar.make(findViewById(R.id.lw_grid), text, Snackbar.LENGTH_LONG).show()
    }

    private fun confirmDelete(video: VideoFile) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.lw_delete)
            .setMessage(video.displayName)
            .setPositiveButton(R.string.lw_delete) { _, _ -> viewModel.deleteVideo(video) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }
}
