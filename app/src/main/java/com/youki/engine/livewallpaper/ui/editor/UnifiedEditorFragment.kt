package com.youki.engine.livewallpaper.ui.editor

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.content.Context
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.fragment.app.Fragment
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.flow.combine
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.jaredrummler.android.colorpicker.ColorPickerDialog
import com.youki.engine.R
import com.youki.engine.livewallpaper.data.VisualizerSettings
import com.youki.engine.livewallpaper.data.WallpaperConfig
import com.google.android.material.button.MaterialButtonToggleGroup
import android.content.res.ColorStateList
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.util.Locale

/**
 * UnifiedEditorFragment — the single scrollable settings list (Wallpaper Engine
 * style), replacing the previously separate [PositionFragment] and
 * [ColorFragment] (and so [EditorPagerAdapter] and [ViewPager2]/[TabLayout] are
 * no longer used).
 *
 * ┌────────────────────────────────────────────────────────────────────────┐
 * │  Why one fragment instead of two with tabs: all fields (Alignment,     │
 * │  Background color, Brightness/Contrast/Saturation, FPS, Speed, Mute)   │
 * │  are now consecutive rows in a single vertical list (NestedScrollView),│
 * │  exactly like the reference Wallpaper Engine app — no navigating       │
 * │  between separate screens, just one simple scroll.                    │
 * │                                                                          │
 * │  "Alignment" (the screen mode Fit/Cover/Stretch/Free) is no longer 4   │
 * │  separate Chip buttons — it's now a single row showing the current     │
 * │  value, and tapping it opens                                          │
 * │  [MaterialAlertDialogBuilder.setSingleChoiceItems] (a single-choice    │
 * │  list from Material itself, the same style as Alignment in the        │
 * │  reference image).                                                     │
 * │                                                                          │
 * │  "Background color" — a circle reflecting the actual current color,    │
 * │  which opens a full [ColorPickerDialog] (free RGB/HSV + Hex) on tap —  │
 * │  fully free customization of any color, not just the fixed             │
 * │  Black/White/Blue it used to be.                                       │
 * │                                                                          │
 * │  The screen-orientation badge and the Free mode text hint were both    │
 * │  fully removed from the UI (explicit request: "remove the annoying     │
 * │  instructions") — the functional logic behind them (separating         │
 * │  portrait/landscape settings, and enabling Free touch) keeps working   │
 * │  with no change at all; only the on-screen warning text disappeared.  │
 * └────────────────────────────────────────────────────────────────────────┘
 */
class UnifiedEditorFragment : Fragment(R.layout.fragment_ed_unified) {

    private val viewModel: EditorViewModel by activityViewModels()

    // pictures / GIFs placed on top of the wallpaper (see ExtrasPanel)
    private var extrasPanel: ExtrasPanel? = null
    private val pickOverlayMediaLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) extrasPanel?.addMedia(uri)
    }
    fun pickOverlayMedia() = pickOverlayMediaLauncher.launch("image/*")

    // system widgets: the "allow?" screen and the widget's own settings screen
    private val widgetBindLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        extrasPanel?.onBindResult(it.resultCode == android.app.Activity.RESULT_OK)
    }
    private val widgetConfigLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        extrasPanel?.onConfigResult(it.resultCode == android.app.Activity.RESULT_OK)
    }
    fun launchWidgetBind(i: android.content.Intent) = widgetBindLauncher.launch(i)
    fun launchWidgetConfig(i: android.content.Intent) = widgetConfigLauncher.launch(i)

    /** Prevents a UI resync from the ViewModel from triggering listeners that would write back over themselves */
    private var isApplyingExternalState = false

    private val currentOrientation: WallpaperConfig.Orientation
        get() = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            WallpaperConfig.Orientation.LANDSCAPE else WallpaperConfig.Orientation.PORTRAIT

    /** The displayed label for each [WallpaperConfig.ScaleMode] — used in both the Alignment row and the choice list */
    private fun scaleModeLabel(mode: WallpaperConfig.ScaleMode): Int = when (mode) {
        WallpaperConfig.ScaleMode.FIT     -> R.string.lw_scale_fit
        WallpaperConfig.ScaleMode.COVER   -> R.string.lw_scale_cover
        WallpaperConfig.ScaleMode.STRETCH -> R.string.lw_scale_stretch
        WallpaperConfig.ScaleMode.FREE    -> R.string.lw_scale_free
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupProControls(view)
        setupVisualizerControls(view)

        val rowAlignment      = view.findViewById<View>(R.id.u_row_alignment)
        val alignmentValue    = view.findViewById<android.widget.TextView>(R.id.u_alignment_value)
        val bgColorSwatch     = view.findViewById<View>(R.id.u_bg_color_swatch)

        val sliderBrightness = view.findViewById<Slider>(R.id.u_slider_brightness)
        val sliderContrast   = view.findViewById<Slider>(R.id.u_slider_contrast)
        val sliderSaturation = view.findViewById<Slider>(R.id.u_slider_saturation)
        val switchColorTuning = view.findViewById<MaterialSwitch>(R.id.u_switch_color_tuning)

        // The "FPS" slider was removed from the logic: rendering now follows the
        // The old FpsLimiter-based FPS slider was removed entirely (not just
        // hidden) — see WallpaperConfig.kt's comment on the removed fpsLimit
        // field for why that implementation was genuinely broken. This is a
        // new, separate Max FPS control (u_slider_max_fps) added afterward:
        // it throttles the draw call itself rather than filtering incoming
        // video frames — see WallpaperGLEngine.maxFps's doc comment.
        val sliderSpeed  = view.findViewById<Slider>(R.id.u_slider_speed)
        val speedValue    = view.findViewById<android.widget.TextView>(R.id.u_speed_value)
        val switchMute    = view.findViewById<MaterialSwitch>(R.id.u_switch_mute)
        val sliderMaxFps  = view.findViewById<Slider>(R.id.u_slider_max_fps)
        val maxFpsValue   = view.findViewById<android.widget.TextView>(R.id.u_max_fps_value)

        // Audio pitch — a slider fully independent from speed, adjusted
        // manually by the user. Bound to an id already present in the layout
        // (see fragment_ed_unified.xml: u_slider_pitch / u_pitch_value).
        val sliderPitch  = view.findViewById<Slider>(R.id.u_slider_pitch)
        val pitchValue    = view.findViewById<android.widget.TextView>(R.id.u_pitch_value)

        val btnReset = view.findViewById<MaterialButton>(R.id.u_btn_reset)

        // The orientation badge (Portrait/Landscape) was removed from the UI per
        // an explicit request — u_orientation_label no longer exists in the XML,
        // and there's no need for any setText here. currentOrientation is still
        // used internally only, to determine which WallpaperConfig.Orientation
        // an edit applies to (see resetFreeTransform below).

        // ── Alignment: tapping the row opens a single-choice list (same style as the reference image) ──
        rowAlignment.setOnClickListener { showAlignmentPicker() }

        // ── Background color: tapping the circle opens the full Color Picker ──
        bgColorSwatch.setOnClickListener { showBackgroundColorPicker() }

        switchColorTuning.setOnCheckedChangeListener { _, checked ->
            if (!isApplyingExternalState) viewModel.update { it.copy(colorCorrectionEnabled = checked) }
        }

        // Every color slider: updates the value, and if the drag actually came
        // from the user (fromUser) and color correction wasn't enabled yet, it
        // gets enabled automatically — without this, moving the slider produces
        // no visible change on the video because the Shader ignores the values
        // entirely while colorCorrectionEnabled=false (see the Switch comment
        // above in the XML), which is exactly what looked like "it doesn't work."
        sliderBrightness.addOnChangeListener { _, v, fromUser ->
            if (fromUser) {
                viewModel.update {
                    it.copy(brightness = v, colorCorrectionEnabled = true)
                }
            }
        }
        sliderContrast.addOnChangeListener { _, v, fromUser ->
            if (fromUser) {
                viewModel.update {
                    it.copy(contrast = v, colorCorrectionEnabled = true)
                }
            }
        }
        sliderSaturation.addOnChangeListener { _, v, fromUser ->
            if (fromUser) {
                viewModel.update {
                    it.copy(saturation = v, colorCorrectionEnabled = true)
                }
            }
        }

        // Fully decoupled from landscape: speed/mute/pitch are now written via
        // withAudioPlayback(currentOrientation, ...) instead of a direct copy()
        // on a shared field — so the edit only applies to the current
        // orientation's field set (Portrait or Landscape), exactly like what
        // already happens with Free Transform via
        // resetFreeTransform/updateFreeTransform below.
        sliderSpeed.addOnChangeListener { _, v, fromUser ->
            speedValue.text = String.format(Locale.US, "%.2fx", v)
            if (fromUser) viewModel.update { cfg ->
                cfg.withAudioPlayback(currentOrientation, cfg.audioPlaybackFor(currentOrientation).copy(speed = v))
            }
        }
        sliderMaxFps.addOnChangeListener { _, v, fromUser ->
            maxFpsValue.text = if (v <= 0f) getString(R.string.lw_max_fps_uncapped)
                                else String.format(Locale.US, "%d FPS", v.toInt())
            // Global setting (not per-orientation, unlike speed/pitch/mute
            // above) — see WallpaperConfig.maxFps's own doc comment for why.
            if (fromUser) viewModel.update { cfg -> cfg.copy(maxFps = v.toInt()) }
        }
        switchMute.setOnCheckedChangeListener { _, checked ->
            if (!isApplyingExternalState) viewModel.update { cfg ->
                cfg.withAudioPlayback(currentOrientation, cfg.audioPlaybackFor(currentOrientation).copy(muted = checked))
            }
        }
        sliderPitch.addOnChangeListener { _, v, fromUser ->
            pitchValue.text = String.format(Locale.US, "%.2fx", v)
            if (fromUser) viewModel.update { cfg ->
                cfg.withAudioPlayback(currentOrientation, cfg.audioPlaybackFor(currentOrientation).copy(pitch = v))
            }
        }

        btnReset.setOnClickListener {
            viewModel.update { cfg ->
                cfg.copy(
                    scaleMode = WallpaperConfig.ScaleMode.COVER.name,
                    backgroundColor = DEFAULT_BACKGROUND_COLOR,
                    colorCorrectionEnabled = false,
                    brightness = 1f, contrast = 1f, saturation = 1f
                ).withAudioPlayback(
                    currentOrientation,
                    WallpaperConfig.AudioPlayback(speed = 1f, muted = true, pitch = 1f)
                )
            }
            viewModel.resetFreeTransform(currentOrientation)
        }

        // ── Sync the UI with the current state (when the screen opens or after a Reset) ──
        viewModel.config.onEach { config ->
            isApplyingExternalState = true

            val mode = runCatching { WallpaperConfig.ScaleMode.valueOf(config.scaleMode) }
                .getOrDefault(WallpaperConfig.ScaleMode.COVER)
            alignmentValue.setText(scaleModeLabel(mode))

            // Actually tint the circle with the current config.backgroundColor
            // (instead of the fixed black color drawn inside the drawable
            // itself), via a tint on the existing background — this preserves
            // the circular shape + thin stroke from swatch_color_black.xml, and
            // only changes the inner fill color.
            runCatching { Color.parseColor(config.backgroundColor) }.getOrNull()?.let { parsed ->
                bgColorSwatch.background?.mutate()
                    ?.setTint(parsed)
            }

            switchColorTuning.isChecked = config.colorCorrectionEnabled

            if (sliderBrightness.value != config.brightness) sliderBrightness.value = config.brightness.coerceIn(0f, 2f)
            if (sliderContrast.value != config.contrast)     sliderContrast.value   = config.contrast.coerceIn(0f, 2f)
            if (sliderSaturation.value != config.saturation) sliderSaturation.value = config.saturation.coerceIn(0f, 2f)
            if (sliderMaxFps.value != config.maxFps.toFloat()) sliderMaxFps.value = config.maxFps.toFloat().coerceIn(0f, 120f)

            // Fully decoupled from landscape: we read from
            // audioPlaybackFor(currentOrientation) instead of
            // config.playbackSpeed/muted directly, so each orientation actually
            // shows its own independent values (also updates automatically on
            // device rotation while the screen is still open, since
            // currentOrientation is read live from resources.configuration on
            // every call).
            val audio = config.audioPlaybackFor(currentOrientation)
            if (sliderSpeed.value != audio.speed) sliderSpeed.value = audio.speed.coerceIn(0.25f, 3f)
            speedValue.text = String.format(Locale.US, "%.2fx", audio.speed)
            switchMute.isChecked = audio.muted
            if (sliderPitch.value != audio.pitch) sliderPitch.value = audio.pitch.coerceIn(0.5f, 2f)
            pitchValue.text = String.format(Locale.US, "%.2fx", audio.pitch)

            isApplyingExternalState = false
        }.launchIn(viewLifecycleOwner.lifecycleScope)
    }

    /**
     * The Alignment mode picker — replaces 4 separate Chip buttons with a single
     * Material choice list (the same [MaterialAlertDialogBuilder] component
     * already used elsewhere in other screens via [R.style.DialogTheme]),
     * matching the "Alignment → Cover" style from the reference Wallpaper Engine image.
     */
    /** Ignores a second tap while a dialog is opening/open — stacking them is what crashed. */
    private var lastDialogOpenAt = 0L
    private fun canOpenDialog(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDialogOpenAt < 800L) return false
        lastDialogOpenAt = now
        return isAdded && !parentFragmentManager.isStateSaved
    }

    private var alignmentDialog: androidx.appcompat.app.AlertDialog? = null

    private fun showAlignmentPicker() {
        if (!canOpenDialog() || alignmentDialog?.isShowing == true) return
        val modes = WallpaperConfig.ScaleMode.entries.toTypedArray()
        val labels = modes.map { getString(scaleModeLabel(it)) }.toTypedArray()
        val currentMode = runCatching { WallpaperConfig.ScaleMode.valueOf(viewModel.config.value.scaleMode) }
            .getOrDefault(WallpaperConfig.ScaleMode.COVER)
        val checkedIndex = modes.indexOf(currentMode).coerceAtLeast(0)

        alignmentDialog = MaterialAlertDialogBuilder(requireContext(), R.style.DialogTheme)
            .setTitle(R.string.lw_alignment)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                viewModel.update { it.copy(scaleMode = modes[which].name) }
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Opens [ColorPickerDialog] to customize the live wallpaper's background color.
     *
     * FIX: now uses [ColorPickerDialog.TYPE_PRESETS] instead of TYPE_CUSTOM —
     * this is exactly the ready-made "color system" the user requested (a grid of
     * [ColorPickerDialog.MATERIAL_COLORS], 19 ready-made Material colors to pick
     * with one tap), instead of opening a free RGB/HSV screen directly every
     * time. The "Custom" button built into the presets screen itself (enabled
     * via setAllowCustom(true)) stays available for anyone who wants a color
     * outside the ready-made grid, so no functionality is lost.
     */
    private fun showBackgroundColorPicker() {
        if (!canOpenDialog()) return
        // The library adds its dialog with a fixed tag: a 2nd show() while the 1st is still being
        // added throws "Fragment already added" → crash. Skip if it's already there.
        if (requireActivity().supportFragmentManager.findFragmentByTag("color_dialog") != null) return
        val currentColor = runCatching { Color.parseColor(viewModel.config.value.backgroundColor) }
            .getOrDefault(Color.BLACK)

        ColorPickerDialog.newBuilder()
            .setColor(currentColor)
            .setDialogId(EditorActivity.COLOR_PICKER_DIALOG_ID)
            .setDialogType(ColorPickerDialog.TYPE_PRESETS)
            .setShowAlphaSlider(false)
            .setAllowPresets(true)
            .setAllowCustom(true)
            .show(requireActivity())
    }


    // ─────────────────────────────────────────────────────────────────────
    //  Audio visualizer (flat bars) — every size is an exact number in px
    // ─────────────────────────────────────────────────────────────────────

    private var vizApplying = false

    /** System picker for the picture shown through the bars; we keep read access to it permanently. */
    private val pickVizImage = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && isAdded) {
            try {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Throwable) { }
            updateViz { it.copy(imageUri = uri.toString(), fillMode = VisualizerSettings.FILL_IMAGE) }
        }
    }

    private fun updateViz(transform: (VisualizerSettings) -> VisualizerSettings) {
        if (vizApplying) return
        viewModel.update { it.updateViz(currentOrientation, transform) }
    }

    private fun setupVisualizerControls(view: View) {
        val activity = requireActivity() as EditorActivity

        view.findViewById<MaterialSwitch>(R.id.u_viz_enable)
            .setOnCheckedChangeListener { _, on -> updateViz { it.copy(enabled = on) } }

        // Numbers: commit when the keyboard's Done is pressed or the field loses focus.
        fun bindInt(id: Int, min: Int, max: Int, apply: (VisualizerSettings, Int) -> VisualizerSettings) {
            val edit = view.findViewById<TextInputEditText>(id)
            fun commit() {
                if (!isAdded) return
                val v = edit.text?.toString()?.trim()?.toIntOrNull()
                if (v == null) { refreshViz(view); return }          // empty / invalid → show the real value again
                updateViz { apply(it, v.coerceIn(min, max)) }
            }
            edit.setOnEditorActionListener { tv, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    commit()
                    tv.clearFocus()
                    (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .hideSoftInputFromWindow(tv.windowToken, 0)
                    true
                } else false
            }
            edit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commit() }
        }
        bindInt(R.id.u_viz_count, 1, VisualizerSettings.MAX_BARS) { s, v -> s.copy(barCount = v) }
        bindInt(R.id.u_viz_bar_width, 1, 400) { s, v -> s.copy(barWidthPx = v) }
        bindInt(R.id.u_viz_gap, 0, 200) { s, v -> s.copy(gapPx = v) }
        bindInt(R.id.u_viz_max_h, 10, 3000) { s, v -> s.copy(maxHeightPx = v) }
        bindInt(R.id.u_viz_min_h, 0, 500) { s, v -> s.copy(minHeightPx = v) }
        bindInt(R.id.u_viz_edge, 0, 3000) { s, v -> s.copy(edgeDistancePx = v) }

        view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_placement)
            .addOnButtonCheckedListener { _, id, checked ->
                if (checked) updateViz {
                    it.copy(placement = when (id) {
                        R.id.u_viz_place_top -> VisualizerSettings.PLACEMENT_TOP
                        R.id.u_viz_place_both -> VisualizerSettings.PLACEMENT_BOTH
                        else -> VisualizerSettings.PLACEMENT_BOTTOM
                    })
                }
            }
        view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_mode)
            .addOnButtonCheckedListener { _, id, checked ->
                if (checked) updateViz {
                    it.copy(colorMode = if (id == R.id.u_viz_mode_solid)
                        VisualizerSettings.COLOR_SOLID else VisualizerSettings.COLOR_GRADIENT)
                }
            }

        view.findViewById<View>(R.id.u_viz_color_start).setOnClickListener {
            showVizColorPicker(EditorActivity.VIZ_COLOR_START_ID, viewModel.config.value.visualizerFor(currentOrientation).colorStart)
        }
        view.findViewById<View>(R.id.u_viz_color_end).setOnClickListener {
            showVizColorPicker(EditorActivity.VIZ_COLOR_END_ID, viewModel.config.value.visualizerFor(currentOrientation).colorEnd)
        }

        view.findViewById<Slider>(R.id.u_viz_opacity).addOnChangeListener { _, v, fromUser ->
            if (fromUser) updateViz { it.copy(opacity = v) }
        }
        view.findViewById<Slider>(R.id.u_viz_sensitivity).addOnChangeListener { _, v, fromUser ->
            if (fromUser) updateViz { it.copy(sensitivity = v) }
        }
        view.findViewById<Slider>(R.id.u_viz_smoothing).addOnChangeListener { _, v, fromUser ->
            if (fromUser) updateViz { it.copy(smoothing = v) }
        }

        view.findViewById<View>(R.id.u_viz_reset_pos).setOnClickListener {
            updateViz { it.withPlacement(currentOrientation, VisualizerSettings.Placement(0f, 0f, 1f)) }
        }


        // ── Layout: Grid ↔ Free, and merging ──────────────────────────────────
        view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_layout)
            .addOnButtonCheckedListener { _, id, checked ->
                if (checked) updateViz {
                    it.copy(layout = if (id == R.id.u_viz_layout_free)
                        VisualizerSettings.LAYOUT_FREE else VisualizerSettings.LAYOUT_GRID)
                }
            }
        view.findViewById<MaterialSwitch>(R.id.u_viz_merge)
            .setOnCheckedChangeListener { _, on -> updateViz { it.copy(merge = on) } }
        view.findViewById<MaterialSwitch>(R.id.u_viz_reflect)
            .setOnCheckedChangeListener { _, on -> updateViz { it.copy(reflect = on) } }
        view.findViewById<MaterialSwitch>(R.id.u_viz_mirror)
            .setOnCheckedChangeListener { _, on -> updateViz { it.copy(mirror = on) } }

        // ── Free layout: rows (add / delete / edit the selected one) ──────────
        view.findViewById<View>(R.id.u_viz_add_bar).setOnClickListener { activity.addVizRow() }
        view.findViewById<View>(R.id.u_viz_del_bar).setOnClickListener { activity.deleteSelectedVizRow() }
        view.findViewById<View>(R.id.u_viz_clear_bars).setOnClickListener { activity.clearVizRows() }

        // One tool at a time → resizing never changes two things at once.
        view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_tool)
            .addOnButtonCheckedListener { _, id, checked ->
                if (checked) activity.setVizTool(when (id) {
                    R.id.u_viz_tool_length -> VizBarsOverlay.Tool.LENGTH
                    R.id.u_viz_tool_height -> VizBarsOverlay.Tool.HEIGHT
                    R.id.u_viz_tool_rotate -> VizBarsOverlay.Tool.ROTATE
                    else -> VizBarsOverlay.Tool.MOVE
                })
            }
        view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_tool).check(R.id.u_viz_tool_move)

        val maxPx = com.youki.engine.livewallpaper.data.VizRow.MAX_SIZE_PX
        val maxN = com.youki.engine.livewallpaper.data.VizRow.MAX_COUNT
        fun sel() = activity.selectedVizBar.value
        bindInt(R.id.u_viz_row_count, 1, maxN) { s, v -> s.updateRow(sel()) { it.copy(count = v) } }
        bindInt(R.id.u_viz_row_length, 1, maxPx) { s, v -> s.updateRow(sel()) { it.copy(lengthPx = v) } }
        bindInt(R.id.u_viz_row_height, 1, maxPx) { s, v -> s.updateRow(sel()) { it.copy(heightPx = v) } }
        bindInt(R.id.u_viz_row_gap, 0, maxPx) { s, v -> s.updateRow(sel()) { it.copy(gapPx = v) } }
        bindInt(R.id.u_viz_row_rot, 0, 360) { s, v ->
            s.updateRow(sel()) { it.copy(rotationDeg = com.youki.engine.livewallpaper.data.VizRow.normDeg(v.toFloat())) }
        }
        bindInt(R.id.u_viz_rotation, 0, 360) { s, v ->
            s.copy(rotation = com.youki.engine.livewallpaper.data.VizRow.normDeg(v.toFloat()))
        }
        activity.selectedVizBar.onEach { refreshViz(view) }.launchIn(viewLifecycleOwner.lifecycleScope)

        // Technical audio tuning is not for normal users: smoothing stays at its default, hidden.
        view.findViewById<View>(R.id.u_viz_smoothing).let { sl ->
            sl.visibility = View.GONE
            val p = sl.parent as? android.view.ViewGroup
            p?.getChildAt(p.indexOfChild(sl) - 1)?.visibility = View.GONE
        }

        // ── Fill: colour / song cover / own picture ───────────────────────────
        view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_fill)
            .addOnButtonCheckedListener { _, id, checked ->
                if (checked) updateViz {
                    it.copy(fillMode = when (id) {
                        R.id.u_viz_fill_album -> VisualizerSettings.FILL_ALBUM
                        R.id.u_viz_fill_image -> VisualizerSettings.FILL_IMAGE
                        else -> VisualizerSettings.FILL_COLOR
                    })
                }
            }
        view.findViewById<View>(R.id.u_viz_pick_image).setOnClickListener {
            pickVizImage.launch(arrayOf("image/*"))
        }
        setupExtension(view, activity)
        extrasPanel = ExtrasPanel(this, view.findViewById(R.id.u_extras_container), viewModel, activity).also { it.bind() }
        viewModel.config.onEach { refreshViz(view) }.launchIn(viewLifecycleOwner.lifecycleScope)
    }

    /** Writes the real saved values into the controls (skips the field being typed in). */
    // ═══ Extension: the wallpaper project's own settings (from its project.json) ═════════════

    private fun setupExtension(view: View, activity: EditorActivity) {
        val block = view.findViewById<View>(R.id.u_ext_block)
        val box = view.findViewById<android.widget.LinearLayout>(R.id.u_ext_container)

        view.findViewById<View>(R.id.u_ext_reset).setOnClickListener {
            activity.weProject.value?.let {
                com.youki.engine.livewallpaper.we.WeProps.reset(it.dir)
                activity.reloadWeProject()
            }
        }
        activity.weProject.onEach { project ->
            box.removeAllViews()
            val defs = project?.definitions?.filter { it.type != "" } ?: emptyList()
            block.visibility = if (project != null && defs.isNotEmpty()) View.VISIBLE else View.GONE
            if (project == null) return@onEach
            defs.forEachIndexed { index, d -> box.addView(extControl(box, project, d, index, activity)) }
        }.launchIn(viewLifecycleOwner.lifecycleScope)
    }

    private fun extLabel(text: String): android.widget.TextView =
        android.widget.TextView(requireContext()).apply {
            // Labels like "ui_browse_properties_scheme_color" are WE translation keys → make them readable
            this.text = if (text.startsWith("ui_")) text.removePrefix("ui_browse_properties_").removePrefix("ui_editor_properties_")
                .replace('_', ' ').replaceFirstChar { it.uppercase() } else text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
        }

    private fun extControl(
        parent: android.view.ViewGroup,
        project: com.youki.engine.livewallpaper.we.WeProject,
        d: com.youki.engine.livewallpaper.we.PropDef,
        index: Int,
        activity: EditorActivity
    ): View {
        val ctx = requireContext()
        val row = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, 10, 0, 10)
        }
        fun save(value: Any?) = com.youki.engine.livewallpaper.we.WeProps.save(project.dir, d.key, value)
        val line = { android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        } }

        when (d.type) {
            "bool" -> {
                val l = line()
                val label = extLabel(d.text)
                l.addView(label, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                l.addView(MaterialSwitch(ctx).apply {
                    isChecked = d.current as? Boolean ?: false
                    setOnCheckedChangeListener { _, on -> save(on) }
                })
                row.addView(l)
            }
            "slider" -> {
                row.addView(extLabel(d.text))
                val lo = d.min.toFloat()
                val hi = if (d.max > d.min) d.max.toFloat() else lo + 1f
                row.addView(Slider(ctx).apply {
                    valueFrom = lo; valueTo = hi
                    value = ((d.current as? Number)?.toFloat() ?: lo).coerceIn(lo, hi)
                    val whole = d.step >= 1.0
                    addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                        override fun onStartTrackingTouch(slider: Slider) {}
                        override fun onStopTrackingTouch(slider: Slider) {
                            save(if (whole) Math.round(slider.value).toInt() else Math.round(slider.value * 1000f) / 1000.0)
                        }
                    })
                })
            }
            "color" -> {
                val l = line()
                l.addView(extLabel(d.text), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                val swatch = View(ctx).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(weColor(d.current)); setStroke(3, android.graphics.Color.GRAY)
                    }
                }
                l.addView(swatch, android.widget.LinearLayout.LayoutParams(72, 72))
                swatch.setOnClickListener {
                    if (!canOpenDialog()) return@setOnClickListener
                    activity.extColorListener = { i, color ->
                        if (i == index) {
                            save(String.format(java.util.Locale.US, "%.5f %.5f %.5f",
                                android.graphics.Color.red(color) / 255f, android.graphics.Color.green(color) / 255f,
                                android.graphics.Color.blue(color) / 255f))
                            (swatch.background as? android.graphics.drawable.GradientDrawable)?.setColor(color or 0xFF000000.toInt())
                        }
                    }
                    ColorPickerDialog.newBuilder()
                        .setColor(weColor(d.current))
                        .setDialogId(EditorActivity.EXT_COLOR_BASE + index)
                        .setDialogType(ColorPickerDialog.TYPE_PRESETS)
                        .setShowAlphaSlider(false)
                        .setAllowPresets(true)
                        .setAllowCustom(true)
                        .show(requireActivity())
                }
                row.addView(l)
            }
            "combo" -> {
                row.addView(extLabel(d.text))
                val labels = d.options.map { it.first }
                val spinner = android.widget.Spinner(ctx)
                spinner.adapter = android.widget.ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, labels)
                val cur = d.options.indexOfFirst { it.second.toString() == d.current.toString() }.coerceAtLeast(0)
                spinner.setSelection(cur, false)
                spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        if (pos != cur) save(d.options[pos].second)
                    }
                    override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
                }
                row.addView(spinner)
            }
            "textinput" -> {
                row.addView(extLabel(d.text))
                row.addView(com.google.android.material.textfield.TextInputEditText(ctx).apply {
                    setText(d.current?.toString() ?: "")
                    setSingleLine()
                    imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    setOnEditorActionListener { v, _, _ -> save(v.text.toString()); false }
                    setOnFocusChangeListener { v, focused -> if (!focused) save((v as android.widget.EditText).text.toString()) }
                })
            }
            else -> row.addView(extLabel(d.text))      // plain text / unsupported types: just the label
        }
        return row
    }

    /** WE colours are "r g b" floats 0..1 */
    private fun weColor(v: Any?): Int {
        val p = v?.toString()?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toFloatOrNull() } ?: emptyList()
        if (p.size < 3) return android.graphics.Color.WHITE
        return android.graphics.Color.rgb((p[0] * 255).toInt().coerceIn(0, 255),
            (p[1] * 255).toInt().coerceIn(0, 255), (p[2] * 255).toInt().coerceIn(0, 255))
    }

    private fun refreshViz(view: View) {
        val v = viewModel.config.value.visualizerFor(currentOrientation)
        vizApplying = true
        try {
            view.findViewById<MaterialSwitch>(R.id.u_viz_enable).isChecked = v.enabled
            view.findViewById<View>(R.id.u_viz_fields).visibility = if (v.enabled) View.VISIBLE else View.GONE

            fun put(id: Int, value: Int) {
                val e = view.findViewById<TextInputEditText>(id)
                val text = value.toString()
                if (!e.hasFocus() && e.text?.toString() != text) e.setText(text)
            }
            // Layout + merge
            view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_layout)
                .check(if (v.isFree) R.id.u_viz_layout_free else R.id.u_viz_layout_grid)
            view.findViewById<MaterialSwitch>(R.id.u_viz_merge).isChecked = v.merge
            view.findViewById<MaterialSwitch>(R.id.u_viz_reflect).isChecked = v.reflect
            view.findViewById<MaterialSwitch>(R.id.u_viz_mirror).isChecked = v.mirror
            view.findViewById<View>(R.id.u_viz_grid_block).visibility = if (v.isFree) View.GONE else View.VISIBLE
            view.findViewById<View>(R.id.u_viz_free_block).visibility = if (v.isFree) View.VISIBLE else View.GONE

            // The selected row (if any)
            val act = requireActivity() as EditorActivity
            val row = v.rows.firstOrNull { it.id == act.selectedVizBar.value }
            view.findViewById<View>(R.id.u_viz_sel_block).visibility = if (row != null && v.isFree) View.VISIBLE else View.GONE
            view.findViewById<View>(R.id.u_viz_del_bar).isEnabled = row != null
            view.findViewById<android.widget.TextView>(R.id.u_viz_free_info).text =
                getString(R.string.ye_viz_free_hint) + "  (" + v.rows.size + ")"
            if (row != null) {
                put(R.id.u_viz_row_count, row.count); put(R.id.u_viz_row_length, row.lengthPx)
                put(R.id.u_viz_row_height, row.heightPx); put(R.id.u_viz_row_gap, row.gapPx)
                put(R.id.u_viz_row_rot, row.rotationDeg.toInt())
            }
            // "No gaps" mode hides the gap field (it would have no effect)
            (view.findViewById<View>(R.id.u_viz_row_gap).parent.parent as View).visibility =
                if (v.merge) View.INVISIBLE else View.VISIBLE
            put(R.id.u_viz_rotation, v.rotation.toInt())

            // Fill mode
            view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_fill).check(
                when (v.fillMode) {
                    VisualizerSettings.FILL_ALBUM -> R.id.u_viz_fill_album
                    VisualizerSettings.FILL_IMAGE -> R.id.u_viz_fill_image
                    else -> R.id.u_viz_fill_color
                })
            view.findViewById<View>(R.id.u_viz_pick_image).visibility =
                if (v.fillMode == VisualizerSettings.FILL_IMAGE) View.VISIBLE else View.GONE

            put(R.id.u_viz_count, v.barCount); put(R.id.u_viz_bar_width, v.barWidthPx)
            put(R.id.u_viz_gap, v.gapPx); put(R.id.u_viz_max_h, v.maxHeightPx)
            put(R.id.u_viz_min_h, v.minHeightPx); put(R.id.u_viz_edge, v.edgeDistancePx)

            view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_placement).check(
                when (v.placement) {
                    VisualizerSettings.PLACEMENT_TOP -> R.id.u_viz_place_top
                    VisualizerSettings.PLACEMENT_BOTH -> R.id.u_viz_place_both
                    else -> R.id.u_viz_place_bottom
                })
            val solid = v.colorMode == VisualizerSettings.COLOR_SOLID
            view.findViewById<MaterialButtonToggleGroup>(R.id.u_viz_mode)
                .check(if (solid) R.id.u_viz_mode_solid else R.id.u_viz_mode_gradient)

            fun tint(id: Int, hex: String) {
                val c = runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE)
                view.findViewById<View>(id).background?.mutate()?.setTint(c)
            }
            tint(R.id.u_viz_color_start, v.colorStart)
            tint(R.id.u_viz_color_end, v.colorEnd)
            val colorFill = v.fillMode == VisualizerSettings.FILL_COLOR
            view.findViewById<View>(R.id.u_viz_mode).visibility = if (colorFill) View.VISIBLE else View.GONE
            (view.findViewById<View>(R.id.u_viz_color_start).parent as View).visibility =
                if (colorFill) View.VISIBLE else View.GONE      // a picture replaces the colours
            (view.findViewById<View>(R.id.u_viz_color_end).parent as View).visibility =
                if (solid || !colorFill) View.GONE else View.VISIBLE   // one color only → no tip color

            fun setSlider(id: Int, value: Float, lo: Float, hi: Float) {
                val sl = view.findViewById<Slider>(id)
                val c = value.coerceIn(lo, hi)
                if (sl.value != c) sl.value = c
            }
            setSlider(R.id.u_viz_opacity, v.opacity, 0f, 1f)
            setSlider(R.id.u_viz_sensitivity, v.sensitivity, 0.2f, 4f)
            setSlider(R.id.u_viz_smoothing, v.smoothing, 0f, 0.95f)

        } finally {
            vizApplying = false
        }
    }

    private fun showVizColorPicker(dialogId: Int, currentHex: String) {
        if (!canOpenDialog()) return
        if (requireActivity().supportFragmentManager.findFragmentByTag("color_dialog") != null) return
        val current = runCatching { Color.parseColor(currentHex) }.getOrDefault(Color.WHITE)
        ColorPickerDialog.newBuilder()
            .setColor(current)
            .setDialogId(dialogId)
            .setDialogType(ColorPickerDialog.TYPE_PRESETS)
            .setShowAlphaSlider(true)                    // semi-transparent bars are a feature
            .setAllowPresets(true)
            .setAllowCustom(true)
            .show(requireActivity())
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Pro controls — exact numbers (px / degrees), Free mode only
    // ─────────────────────────────────────────────────────────────────────

    private var proApplying = false

    private fun screenPx(): Pair<Int, Int> = com.youki.engine.utils.ScreenMetrics.realSize(requireContext())

    private fun proFrame(): ProMath.Frame {
        val (sw, sh) = screenPx()
        val (vw, vh) = viewModel.videoSize.value
        return ProMath.frame(sw, sh, vw, vh)
    }

    private fun fmt(v: Float): String = Math.round(v).toString()
    private fun fmtDeg(v: Float): String =
        String.format(Locale.US, "%.1f", v).removeSuffix(".0")

    private fun setupProControls(view: View) {
        val container = view.findViewById<View>(R.id.u_pro_container)
        val fields    = view.findViewById<View>(R.id.u_pro_fields)
        val switchPro = view.findViewById<MaterialSwitch>(R.id.u_switch_pro)
        val eWidth  = view.findViewById<TextInputEditText>(R.id.u_pro_width)
        val eHeight = view.findViewById<TextInputEditText>(R.id.u_pro_height)
        val eX      = view.findViewById<TextInputEditText>(R.id.u_pro_x)
        val eY      = view.findViewById<TextInputEditText>(R.id.u_pro_y)
        val eRot    = view.findViewById<TextInputEditText>(R.id.u_pro_rot)
        val flipH   = view.findViewById<MaterialSwitch>(R.id.u_pro_flip_h)
        val flipV   = view.findViewById<MaterialSwitch>(R.id.u_pro_flip_v)

        switchPro.setOnCheckedChangeListener { _, on -> fields.visibility = if (on) View.VISIBLE else View.GONE }

        /** Reads the typed number and writes it into the CURRENT orientation only. */
        fun bindField(
            edit: TextInputEditText,
            transform: (WallpaperConfig.FreeTransform, Float, ProMath.Frame) -> WallpaperConfig.FreeTransform
        ) {
            // (local functions must be declared before they are used → inner first)
            fun commitInner() {
                val v = edit.text?.toString()?.trim()?.replace(',', '.')?.toFloatOrNull()
                if (v == null) { refreshProFields(view); return }   // empty/invalid → restore real value
                val frame = proFrame()
                viewModel.updateFreeTransform(currentOrientation) { transform(it, v, frame) }
            }
            fun commit() {
                if (!isAdded) return
                try {
                    commitInner()
                } catch (e: Exception) {
                    // A bad value must never take the whole app down.
                    com.youki.engine.crash.CrashReporter.logNonFatal(requireContext().applicationContext, "ProControls.commit", e)
                    refreshProFields(view)
                }
            }
            edit.setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    commit()
                    v.clearFocus()
                    (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .hideSoftInputFromWindow(v.windowToken, 0)
                    true
                } else false
            }
            edit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commit() }
        }

        bindField(eWidth)  { t, v, f -> t.copy(scaleX = ProMath.scaleXFromWidth(f, v)) }
        bindField(eHeight) { t, v, f -> t.copy(scaleY = ProMath.scaleYFromHeight(f, v)) }
        bindField(eX)      { t, v, f -> t.copy(translateX = ProMath.translateXFromPx(f, v)) }
        bindField(eY)      { t, v, f -> t.copy(translateY = ProMath.translateYFromPx(f, v)) }
        bindField(eRot)    { t, v, _ -> t.copy(rotationDeg = ProMath.normalizeDegrees(v)) }

        flipH.setOnCheckedChangeListener { _, on ->
            if (!proApplying) viewModel.updateFreeTransform(currentOrientation) { it.copy(flipHorizontal = on) }
        }
        flipV.setOnCheckedChangeListener { _, on ->
            if (!proApplying) viewModel.updateFreeTransform(currentOrientation) { it.copy(flipVertical = on) }
        }

        // Show only in Free mode, and keep the numbers in sync with gestures / reset / rotation.
        combine(viewModel.config, viewModel.videoSize) { cfg, _ -> cfg }
            .onEach { cfg ->
                val isFree = cfg.scaleMode == WallpaperConfig.ScaleMode.FREE.name
                container.visibility = if (isFree) View.VISIBLE else View.GONE
                if (isFree) refreshProFields(view)
            }
            .launchIn(viewLifecycleOwner.lifecycleScope)
    }

    /** Writes the current orientation's real values into the fields (skips the one being typed in). */
    private fun refreshProFields(view: View) {
        val t = viewModel.config.value.freeTransformFor(currentOrientation)
        val f = proFrame()
        proApplying = true
        fun put(id: Int, text: String) {
            val e = view.findViewById<TextInputEditText>(id)
            if (!e.hasFocus() && e.text?.toString() != text) e.setText(text)
        }
        put(R.id.u_pro_width,  fmt(ProMath.widthPx(f, t.scaleX)))
        put(R.id.u_pro_height, fmt(ProMath.heightPx(f, t.scaleY)))
        put(R.id.u_pro_x,      fmt(ProMath.xPx(f, t.translateX)))
        put(R.id.u_pro_y,      fmt(ProMath.yPx(f, t.translateY)))
        put(R.id.u_pro_rot,    fmtDeg(t.rotationDeg))
        view.findViewById<MaterialSwitch>(R.id.u_pro_flip_h).isChecked = t.flipHorizontal
        view.findViewById<MaterialSwitch>(R.id.u_pro_flip_v).isChecked = t.flipVertical
        proApplying = false
    }

    companion object {
        /** Matches the default value in WallpaperConfig.kt exactly (fully opaque black) */
        private const val DEFAULT_BACKGROUND_COLOR = "#FF000000"

        fun newInstance() = UnifiedEditorFragment()
    }
}
