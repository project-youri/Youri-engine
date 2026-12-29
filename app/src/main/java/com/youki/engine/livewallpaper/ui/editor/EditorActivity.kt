package com.youki.engine.livewallpaper.ui.editor

import com.youki.engine.activities.BaseActivity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.viewModels
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import com.google.android.material.snackbar.Snackbar
import com.jaredrummler.android.colorpicker.ColorPickerDialogListener
import com.youki.engine.R
import com.youki.engine.livewallpaper.data.WallpaperConfig
import com.youki.engine.livewallpaper.engine.VideoEngine
import com.youki.engine.livewallpaper.service.YoukiGLWallpaperService
import com.youki.engine.livewallpaper.ui.gallery.GalleryAdapter
import com.youki.engine.livewallpaper.ui.gallery.GalleryViewModel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.onEach

/**
 * EditorActivity — container and customization screen (Phase 6, Part 2).
 *
 * Flow:
 *   1. Receives videoUri from GalleryActivity.
 *   2. Loads/creates a WallpaperConfig via EditorViewModel.
 *   3. Runs [VideoEngine] locally (separate from the actual wallpaper service)
 *      and passes it to the same [WallpaperGLRenderer] used by the Service.
 *   4. Any slider change is reflected immediately in the preview (the exact
 *      same rendering engine).
 *   5. The "Apply" button saves to Room and activates this video as the
 *      actual live wallpaper.
 *
 * [ColorPickerDialogListener] is implemented here specifically (not in
 * UnifiedEditorFragment) because com.jaredrummler.android.colorpicker.ColorPickerDialog
 * internally looks up the listener via `getActivity() as? ColorPickerDialogListener`
 * (confirmed in the library's own source), not via the parent fragment — if it
 * were only implemented on the fragment, the library would throw an
 * IllegalStateException when the dialog is actually opened.
 *
 * ── ADAPTIVE LAYOUT (single XML, two independent groups) ──
 * activity_lw_editor.xml contains BOTH original stable designs at once,
 * each in its own top-level FrameLayout (ed_portrait_group / ed_landscape_group),
 * both starting as GONE. applyOrientationLayout() decides which one is VISIBLE
 * by comparing the actual current width vs height of ed_root — taller than
 * wide → portrait group (fullscreen preview + drag sheet), wider than tall →
 * landscape group (video grid | preview+settings column) — exactly the same
 * rule Android itself used to pick layout/ vs layout-land/, just evaluated
 * live so it reacts instantly to real rotation, folding, or multi-window
 * resizing without recreating the Activity.
 *
 * FIX (glitch/freeze opening the Editor, esp. on mid/low-end devices): each
 * group used to declare its OWN WallpaperPreviewView directly in the XML
 * (ed_preview_portrait AND ed_preview_landscape) — two separate
 * GLSurfaceViews sitting in the tree at the same time, one merely
 * visibility=GONE. GONE only skips measure/layout/draw; it does NOT stop
 * GLSurfaceView.onAttachedToWindow() from firing, which spins up a real GL
 * thread + EGL context immediately once the view is inflated. So every time
 * the Editor opened, TWO full GL contexts were created and left rendering
 * simultaneously in the background — double the GPU/memory pressure of what
 * was actually shown, which is exactly what presents as a glitch/freeze on
 * weaker hardware. The fix: only two empty *containers*
 * (ed_preview_container_portrait / ed_preview_container_landscape) live in
 * the XML now. A single [WallpaperPreviewView] is created once in code and
 * moved (re-parented) into whichever container is active — see
 * moveSharedPreviewInto(). Never more than one GL context exists at a time.
 */
class EditorActivity : BaseActivity(), ColorPickerDialogListener {

    private val viewModel: EditorViewModel by viewModels()
    /** Powers ed_land_video_grid (landscape group only) — the same
     *  GalleryViewModel used on the main gallery screen, so any recently
     *  imported video shows up here too with no duplicated logic. */
    private val galleryViewModel: GalleryViewModel by viewModels()

    /** Whichever group (portrait/landscape) is currently active — set inside
     *  applyOrientationLayout() before any other setup function runs, so
     *  every other function below can rely on it instead of re-deriving it. */
    private var isLandscapeGroupActive = false

    /** The single shared preview surface, created once in [onCreate] and
     *  re-parented into whichever container (ed_preview_container_portrait
     *  or ed_preview_container_landscape) matches the active group — see
     *  moveSharedPreviewInto(). Exactly one GLSurfaceView/EGL context exists
     *  for the lifetime of this Activity, never two. */
    private lateinit var previewView: WallpaperPreviewView
    private lateinit var freeGestureOverlay: FreeGestureOverlay
    private lateinit var freeHint: android.widget.TextView
    private lateinit var videoEngine: VideoEngine

    // ── Portrait-group-only state (drag sheet) ──
    private var editorSheet: android.widget.LinearLayout? = null
    /** The minimum height the sheet always stays visible at (handle only), preventing it from
     *  disappearing completely so the user can't bring it back */
    private var sheetMinVisiblePx = 0f
    /** Maximum downward offset (= total sheet height minus the minimum visible height) */
    private var sheetMaxTranslationY = 0f

    private var videoUri: String = ""
    /** The first touch in Free mode hides the hint, and it doesn't reappear for this session */
    private var freeHintDismissed = false

    /**
     * Determines the current screen orientation (portrait/landscape) from the
     * actual resource configuration, not from intermediate pixel dimensions —
     * this matches exactly what Android itself decides to display, and stays
     * correct even before any GL Surface measurement. Used for
     * audioPlaybackFor() (separate portrait/landscape audio settings) — kept
     * independent from which UI group is currently shown.
     */
    /** Which layout the overlay controls edit: portrait and landscape each keep their own. */
    fun isLandscapeNow(): Boolean = currentOrientation == WallpaperConfig.Orientation.LANDSCAPE

    private val currentOrientation: WallpaperConfig.Orientation
        get() = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            WallpaperConfig.Orientation.LANDSCAPE else WallpaperConfig.Orientation.PORTRAIT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lw_editor)

        // dead black screen with no reaction when opening the Editor — fixed below:
        // the old check `intent.getStringExtra(EXTRA_VIDEO_URI) ?: run { finish(); return }`
        // only caught a *missing* extra (null). If the extra was present but
        // blank/invalid (e.g. "" from a stale/deleted file, a race in the
        // caller, or a malformed content:// URI), videoUri became "" and the
        // Activity carried on: setContentView() had already drawn an empty
        // shell, then VideoEngine/ExoPlayer silently failed to prepare a
        // player for an empty URI with no visible error — exactly the "black
        // screen, no crash, no reaction" symptom. We now also reject a blank
        // URI, and — critically — actually tell the user why we're bailing
        // out instead of finishing silently, so it doesn't look frozen/dead.
        val uriExtra = intent.getStringExtra(EXTRA_VIDEO_URI)
        if (uriExtra.isNullOrBlank()) {
            android.widget.Toast.makeText(
                this, R.string.lw_editor_invalid_video, android.widget.Toast.LENGTH_SHORT
            ).show()
            finish()
            return
        }
        videoUri = uriExtra
        val videoName = intent.getStringExtra(EXTRA_VIDEO_NAME) ?: ""

        videoEngine = VideoEngine(this)
        videoEngine.bufferSizer = { w, h -> previewView.renderer.setVideoBufferSize(w, h) }

        // Bug fix — glitch/freeze — duplicate GL contexts. create the ONE shared
        // preview surface here, once, instead of letting each group's XML
        // inflate its own copy. It starts unparented; moveSharedPreviewInto()
        // attaches it to whichever container is active as soon as
        // bindPortraitGroup()/bindLandscapeGroup() runs.
        previewView = WallpaperPreviewView(this)

        // observeConfig() reads previewView, which only exists after the
        // first bindPortraitGroup()/bindLandscapeGroup() call inside
        // applyOrientationLayout() — and that first call happens
        // asynchronously (waits for ed_root's first real layout pass, see
        // its kdoc). Passing it as a callback here guarantees observeConfig()
        // only starts once previewView is actually initialized, instead of
        // racing it.
        applyOrientationLayout(videoName, onFirstBind = {
            // Note: the previously used setupTabs() (ViewPager2 +
            // TabLayoutMediator) has been fully removed. UnifiedEditorFragment
            // (a single scrollable list instead of separate tabs) is added
            // programmatically via attachUnifiedFragment() — see its kdoc for
            // why it isn't declared via android:name on the XML container.
            observeConfig()
            viewModel.load(videoUri)
        })
    }

    /**
     * The single entry point deciding which of the two independent groups
     * (ed_portrait_group / ed_landscape_group) is shown, and wiring up every
     * view reference + listener for that group only. Re-run automatically
     * whenever ed_root's actual measured size changes shape (portrait vs
     * landscape), via a persistent addOnLayoutChangeListener — no Activity
     * recreation, no separate resource file.
     */
    private fun applyOrientationLayout(videoName: String, onFirstBind: () -> Unit) {
        val root = findViewById<android.view.View>(R.id.ed_root)

        var lastWasLandscape: Boolean? = null
        var firstBindDone = false

        fun setupForCurrentShape() {
            val w = root.width
            val h = root.height
            if (w <= 0 || h <= 0) return // not measured yet — wait for next pass
            val isLandscape = w > h
            if (isLandscape == lastWasLandscape) return // shape unchanged, nothing to do
            lastWasLandscape = isLandscape
            isLandscapeGroupActive = isLandscape
            // Portrait and landscape each have their own visualizer: show the right one right away.
            if (::previewView.isInitialized) syncPreviewVisualizer(viewModel.config.value.visualizerFor(
                if (isLandscape) WallpaperConfig.Orientation.LANDSCAPE else WallpaperConfig.Orientation.PORTRAIT))

            if (isLandscape) {
                bindLandscapeGroup(videoName)
            } else {
                bindPortraitGroup(videoName)
            }

            if (!firstBindDone) {
                firstBindDone = true
                onFirstBind()
            }
        }

        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val newShapeIsLandscape = (right - left) > (bottom - top)
            val oldShapeIsLandscape = (oldRight - oldLeft) > (oldBottom - oldTop)
            if (newShapeIsLandscape != oldShapeIsLandscape || lastWasLandscape == null) {
                setupForCurrentShape()
            }
        }
        root.post { setupForCurrentShape() }
    }

    /**
     * Activates ed_portrait_group: fullscreen preview + hand-draggable
     * settings sheet on top. Mirrors the original stable portrait design
     * 1:1 — no aspect-ratio container, no percentage sizing, direct
     * full-area touch.
     */
    private fun bindPortraitGroup(videoName: String) {
        // Tablets held upright: keep the settings sheet a comfortable width, centred.
        findViewById<android.view.View>(R.id.ed_sheet)?.let { sheet ->
            val max = (640 * resources.displayMetrics.density).toInt()
            (sheet.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
                if (resources.displayMetrics.widthPixels > max) {
                    lp.width = max
                    lp.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
                } else lp.width = android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                sheet.layoutParams = lp
            }
        }
        findViewById<android.view.View>(R.id.ed_portrait_group).visibility = android.view.View.VISIBLE
        findViewById<android.view.View>(R.id.ed_landscape_group).visibility = android.view.View.GONE

        setSupportActionBar(findViewById(R.id.ed_toolbar_portrait))
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.ed_toolbar_portrait)
            .setNavigationOnClickListener { finish() }
        supportActionBar?.title = videoName.ifBlank { getString(R.string.lw_editor_title) }

        moveSharedPreviewInto(R.id.ed_preview_container_portrait)
        freeGestureOverlay = findViewById(R.id.ed_free_gesture_overlay_portrait)
        freeHint = findViewById(R.id.ed_free_hint_portrait)
        freeHint.setOnClickListener { freeHintDismissed = true; freeHint.visibility = android.view.View.GONE }   // tap the hint = got it

        bindPreviewSurface()
        attachUnifiedFragment(R.id.ed_unified_fragment_portrait)
        setupBottomSheet()
        setupFreeGestures()

        findViewById<android.view.View>(R.id.ed_fab_apply_portrait).setOnClickListener {
            applyWithSlots(R.id.ed_fab_apply_portrait)
        }
    }

    /**
     * Activates ed_landscape_group: left video grid + right column with a
     * full-width preview (match_parent, no percentage/cropping) and settings
     * below it. Mirrors the original stable landscape design 1:1.
     */
    private fun bindLandscapeGroup(videoName: String) {
        findViewById<android.view.View>(R.id.ed_landscape_group).visibility = android.view.View.VISIBLE
        findViewById<android.view.View>(R.id.ed_portrait_group).visibility = android.view.View.GONE

        setSupportActionBar(findViewById(R.id.ed_toolbar_landscape))
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.ed_toolbar_landscape)
            .setNavigationOnClickListener { finish() }
        supportActionBar?.title = videoName.ifBlank { getString(R.string.lw_editor_title) }

        moveSharedPreviewInto(R.id.ed_preview_container_landscape)
        freeGestureOverlay = findViewById(R.id.ed_free_gesture_overlay_landscape)
        freeHint = findViewById(R.id.ed_free_hint_landscape)
        freeHint.setOnClickListener { freeHintDismissed = true; freeHint.visibility = android.view.View.GONE }   // tap the hint = got it

        bindPreviewSurface()
        attachUnifiedFragment(R.id.ed_unified_fragment_landscape)
        setupLandscapeVideoGrid()
        setupLandscapeTabs()
        applyLandscapePreviewRatio()
        // Large screens: the settings panel needs less share, the preview gets the rest.
        if (resources.configuration.screenWidthDp >= 840) {
            val panel = findViewById<android.view.View>(R.id.ed_land_tabs).parent as android.view.View
            (panel.layoutParams as? android.widget.LinearLayout.LayoutParams)?.let { it.weight = 0.34f; panel.layoutParams = it }
        }
        setupFreeGestures()

        findViewById<android.view.View>(R.id.ed_fab_apply_landscape).setOnClickListener {
            applyWithSlots(R.id.ed_fab_apply_landscape)
        }
    }

    /**
     * Re-parents the single shared [previewView] into [containerId] (either
     * ed_preview_container_portrait or ed_preview_container_landscape),
     * removing it from wherever it currently sits first.
     *
     * This is the actual fix for the duplicate-GL-context glitch: a
     * GLSurfaceView only exists once, ever, for this Activity's lifetime.
     * Moving it via removeView()+addView() does NOT tear down or recreate
     * its EGL context/GL thread (that only happens on onPause/onResume via
     * GLSurfaceView's own lifecycle) — it's a plain ViewGroup reparent, so
     * switching groups (e.g. rotating the device) stays just as instant as
     * it was when each group had its own instance, but without ever paying
     * for two GL contexts at once.
     */
    private fun moveSharedPreviewInto(containerId: Int) {
        (previewView.parent as? android.view.ViewGroup)?.removeView(previewView)
        findViewById<android.widget.FrameLayout>(containerId).addView(
            previewView,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    /**
     * Adds a single [UnifiedEditorFragment] instance into [containerId] (a
     * plain FrameLayout, not an auto-inflating FragmentContainerView), first
     * removing any previous instance from the other group's container. This
     * guarantees only ONE UnifiedEditorFragment is ever alive at a time —
     * critical because it observes the shared [EditorViewModel] directly, so
     * two simultaneous instances (one per group, both created automatically
     * if the XML declared android:name on both FragmentContainerViews) would
     * both react to every config change at once, one of them invisibly in
     * the background. Reusing a single fragment instance across a group
     * switch (rather than replacing it every time) also avoids rebuilding
     * its whole view hierarchy — and any related flicker — on every
     * portrait/landscape flip.
     */
    private fun attachUnifiedFragment(containerId: Int) {
        val fm = supportFragmentManager
        val existing = fm.findFragmentByTag(UNIFIED_FRAGMENT_TAG)

        if (existing != null && existing.view?.parent?.let { (it as? android.view.View)?.id } == containerId) {
            // Already attached to the correct container (e.g. re-entrant
            // call for the same group) — nothing to do.
            return
        }

        fm.commitNow {
            if (existing != null) remove(existing)
            add(containerId, UnifiedEditorFragment::class.java, null, UNIFIED_FRAGMENT_TAG)
        }
    }

    /**
     * Wires the currently active previewView (whichever group just bound it)
     * to VideoEngine — same mechanism as before, just extracted into a
     * shared helper since both groups need it identically.
     *
     * FIX (Freeze — GLSurfaceView EGL Context Recreation): this callback
     * fires every time GLSurfaceView recreates its EGL context (after every
     * onResume(), a group switch, returning from settings...). Each time,
     * VideoEngine must be rebound to the new Surface — otherwise ExoPlayer
     * keeps writing to an old Surface that the new GL thread doesn't read
     * from.
     */
    private fun bindPreviewSurface() {
        previewView.setOnSurfaceReady { surface ->
            if (startWeIfProject(videoUri)) return@setOnSurfaceReady
            val audio = viewModel.config.value.audioPlaybackFor(currentOrientation)
            videoEngine.prepare(
                videoUri = videoUri,
                outputSurface = surface,
                muted = true,
                playbackSpeed = audio.speed,
                audioPitch = audio.pitch,
                onSizeChanged = { w, h ->
                    previewView.renderer.updateVideoSize(w, h)
                    viewModel.videoSize.value = w to h
                    previewView.requestRender()
                }
            )
        }
    }

    /**
     * The left column in the landscape group: a video grid (the exact same
     * [GalleryAdapter] used on the main gallery screen, with no duplicated
     * logic). Tapping another video here **does not open a new screen** — it
     * immediately swaps the previewed video within the same EditorActivity
     * (reusing the same VideoEngine/Renderer), exactly like the reference
     * "Browse Wallpapers" behavior where the list and the preview always
     * share the same window.
     *
     * Column width itself stays flexible (0dp + weight in the XML, no fixed
     * dp) and the grid's own span count is recalculated live from its actual
     * measured width — more columns appear automatically as the window gets
     * wider (desktop/tablet use), instead of a fixed count wasting space or
     * crowding thumbnails. No fixed empty edges: padding is small and fixed,
     * the flexible part is the column/grid sizing itself.
     */
    private var landscapeTab = 0              // 0 = Settings (the default), 1 = Wallpapers
    private var landscapeTabsReady = false

    /**
     * Left panel of the landscape editor = two tabs: Settings (default) and Wallpapers.
     * Replaces the old layout where the wallpaper grid took the whole left column and the
     * settings were squeezed under the preview.
     */
    private fun setupLandscapeTabs() {
        val tabs = findViewById<com.google.android.material.tabs.TabLayout>(R.id.ed_land_tabs)
        val settings = findViewById<android.view.View>(R.id.ed_unified_fragment_landscape)
        val grid = findViewById<android.view.View>(R.id.ed_land_video_grid)

        fun show(index: Int) {
            landscapeTab = index
            settings.visibility = if (index == 0) android.view.View.VISIBLE else android.view.View.GONE
            grid.visibility = if (index == 1) android.view.View.VISIBLE else android.view.View.GONE
        }

        if (!landscapeTabsReady) {   // this bind can run again (orientation change) — add tabs/listener once
            landscapeTabsReady = true
            tabs.addTab(tabs.newTab().setText(R.string.ye_settings))
            tabs.addTab(tabs.newTab().setText(R.string.ye_tab_wallpapers))
            tabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) { show(tab.position) }
                override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
                override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            })
        }
        tabs.getTabAt(landscapeTab)?.select()
        show(landscapeTab)
    }

    /** The landscape preview uses the device's real screen shape (centered, never stretched). */
    private fun applyLandscapePreviewRatio() {
        val box = findViewById<AspectRatioFrameLayout>(R.id.ed_preview_container)
        val (sw, sh) = com.youki.engine.utils.ScreenMetrics.realSize(this)
        box.ratioWidth = maxOf(sw, sh).toFloat()
        box.ratioHeight = minOf(sw, sh).toFloat().coerceAtLeast(1f)
        box.requestLayout()
    }

    private fun setupLandscapeVideoGrid() {
        val grid = findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.ed_land_video_grid)

        val imageLoader = ImageLoader.Builder(this)
            .components { add(VideoFrameDecoder.Factory()) }
            .build()

        val adapter = GalleryAdapter(
            imageLoader = imageLoader,
            isActive = { it == videoUri }, // "active" here means: the video currently previewed in this editor
            onClick = { video ->
                if (video.uri != videoUri) switchPreviewedVideo(video.uri, video.displayName)
            },
            onLongClick = { /* No context menu in this compact context — delete/rename stays on the main gallery screen only */ }
        )

        // Dynamic span count: calculate based on the grid's actual width so
        // columns increase automatically as space allows, instead of a fixed
        // count that wastes space on wide windows or crowds a narrow one.
        // Each thumbnail is at least 120dp wide.
        val minColumnWidthPx = (120 * resources.displayMetrics.density).toInt()
        val layoutManager = GridLayoutManager(this, 2) // start with 2, updated after measure
        grid.layoutManager = layoutManager

        grid.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val gridWidth = right - left
            if (gridWidth > 0) {
                val spanCount = (gridWidth / minColumnWidthPx).coerceAtLeast(1)
                if (layoutManager.spanCount != spanCount) {
                    layoutManager.spanCount = spanCount
                }
            }
        }

        grid.adapter = adapter

        galleryViewModel.videos.onEach { adapter.submitList(it) }.launchIn(lifecycleScope)
    }

    /**
     * Switches the currently previewed video without recreating the Activity —
     * loads the WallpaperConfig for the new video (or a fresh default one if
     * none exists) via the same [EditorViewModel.load], then re-prepares
     * [VideoEngine] on the existing Surface (no need to wait for
     * onSurfaceReady again).
     */
    private fun switchPreviewedVideo(newUri: String, newName: String) {
        videoUri = newUri
        supportActionBar?.title = newName.ifBlank { getString(R.string.lw_editor_title) }
        viewModel.load(newUri)

        if (startWeIfProject(newUri)) return
        val surface = videoEngine.currentSurface ?: return
        val audio = viewModel.config.value.audioPlaybackFor(currentOrientation)
        videoEngine.prepare(
            videoUri = newUri,
            outputSurface = surface,
            muted = true,
            playbackSpeed = audio.speed,
            audioPitch = audio.pitch,
            onSizeChanged = { w, h ->
                previewView.renderer.updateVideoSize(w, h)
                    viewModel.videoSize.value = w to h
                previewView.requestRender()
            }
        )
    }

    /**
     * Formally asks Android to activate [YoukiGLWallpaperService] as the
     * current live wallpaper.
     *
     * Not always called anymore: Android (a security decision from Google
     * itself, with no official API to bypass it) forces the system
     * confirmation screen every time ACTION_CHANGE_LIVE_WALLPAPER is
     * explicitly requested — regardless of anything the app does. But this
     * Intent is really only needed once: to activate
     * [YoukiGLWallpaperService] as the current live wallpaper for the first
     * time (or if the user has temporarily switched it to another app). If
     * it's already the currently active wallpaper (the common case: the user
     * is tweaking settings/switching videos within the same app and presses
     * "Apply" repeatedly), then saving to Room alone is enough — the already
     * running Service watches observeActive() and picks up any change
     * immediately (a new videoUri or new settings), so there's no need
     * whatsoever to re-"set" a wallpaper that's already active. See
     * WallpaperDestination.needsSystemScreen().
     *
     * [anchorViewId] is whichever FAB (portrait or landscape group) triggered
     * this, used only to anchor the Snackbar to a currently-visible view.
     */
    /** Apply button: save → (first time: all 4 slots / later: ask which slots) → system screen if needed. */
    private fun applyWithSlots(anchorViewId: Int) {
        viewModel.saveThen {
            com.youki.engine.livewallpaper.ui.SlotPicker.apply(this, lifecycleScope, videoUri) { slots ->
                requestSetLiveWallpaper(anchorViewId, slots)
            }
        }
    }

    private fun requestSetLiveWallpaper(anchorViewId: Int, slots: Set<com.youki.engine.livewallpaper.data.WallpaperSlot>) {
        if (!com.youki.engine.livewallpaper.ui.WallpaperDestination.needsSystemScreen(this, slots)) {
            // The service is already running and watching the database —
            // saving to Room (which already happened before this function was
            // called, see applyWallpaper) is enough on its own for the change
            // to take effect immediately, with no Intent or system screen needed.
            // No finish() here on purpose: the user stays inside the editor
            // and can keep adjusting and pressing "Apply" repeatedly, without
            // being forced back to the main gallery list after every tap —
            // this is a deliberate difference from the first-time path below
            // (which finishes the screen after returning from the system
            // screen, since that case really is an "initial setup" that
            // deserves returning to the list).
            Snackbar.make(findViewById(anchorViewId), R.string.lw_applied, Snackbar.LENGTH_SHORT).show()
            return
        }

        val intent = com.youki.engine.livewallpaper.ui.WallpaperDestination.changeIntent(this)
        if (intent.resolveActivity(packageManager) != null) {
            com.youki.engine.livewallpaper.ui.WallpaperDestination.reportPending = true   // Gallery says what was detected
            setWallpaperLauncher.launch(intent)
        } else {
            // Some devices (rarely) don't support this Intent — fallback
            try {
                startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
            } catch (e: Exception) {
                Snackbar.make(
                    findViewById(anchorViewId),
                    R.string.lw_apply_unsupported,
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }
    }

    /**
     * Back from the system "set live wallpaper" screen (confirmed or cancelled). The Gallery tells the
     * user what the system actually applied (WallpaperDestination.detect), so we just return to it.
     */
    private val setWallpaperLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
            // Returns here whether the user confirmed or canceled from the
            // Android system screen — the data is already saved to the DB
            // from applyWallpaper, we're just notifying the user.
            val anchor = if (isLandscapeGroupActive) R.id.ed_fab_apply_landscape else R.id.ed_fab_apply_portrait
            Snackbar.make(findViewById(anchor), R.string.lw_applied, Snackbar.LENGTH_SHORT).show()
            finish()
        }

    /**
     * Builds manual sheet dragging via an [android.view.View.OnTouchListener]
     * on the handle only, instead of
     * [com.google.android.material.bottomsheet.BottomSheetBehavior]. See the
     * full explanation for this replacement in the comment in
     * activity_lw_editor.xml above the ed_sheet element — in short:
     * BottomSheetBehavior structurally always "settles" into one of only 3
     * fixed states when the finger is lifted, and there's no official setting
     * to disable this. Here translationY is updated directly 1:1 with the
     * finger position, and stays exactly where the user left it with no
     * automatic "jump" — full freedom between 0 (the sheet fully open from
     * the top of the screen) and sheetMaxTranslationY (the sheet nearly
     * hidden, only the handle visible).
     *
     * Portrait-group-only — the landscape group has no ed_sheet/ed_drag_handle
     * at all, since there's enough room to show settings fixed below the
     * preview without needing to partially hide it.
     */
    private fun setupBottomSheet() {
        val sheet = findViewById<android.widget.LinearLayout>(R.id.ed_sheet)
        editorSheet = sheet
        val dragHandle = findViewById<android.view.View>(R.id.ed_drag_handle)
        val root = findViewById<android.view.View>(R.id.ed_root)

        // The minimum that stays visible = the handle's height alone (~32dp),
        // actually computed after the first layout pass instead of an assumed
        // dp value, so it stays accurate on any screen density.
        dragHandle.post {
            sheetMinVisiblePx = dragHandle.height.toFloat().coerceAtLeast(1f)
        }

        // Minimum movement threshold (the same system setting every Android UI
        // uses to distinguish incidental touch/tap from a real drag)
        val touchSlopPx = android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat()

        var dragStartRawY = 0f
        var dragStartTranslationY = 0f
        /** The max (absolute) distance the finger moved during this touch — used to distinguish a tap from a real drag */
        var maxMovementDuringTouch = 0f

        dragHandle.setOnTouchListener { v, event ->
            val currentSheet = editorSheet ?: return@setOnTouchListener false
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    dragStartRawY = event.rawY
                    dragStartTranslationY = currentSheet.translationY
                    maxMovementDuringTouch = 0f
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    // sheetMaxTranslationY is recomputed here (not just once)
                    // because it depends on the sheet's actual current height,
                    // which changes as UnifiedEditorFragment's content changes
                    // (e.g. Free mode sections appearing/disappearing
                    // previously), so the maximum stays correct at all times.
                    sheetMaxTranslationY =
                        (currentSheet.height - sheetMinVisiblePx).coerceAtLeast(0f)

                    val deltaY = event.rawY - dragStartRawY
                    maxMovementDuringTouch = maxOf(maxMovementDuringTouch, kotlin.math.abs(deltaY))

                    // Bug fix — excessive sensitivity — any touch used to raise the
                    // whole sheet.
                    // We only actually move the sheet once the movement
                    // exceeds the touch slop threshold. Before this fix, every
                    // movement, however small, was applied immediately to
                    // translationY, so any slight finger tremor "felt too
                    // sensitive." Now the actual drag only starts once this
                    // small threshold is exceeded (the same behavior as any
                    // standard RecyclerView/ScrollView on Android).
                    if (maxMovementDuringTouch > touchSlopPx) {
                        val newTranslationY =
                            (dragStartTranslationY + deltaY).coerceIn(0f, sheetMaxTranslationY)
                        applySheetY(currentSheet, newTranslationY)
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    // The core fix: performClick() (which triggers the
                    // automatic open/collapse toggle via onClickListener
                    // below) is only called if the total movement during this
                    // touch didn't exceed the threshold — i.e. it was really
                    // a "tap" and not a drag. Previously it was called
                    // unconditionally every time, so any real drag was
                    // automatically followed by a full animate() jump on top
                    // of the manual movement the user had just made — which
                    // is exactly what looked like "it jumps all the way up
                    // even though I tried to hold it at a certain position."
                    if (maxMovementDuringTouch <= touchSlopPx) {
                        v.performClick()
                    } else if (sheetMaxTranslationY > 0f) {
                        saveSheetFraction(currentSheet.translationY / sheetMaxTranslationY)
                    }
                    true
                }
                else -> false
            }
        }

        // A simple tap (without dragging) on the handle: toggle between fully
        // open and collapsed, as a quick alternative for anyone who doesn't
        // want to drag manually every time.
        dragHandle.setOnClickListener {
            val currentSheet = editorSheet ?: return@setOnClickListener
            sheetMaxTranslationY = (currentSheet.height - sheetMinVisiblePx).coerceAtLeast(0f)
            val isMostlyOpen = currentSheet.translationY < sheetMaxTranslationY / 2f
            val from = currentSheet.translationY
            val to = if (isMostlyOpen) sheetMaxTranslationY else 0f
            android.animation.ValueAnimator.ofFloat(from, to).apply {
                duration = 220L
                addUpdateListener { applySheetY(currentSheet, it.animatedValue as Float) }
                start()
            }
            if (sheetMaxTranslationY > 0f) saveSheetFraction(to / sheetMaxTranslationY)
        }

        // Start where the user last left the sheet (nothing is forced). First launch: 55% down.
        root.post {
            val currentSheet = editorSheet ?: return@post
            sheetMaxTranslationY = (currentSheet.height - sheetMinVisiblePx).coerceAtLeast(0f)
            applySheetY(currentSheet, sheetMaxTranslationY * loadSheetFraction())
        }

        // If the available height changes (rotation, split-screen) keep the sheet inside the screen.
        sheet.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                val max = ((bottom - top) - sheetMinVisiblePx).coerceAtLeast(0f)
                sheetMaxTranslationY = max
                v.post { applySheetY(v, v.translationY.coerceIn(0f, max)) }
            }
        }
    }

    /**
     * Moves the sheet AND shrinks its inner area by the same amount.
     *
     * The sheet is match_parent tall and slid down with translationY, so before this its scroll
     * area kept its full height — the bottom part of the list sat below the screen edge and the
     * last items could never be scrolled into view unless the sheet was dragged fully open.
     * Padding the sheet's bottom by the offset makes the scroll area exactly the visible part,
     * so the LAST item is reachable at ANY height.
     */
    private fun applySheetY(sheet: android.view.View, y: Float) {
        sheet.translationY = y
        val pad = y.toInt()
        if (sheet.paddingBottom != pad) sheet.setPadding(0, 0, 0, pad)
    }

    private fun saveSheetFraction(f: Float) {
        getSharedPreferences("youki_engine_prefs", MODE_PRIVATE).edit()
            .putFloat("editor_sheet_fraction", f.coerceIn(0f, 1f)).apply()
    }

    private fun loadSheetFraction(): Float =
        getSharedPreferences("youki_engine_prefs", MODE_PRIVATE).getFloat("editor_sheet_fraction", 0.55f)

    /** Lets the preview react to the phone's tilt too, so "React to motion" can be tried before applying. */
    private val motionPreview by lazy {
        com.youki.engine.livewallpaper.gl.MotionController(this, previewView.renderer) { previewView.requestRender() }
    }

    /** Any settings change (from any tab) updates the Renderer directly + ExoPlayer speed/pitch */
    private fun observeConfig() {
        selectedLayer.onEach { updateFreeOverlayVisibility(viewModel.config.value) }.launchIn(lifecycleScope)
        // keep the preview rendering while an overlay animates (rain, GIF, clock) – a still photo would not redraw by itself
        lifecycleScope.launch {
            while (true) {
                val ms = previewView.renderer.overlayFrameMs
                kotlinx.coroutines.delay(if (ms > 0) ms else 300L)
                if (ms > 0) previewView.requestRender()
            }
        }
        viewModel.config.onEach { config ->
            previewView.renderer.updateConfig(config)
            motionPreview.update(config.extras.motion.mode, true, config.extras.motion.sensitivity)
            syncPreviewVisualizer(config.visualizerFor(currentOrientation))
            // Fully decoupled from landscape: the preview applies the
            // speed/pitch for the current orientation only — the same read
            // source used by the actual service (audioPlaybackFor), so
            // there's no difference between what the user sees in the
            // preview and what will actually run on the live wallpaper.
            val audio = config.audioPlaybackFor(currentOrientation)
            videoEngine.setSpeed(audio.speed)
            videoEngine.setPitch(audio.pitch)
            previewView.requestRender()
            updateFreeOverlayVisibility(config)
        }.launchIn(lifecycleScope)
    }

    /**
     * Wires [FreeGestureOverlay] to [WallpaperConfig] updates in Free mode.
     *
     * Every movement delta (drag/pinch/rotate) is translated directly into
     * scale/translate/rotation values for the current screen orientation
     * (portrait/landscape) only — with no intermediate slider. The current
     * values are read from the live [EditorViewModel.config] so movements
     * accumulate correctly on top of each other (rather than on top of an old
     * value stored locally that may have drifted), and are written only to
     * the current orientation's field set — so an edit in portrait never
     * leaks into landscape and vice versa.
     */
    private fun setupFreeGestures() {
        setupVizBarsOverlay()
        setupWidgetBoxOverlay()
        freeGestureOverlay.onGestureStateChanged = { active ->
            if (active && !freeHintDismissed) {
                freeHintDismissed = true
                freeHint.visibility = android.view.View.GONE
            }
        }

        freeGestureOverlay.onGesture = { dx, dy, scaleFactor, rotationDeltaDeg ->
          val layerId = selectedLayer.value
          if (layerId != null) {
            // move / resize / rotate the selected overlay (x, y are fractions of the screen, y from the top)
            viewModel.update { cfg ->
                cfg.copy(extras = cfg.extras.copy(overlays = cfg.extras.overlays.map {
                    if (it.id != layerId) it else it.withLayout(isLandscapeNow()) { l -> l.copy(
                        x = (l.x + dx).coerceIn(-0.5f, 1.5f), y = (l.y + dy).coerceIn(-0.5f, 1.5f),
                        scale = (l.scale * scaleFactor).coerceIn(0.05f, 8f), rotation = l.rotation + rotationDeltaDeg) }
                }))
            }
          } else if (vizGestureMode) {
            // Two fingers move/scale the audio bars (rotation doesn't apply to them)
            viewModel.update { it.updateViz(currentOrientation) { v -> v.moved(currentOrientation, dx, dy, scaleFactor) } }
          } else {
            viewModel.updateFreeTransform(currentOrientation) { current ->
                // Min/max bounds prevent shrinking the video to a point or
                // enlarging it so much it escapes the screen entirely
                val newScaleX = (current.scaleX * scaleFactor).coerceIn(ProMath.MIN_SCALE, ProMath.MAX_SCALE)
                val newScaleY = (current.scaleY * scaleFactor).coerceIn(ProMath.MIN_SCALE, ProMath.MAX_SCALE)
                val newTranslateX = (current.translateX + dx).coerceIn(-1f, 1f)
                // FIX: dy on Android is positive = downward, but in OpenGL
                // positive = upward → we invert it
                val newTranslateY = (current.translateY - dy).coerceIn(-1f, 1f)
                var newRotation = (current.rotationDeg + rotationDeltaDeg) % 360f
                if (newRotation < 0f) newRotation += 360f

                current.copy(
                    scaleX = newScaleX,
                    scaleY = newScaleY,
                    translateX = newTranslateX,
                    translateY = newTranslateY,
                    rotationDeg = newRotation
                )
            }
          }
        }
    }

    // Wallpaper Engine scene / web projects are drawn by their own engine in the preview.
    private val weEditor by lazy {
        com.youki.engine.livewallpaper.we.WeController(this, previewView.renderer) { previewView.requestRender() }
    }

    /** The Wallpaper Engine project being previewed (null for an ordinary video) — feeds the Extension section. */
    val weProject = kotlinx.coroutines.flow.MutableStateFlow<com.youki.engine.livewallpaper.we.WeProject?>(null)

    /** Set by the Extension section: receives (colour property index, ARGB colour). */
    var extColorListener: ((Int, Int) -> Unit)? = null

    fun reloadWeProject() {
        weProject.value = com.youki.engine.livewallpaper.we.WeSupport.projectDir(videoUri)
            ?.let { com.youki.engine.livewallpaper.we.WeProject.read(it) }
    }

    /** @return true when [uri] is a WE project (and it was started); false = play it as a video. */
    private fun startWeIfProject(uri: String): Boolean {
        if (com.youki.engine.livewallpaper.we.WeSupport.isImage(uri)) {              // photo / GIF
            weProject.value = null
            videoEngine.release()
            previewView.renderer.updateVideoSize(0, 0)
            com.youki.engine.livewallpaper.we.WeSupport.imageFile(uri)?.let { weEditor.startImage(it) }
            return true
        }
        if (!com.youki.engine.livewallpaper.we.WeSupport.isProject(uri)) { weEditor.stop(); weProject.value = null; return false }
        weProject.value = com.youki.engine.livewallpaper.we.WeSupport.projectDir(uri)
            ?.let { com.youki.engine.livewallpaper.we.WeProject.read(it) }
        videoEngine.release()
        previewView.renderer.updateVideoSize(0, 0)
        viewModel.videoSize.value = 1920 to 1080
        com.youki.engine.livewallpaper.we.WeSupport.projectDir(uri)?.let {
            weEditor.start(java.io.File(it, "project.json"))
        }
        return true
    }

    // ── Free rows: select / move / resize / rotate each row by hand ─────────────────
    private var vizBarsOverlay: VizBarsOverlay? = null
    private var vizTool = VizBarsOverlay.Tool.MOVE

    /** Id of the row being edited in the FREE layout (-1 = none). The editor panel observes it. */
    val selectedVizBar = kotlinx.coroutines.flow.MutableStateFlow(-1)

    fun setVizTool(t: VizBarsOverlay.Tool) {
        vizTool = t
        vizBarsOverlay?.tool = t
    }

    // ── Real widgets: edge handles to change width / height (the widget is laid out again, not stretched) ──
    private var widgetBoxOverlay: WidgetBoxOverlay? = null

    private fun setupWidgetBoxOverlay() {
        widgetBoxOverlay?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        val parent = freeGestureOverlay.parent as? android.view.ViewGroup ?: return
        val overlay = WidgetBoxOverlay(this).apply { visibility = android.view.View.GONE }
        val lp = if (parent is android.widget.FrameLayout)
            android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        else android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        // above the gesture layer (and the bars layer), so a touch on a handle reaches it first
        val top = maxOf(parent.indexOfChild(freeGestureOverlay), vizBarsOverlay?.let { parent.indexOfChild(it) } ?: -1)
        parent.addView(overlay, top + 1, lp)
        widgetBoxOverlay = overlay
        overlay.onBox = { id, bw, bh, nx, ny ->
            viewModel.update { cfg ->
                cfg.copy(extras = cfg.extras.copy(overlays = cfg.extras.overlays.map {
                    if (it.id != id) it else it.withLayout(isLandscapeNow()) { l -> l.copy(boxW = bw.coerceIn(0.05f, 4f), boxH = bh.coerceIn(0.05f, 6f),
                        x = nx.coerceIn(-0.5f, 1.5f), y = ny.coerceIn(-0.5f, 1.5f)) }
                }))
            }
        }
    }

    private fun setupVizBarsOverlay() {
        vizBarsOverlay?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        val parent = freeGestureOverlay.parent as? android.view.ViewGroup ?: return
        val overlay = VizBarsOverlay(this).apply { visibility = android.view.View.GONE; tool = vizTool }
        val lp = if (parent is android.widget.FrameLayout)
            android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        else android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        parent.addView(overlay, parent.indexOfChild(freeGestureOverlay) + 1, lp)
        vizBarsOverlay = overlay

        overlay.onSelect = { id -> selectedVizBar.value = id; overlay.selectedId = id }
        overlay.onMove = { id, dx, dyUp ->
            viewModel.update { c ->
                c.updateViz(currentOrientation) { v -> v.updateRow(id) { r ->
                    r.copy(x = (r.x + dx).coerceIn(-0.5f, 1.5f), y = (r.y + dyUp).coerceIn(-0.5f, 1.5f))
                } }
            }
        }
        overlay.onResize = { id, lf, hf ->
            val max = com.youki.engine.livewallpaper.data.VizRow.MAX_SIZE_PX
            viewModel.update { c ->
                c.updateViz(currentOrientation) { v -> v.updateRow(id) { r ->
                    r.copy(
                        lengthPx = (r.lengthPx * lf).toInt().coerceIn(1, max),
                        heightPx = (r.heightPx * hf).toInt().coerceIn(1, max)
                    )
                } }
            }
        }
        overlay.onRotate = { id, delta ->
            viewModel.update { c ->
                c.updateViz(currentOrientation) { v -> v.updateRow(id) { r ->
                    r.copy(rotationDeg = com.youki.engine.livewallpaper.data.VizRow.normDeg(r.rotationDeg + delta))
                } }
            }
        }
        overlay.onAddAt = { x, y -> addVizRow(x, y) }
    }

    /** Adds a row (at the given spot, or a little above the selected one) and selects it. */
    fun addVizRow(x: Float? = null, y: Float? = null) {
        val v = viewModel.config.value.visualizerFor(currentOrientation)
        if (v.rows.size >= com.youki.engine.livewallpaper.data.VisualizerSettings.MAX_ROWS) return
        val ref = v.rows.firstOrNull { it.id == selectedVizBar.value } ?: v.rows.lastOrNull()
        val id = v.nextRowId()
        val row = com.youki.engine.livewallpaper.data.VizRow(
            id = id,
            x = (x ?: ref?.x ?: 0.5f).coerceIn(0.02f, 0.98f),
            y = (y ?: ((ref?.y ?: 0.1f) + 0.12f)).coerceIn(0.02f, 0.98f),
            count = ref?.count ?: 24,
            lengthPx = ref?.lengthPx ?: 600,
            heightPx = ref?.heightPx ?: 300,
            gapPx = ref?.gapPx ?: 6,
            rotationDeg = ref?.rotationDeg ?: 0f
        )
        viewModel.update { it.updateViz(currentOrientation) { v -> v.copy(rows = v.rows + row) } }
        selectedVizBar.value = id
        vizBarsOverlay?.selectedId = id
    }

    fun deleteSelectedVizRow() {
        val id = selectedVizBar.value
        if (id < 0) return
        viewModel.update { it.updateViz(currentOrientation) { v -> v.copy(rows = v.rows.filter { r -> r.id != id }) } }
        selectedVizBar.value = -1
        vizBarsOverlay?.selectedId = -1
    }

    fun clearVizRows() {
        viewModel.update { it.updateViz(currentOrientation) { v -> v.copy(rows = emptyList()) } }
        selectedVizBar.value = -1
        vizBarsOverlay?.selectedId = -1
    }

    // ── Audio visualizer in the preview ─────────────────────────────────────────

    // Picture shown through the bars (song cover / user image) in the preview.
    private val vizFill by lazy {
        com.youki.engine.livewallpaper.engine.VisualizerFillSource(this) {
            previewView.renderer.setVisualizerFill(it)
            previewView.requestRender()
        }
    }
    private var vizNoNotifToastShown = false

    private val audioViz = com.youki.engine.livewallpaper.engine.AudioVisualizerEngine()
    /** The overlay (effect / GIF / widget) whose position two-finger gestures edit right now, or null. */
    val selectedLayer = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** Automatic: while the visualizer is on, two fingers on the preview move the BARS (no switch any more). */
    private val vizGestureMode: Boolean get() = viewModel.config.value.visualizerFor(currentOrientation).enabled
    private var vizDemo = true              // synthetic motion, so the shape can be judged in silence
    private var vizNoAudioToastShown = false

    fun setVizDemo(on: Boolean) {
        vizDemo = on
        if (!::previewView.isInitialized) return        // same restore-time case; applied later
        audioViz.stop()
        syncPreviewVisualizer(viewModel.config.value.visualizerFor(currentOrientation))
    }

    private fun syncPreviewVisualizer(v: com.youki.engine.livewallpaper.data.VisualizerSettings) {
        audioViz.configure(v.bandCount, v.sensitivity, v.smoothing)
        audioViz.onLevels = {
            previewView.renderer.visualizerLevels = audioViz.levels
            previewView.requestRender()
        }
        if (!vizFill.sync(v) && !vizNoNotifToastShown) {
            vizNoNotifToastShown = true
            android.widget.Toast.makeText(this, R.string.ye_viz_no_notif, android.widget.Toast.LENGTH_LONG).show()
        }
        if (!v.enabled) { audioViz.stop(); return }
        if (audioViz.isRunning) return
        audioViz.demo = vizDemo
        if (!audioViz.start(this)) {
            // No audio access (permission / this phone) → show demo motion and say why, once.
            audioViz.demo = true
            audioViz.start(this)
            if (!vizNoAudioToastShown) {
                vizNoAudioToastShown = true
                android.widget.Toast.makeText(this, R.string.ye_viz_no_audio, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Shows/hides the Free touch overlay + its hint based on the current scaling mode */
    private fun updateFreeOverlayVisibility(config: WallpaperConfig) {
        if (!::freeGestureOverlay.isInitialized || !::freeHint.isInitialized) return
        val isFree = config.scaleMode == WallpaperConfig.ScaleMode.FREE.name
        // The overlay is also needed while the user is placing the visualizer by hand.
        val viz = config.visualizerFor(currentOrientation)
        val barsEdit = vizGestureMode && viz.enabled && viz.isFree       // per-bar editing layer
        freeGestureOverlay.visibility =
            if (isFree || (vizGestureMode && !barsEdit) || selectedLayer.value != null) android.view.View.VISIBLE else android.view.View.GONE
        vizBarsOverlay?.let {
            it.rows = viz.rows
            it.screenW = previewView.renderer.screenWidth.coerceAtLeast(1)
            it.screenH = previewView.renderer.screenHeight.coerceAtLeast(1)
            it.pxScale = previewView.renderer.vizPxScale()
            it.selectedId = selectedVizBar.value
            it.visibility = if (barsEdit) android.view.View.VISIBLE else android.view.View.GONE
        }
        freeHint.visibility = if (isFree && !freeHintDismissed) android.view.View.VISIBLE else android.view.View.GONE
        widgetBoxOverlay?.let { ov ->
            val sel = selectedLayer.value
            val land = isLandscapeNow()
            val w = if (!config.extras.effectsOn(land)) null else config.extras.overlays.firstOrNull { it.id == sel && it.kind == "appwidget" && it.resolved(land).visible }
            ov.item = w?.resolved(isLandscapeNow())      // the handles show THIS orientation's box
            ov.visibility = if (w != null) android.view.View.VISIBLE else android.view.View.GONE
        }
    }

    override fun onPause() {
        super.onPause()
        audioViz.stop()                  // never keep listening to the audio in the background
        vizFill.stop()
        if (::previewView.isInitialized) weEditor.setVisible(false)
        videoEngine.pause()
        previewView.onPause()
    }

    override fun onResume() {
        super.onResume()
        previewView.onResume()
        if (::previewView.isInitialized) weEditor.setVisible(true)
        videoEngine.resume()
        syncPreviewVisualizer(viewModel.config.value.visualizerFor(currentOrientation))
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { motionPreview.release() }
        // FIX: the correct teardown order in Editor:
        //   1. Stop the video first (no new frames reach the Surface)
        //   2. Stop the GL thread by setting RENDERMODE back to
        //      WHEN_DIRTY, then one final onPause to stop the render
        //      thread for good
        //   3. Then release the renderer (safe because the GL thread has stopped)
        audioViz.stop()
        vizFill.stop()
        if (::previewView.isInitialized) weEditor.stop()
        videoEngine.release()
        previewView.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
        previewView.renderer.release()
    }

    /**
     * Called by the com.jaredrummler.android.colorpicker library when a color
     * is selected (whether via the free RGB sliders, the HSV wheel, or direct
     * Hex entry). [color] here is a full ARGB Int, ready to convert to the Hex
     * String stored in [WallpaperConfig.backgroundColor] — the same
     * "#FF000000" format originally used for the default black color value.
     */
    override fun onColorSelected(dialogId: Int, color: Int) {
        val hex = String.format("#%08X", color)
        when (dialogId) {
            COLOR_PICKER_DIALOG_ID -> viewModel.update { it.copy(backgroundColor = hex) }
            VIZ_COLOR_START_ID -> viewModel.update { it.updateViz(currentOrientation) { v -> v.copy(colorStart = hex) } }
            VIZ_COLOR_END_ID -> viewModel.update { it.updateViz(currentOrientation) { v -> v.copy(colorEnd = hex) } }
            else -> if (dialogId >= EXT_COLOR_BASE) extColorListener?.invoke(dialogId - EXT_COLOR_BASE, color)
        }
    }

    override fun onDialogDismissed(dialogId: Int) {
        // No action needed — dismissing without a selection leaves the current color as is.
    }

    companion object {
        const val EXTRA_VIDEO_URI  = "extra_video_uri"
        const val EXTRA_VIDEO_NAME = "extra_video_name"
        /** Distinguishes the background color Dialog from any other ColorPickerDialog that might be added later on this same screen */
        const val COLOR_PICKER_DIALOG_ID = 101
        /** Extension-section colour pickers use ids EXT_COLOR_BASE + property index */
        const val EXT_COLOR_BASE = 9000
        const val VIZ_COLOR_START_ID = 102
        const val VIZ_COLOR_END_ID = 103
        /** Stable tag ensuring only one UnifiedEditorFragment instance is ever
         *  attached, regardless of which group (portrait/landscape) is active. */
        private const val UNIFIED_FRAGMENT_TAG = "unified_editor_fragment"
    }
}
