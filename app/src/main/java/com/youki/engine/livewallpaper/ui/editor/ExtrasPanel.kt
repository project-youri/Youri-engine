package com.youki.engine.livewallpaper.ui.editor

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.youki.engine.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.google.android.material.materialswitch.MaterialSwitch
import com.youki.engine.livewallpaper.data.Extras
import com.youki.engine.livewallpaper.data.MotionSettings
import com.youki.engine.livewallpaper.data.OverlayItem
import com.youki.engine.livewallpaper.data.Overlays
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.io.File

/**
 * Editor section: "React to motion" + the wallpaper's overlays (ready-made effects, GIFs / pictures, widgets).
 * Every overlay has its own placement (drag / pinch / twist on the preview, like Free mode), opacity, size and
 * colour. Built in code so it can follow the list as it changes.
 */
class ExtrasPanel(
    private val fragment: Fragment,
    private val box: LinearLayout,
    private val viewModel: EditorViewModel,
    private val activity: EditorActivity
) {
    private val ctx get() = fragment.requireContext()
    private var lastKey = ""

    fun bind() {
        val refresh = {
            val cfg = viewModel.config.value
            val sel = activity.selectedLayer.value
            val land = activity.isLandscapeNow()
            val key = cfg.extras.motion.mode + "|" + com.youki.engine.livewallpaper.we.WeSupport.isStillImage(cfg.videoUri) + "|" + cfg.extras.effectsOn(land) + "|" + land + "|" + sel + "|" +
                cfg.extras.overlays.joinToString(",") { val l = it.layout(land); it.id + it.kind + l.visible + l.color }
            if (key != lastKey) { lastKey = key; build(cfg.extras, sel) }
        }
        viewModel.config.onEach { refresh() }.launchIn(fragment.viewLifecycleOwner.lifecycleScope)
        activity.selectedLayer.onEach { refresh() }.launchIn(fragment.viewLifecycleOwner.lifecycleScope)
    }

    // ── state changes ───────────────────────────────────────────────────────────
    private fun setExtras(f: (Extras) -> Extras) = viewModel.update { it.copy(extras = f(it.extras)) }

    private fun updateItem(id: String, f: (OverlayItem) -> OverlayItem) =
        setExtras { ex -> ex.copy(overlays = ex.overlays.map { if (it.id == id) f(it) else it }) }

    /** Opacity / size / region of an overlay are saved for the orientation being edited only. */
    private fun updateLayout(id: String, f: (OverlayItem.Layout) -> OverlayItem.Layout) {
        val land = activity.isLandscapeNow()
        updateItem(id) { o -> o.withLayout(land, f) }
    }

    // ── building the views ──────────────────────────────────────────────────────
    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun label(text: String) = TextView(ctx).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
    }

    private fun hint(text: String) = TextView(ctx).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        setPadding(0, 0, 0, dp(6))
    }

    private fun build(ex: Extras, selected: String?) {
        box.removeAllViews()
        val land = activity.isLandscapeNow()

        // ── Device Motion: a plain switch, its two sliders right under it ───────────
        val m = ex.motion
        val motionOn = m.mode == MotionSettings.DEVICE
        box.addView(sectionRow(ctx.getString(R.string.ye_fx_motion), ctx.getString(R.string.ye_fx_motion_hint), motionOn) { on ->
            setExtras { it.copy(motion = it.motion.copy(mode = if (on) MotionSettings.DEVICE else MotionSettings.DISABLED)) }
        })
        if (motionOn) {
            box.addView(label(ctx.getString(R.string.ye_fx_motion_strength)))
            box.addView(slider(m.strength, 0.05f, 1f) { v -> setExtras { it.copy(motion = it.motion.copy(strength = v)) } })
            box.addView(label(ctx.getString(R.string.ye_fx_motion_sens)))
            box.addView(slider(m.sensitivity, 0f, 1f) { v -> setExtras { it.copy(motion = it.motion.copy(sensitivity = v)) } })
        }

        // ── Effects, GIFs & widgets: one switch for the section (for THIS orientation) ──
        val fxOn = ex.effectsOn(land)
        box.addView(sectionRow(ctx.getString(R.string.ye_fx_title), "", fxOn) { on ->
            setExtras { if (land) it.copy(effectsEnabledLand = on) else it.copy(effectsEnabled = on) }
        })
        box.addView(hint(if (fxOn) ctx.getString(R.string.ye_fx_hint) else ctx.getString(R.string.ye_fx_off)))
        if (!fxOn) return
        box.addView(hint(ctx.getString(if (land) R.string.ye_fx_layout_landscape else R.string.ye_fx_layout_portrait)))
        box.addView(hint(ctx.getString(R.string.ye_fx_select_hint)))

        // Every item is ONE independent switch with its own settings right under it. All the ones that are on
        // stay open together; tapping a name only chooses which one the preview gestures move.
        val still = com.youki.engine.livewallpaper.we.WeSupport.isStillImage(viewModel.config.value.videoUri)
        val used = HashSet<String>()
        Overlays.EFFECTS.forEach { kind ->
            val locked = kind == "blur" && !still           // blur needs a still picture behind it
            val found = ex.overlays.firstOrNull { o -> o.type == OverlayItem.EFFECT && o.kind == kind }
            if (found != null) used.add(found.id)
            box.addView(itemBlock(kind, found, land, selected, locked))
        }
        var photoNo = 0
        val photos = ex.overlays.count { o -> o.type == OverlayItem.MEDIA }
        ex.overlays.filter { o -> o.id !in used }.forEach { o ->
            if (o.type == OverlayItem.MEDIA) photoNo++
            box.addView(itemBlock(o.kind, o, land, selected, false, if (o.type == OverlayItem.MEDIA && photos > 1) photoNo else 0))
        }
        box.addView(addRow())
    }

    // ── rows ────────────────────────────────────────────────────────────────────
    /** A section: bold title (+ short hint) on the left, switch on the right. Tapping anywhere flips it. */
    private fun sectionRow(name: String, sub: String, checked: Boolean, onToggle: (Boolean) -> Unit): View {
        val sw = MaterialSwitch(ctx).apply { isChecked = checked; setOnCheckedChangeListener { _, on -> onToggle(on) } }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
            setOnClickListener { sw.toggle() }
        }
        val names = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        names.addView(TextView(ctx).apply {
            text = name
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
        })
        if (sub.isNotBlank()) names.addView(TextView(ctx).apply {
            text = sub
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        })
        row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw)
        return row
    }

    /**
     * One effect / picture / widget: name + switch, and (while it is on in THIS orientation) its settings.
     * Nothing here is shared with the other orientation: on/off, position, size, opacity, strength, colour.
     */
    private fun itemBlock(kind: String, item: OverlayItem?, land: Boolean, selected: String?, locked: Boolean, number: Int = 0): View {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, dp(2)) }
        val lay = item?.layout(land)
        val on = item != null && lay!!.visible && !locked
        val isSel = item != null && item.id == selected && on
        val probe = item ?: OverlayItem("", OverlayItem.EFFECT, kind)

        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        val names = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val baseName = if (kind == "appwidget" && item != null) widgetTitle(item) else kindName(probe)
        names.addView(TextView(ctx).apply {
            text = if (number > 0) "$baseName $number" else baseName
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            if (isSel) setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary, Color.WHITE))
            setPadding(0, dp(6), dp(8), dp(6))
            if (on && item != null) setOnClickListener { activity.selectedLayer.value = if (item.id == selected) null else item.id }
        })
        val sub = if (locked) ctx.getString(R.string.ye_fx_blur_still_only) else kindHint(kind)
        if (sub.isNotBlank()) names.addView(TextView(ctx).apply {
            text = sub
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        })
        head.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(MaterialSwitch(ctx).apply {
            isChecked = on
            isEnabled = !locked
            setOnCheckedChangeListener { _, checked ->
                if (item == null) { if (checked) addHere(defaultEffect(kind)) }
                else {
                    updateLayout(item.id) { l -> l.copy(visible = checked) }
                    if (checked) activity.selectedLayer.value = item.id
                    else if (activity.selectedLayer.value == item.id) activity.selectedLayer.value = null
                }
            }
        })
        col.addView(head)
        if (locked) col.alpha = 0.6f
        if (item == null) return col

        if (on) {
            col.addView(label(ctx.getString(R.string.ye_fx_opacity)))
            col.addView(slider(lay!!.opacity, 0f, 1f) { v -> updateLayout(item.id) { l -> l.copy(opacity = v) } })
            when (item.type) {
                OverlayItem.EFFECT -> {
                    col.addView(label(if (kind == "blur") ctx.getString(R.string.ye_fx_blur_strength) else ctx.getString(R.string.ye_fx_intensity)))
                    col.addView(slider(lay.intensity, 0f, 1f) { v -> updateLayout(item.id) { l -> l.copy(intensity = v) } })
                    col.addView(label(ctx.getString(R.string.ye_fx_width)))
                    col.addView(slider(lay.regionW, 0.1f, 3f) { v -> updateLayout(item.id) { l -> l.copy(regionW = v) } })
                    col.addView(label(ctx.getString(R.string.ye_fx_height)))
                    col.addView(slider(lay.regionH, 0.1f, 3f) { v -> updateLayout(item.id) { l -> l.copy(regionH = v) } })
                    if (kind != "blur") { col.addView(label(ctx.getString(R.string.ye_fx_colour))); col.addView(colorRow(item.id, lay.color)) }
                }
                OverlayItem.MEDIA -> {
                    col.addView(label(ctx.getString(R.string.ye_fx_size)))
                    col.addView(slider(lay.sizePct, 0.03f, 1.5f) { v -> updateLayout(item.id) { l -> l.copy(sizePct = v) } })
                }
                // real widgets: size = pinch on the preview, width / height = the handles on its edges
            }
        }
        // photos and widgets can be removed (from both orientations); the two ready-made effects just switch off
        if (item.type != OverlayItem.EFFECT) col.addView(MaterialButton(ctx, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = ctx.getString(R.string.ye_fx_delete)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorError, Color.RED))
            setOnClickListener { deleteItem(item) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return col
    }

    /** Two plain buttons for the things you can have several of. */
    private fun addRow(): View {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun addBtn(name: String, first: Boolean, onTap: () -> Unit) {
            row.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = name
                cornerRadius = dp(24)
                maxLines = 1
                setOnClickListener { onTap() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (!first) marginStart = dp(8) })
        }
        addBtn(ctx.getString(R.string.ye_fx_photo), true) { (fragment as? UnifiedEditorFragment)?.pickOverlayMedia() }
        addBtn(ctx.getString(R.string.ye_fx_widget), false) { showWidgetPicker() }
        row.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        return row
    }

    private fun slider(value: Float, min: Float, max: Float, onChange: (Float) -> Unit) = Slider(ctx).apply {
        valueFrom = min; valueTo = max
        this.value = value.coerceIn(min, max)
        addOnChangeListener { _, v, fromUser -> if (fromUser) onChange(v) }
    }

    private fun themeColor(attr: Int, fallback: Int) = MaterialColors.getColor(ctx, attr, fallback)

    private fun kindHint(kind: String): String = when (kind) {
        "blur" -> ctx.getString(R.string.ye_fx_blur_hint)
        "vignette" -> ctx.getString(R.string.ye_fx_vignette_hint)
        else -> ""
    }

    private val widgetLabels = HashMap<String, String>()

    /** Name of the app widget: its own label (e.g. "Now playing"), found from the provider saved with it. */
    private fun widgetTitle(it: OverlayItem): String {
        val key = it.text
        widgetLabels[key]?.let { l -> return l }
        val label = try {
            val cn = android.content.ComponentName.unflattenFromString(key)
            val info = android.appwidget.AppWidgetManager.getInstance(ctx).installedProviders.firstOrNull { p -> p.provider == cn }
            info?.loadLabel(ctx.packageManager)
        } catch (_: Throwable) { null }
        val out = label?.toString().orEmpty().ifBlank { ctx.getString(R.string.ye_fx_widget) }
        widgetLabels[key] = out
        return out
    }

    private fun deleteItem(it: OverlayItem) {
        if (it.type == OverlayItem.MEDIA && it.src.isNotBlank()) try { File(it.src).delete() } catch (_: Throwable) { }
        if (it.kind == "appwidget") it.src.toIntOrNull()?.let { wid ->
            try { com.youki.engine.livewallpaper.gl.WidgetStage.host(ctx).deleteAppWidgetId(wid) } catch (_: Throwable) { }
        }
        if (activity.selectedLayer.value == it.id) activity.selectedLayer.value = null
        setExtras { ex -> ex.copy(overlays = ex.overlays.filter { o -> o.id != it.id }) }
    }

    private val SWATCHES = listOf("#FFFFFFFF", "#FF000000", "#FFFF4444", "#FFFFB020", "#FFFFE680", "#FF55DD77",
        "#FF55CCFF", "#FF3060FF", "#FFFF77CC", "#FFC8DCFF")

    /** A row of colour dots: tap one to use it (for the orientation being edited). */
    private fun colorRow(id: String, current: String): View {
        val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), dp(6), dp(8)) }
        val ring = themeColor(androidx.appcompat.R.attr.colorPrimary, Color.WHITE)
        val faint = themeColor(com.google.android.material.R.attr.colorOutlineVariant, Color.GRAY)
        for (hex in SWATCHES) {
            val on = hex.equals(current, ignoreCase = true)
            val dot = View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(hex))
                    setStroke(dp(if (on) 3 else 1), if (on) ring else faint)
                }
                setOnClickListener { updateLayout(id) { l -> l.copy(color = hex) } }
            }
            line.addView(dot, LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(10) })
        }
        return HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(line) }
    }

    private fun kindName(it: OverlayItem): String = when (it.kind) {
        "blur" -> ctx.getString(R.string.ye_fx_blur); "vignette" -> ctx.getString(R.string.ye_fx_vignette)
        "gif" -> ctx.getString(R.string.ye_fx_photo); "appwidget" -> ctx.getString(R.string.ye_fx_widget); else -> it.kind
    }

    // ── bottom sheets ───────────────────────────────────────────────────────────
    private fun sheetOf(content: View, full: Boolean = false): BottomSheetDialog {
        val sheet = BottomSheetDialog(ctx)
        sheet.setContentView(content)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        if (full) sheet.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        return sheet
    }

    private fun sheetTitle(text: String) = TextView(ctx).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
        setPadding(dp(4), dp(10), dp(4), dp(14))
    }

    // ── real Android widgets ────────────────────────────────────────────────────
    private var pendingId = -1
    private var pendingInfo: android.appwidget.AppWidgetProviderInfo? = null

    private class WRow(val info: android.appwidget.AppWidgetProviderInfo, val label: String, val app: String, val size: String)

    private fun showWidgetPicker() {
        val mgr = android.appwidget.AppWidgetManager.getInstance(ctx)
        val pm = ctx.packageManager
        val providers = try { mgr.installedProviders } catch (_: Throwable) { emptyList() }
        if (providers.isEmpty()) {
            android.widget.Toast.makeText(ctx, ctx.getString(R.string.ye_fx_no_widgets), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val dens = ctx.resources.displayMetrics.density
        val all = providers.map {
            val app = try { pm.getApplicationLabel(pm.getApplicationInfo(it.provider.packageName, 0)).toString() } catch (_: Throwable) { it.provider.packageName }
            // launcher cells are ~70 dp: show the size the way people know it (e.g. 4×2)
            val cols = ((it.minWidth / dens + 30f) / 70f).toInt().coerceAtLeast(1)
            val rows = ((it.minHeight / dens + 30f) / 70f).toInt().coerceAtLeast(1)
            WRow(it, (it.loadLabel(pm) ?: it.provider.shortClassName).toString(), app, "$cols×$rows")
        }.sortedWith(compareBy({ it.app.lowercase() }, { it.label.lowercase() }))

        val screenH = ctx.resources.displayMetrics.heightPixels
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
        root.addView(sheetTitle(ctx.getString(R.string.ye_fx_pick_widget)))
        val search = EditText(ctx).apply {
            hint = ctx.getString(R.string.ye_fx_search); setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        lateinit var sheet: BottomSheetDialog
        val previews = HashMap<String, Drawable?>()
        val scope = fragment.viewLifecycleOwner.lifecycleScope
        var shown: List<WRow> = all

        class Holder(val card: MaterialCardView, val img: ImageView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(card) {
            var key = ""
        }

        val listAdapter = object : RecyclerView.Adapter<Holder>() {
            override fun getItemCount() = shown.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
                val card = MaterialCardView(ctx).apply {
                    radius = dp(18).toFloat(); cardElevation = 0f
                    setCardBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh, Color.DKGRAY))
                    isClickable = true; isFocusable = true
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
                }
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(12), dp(14), dp(12)) }
                val img = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF7E8494.toInt()) }   // mid grey: dark and light previews both stay readable
                }
                row.addView(img, LinearLayout.LayoutParams(dp(132), dp(88)))
                val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
                val t = TextView(ctx).apply { setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium) }
                val sub = TextView(ctx).apply {
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                    setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, Color.LTGRAY))
                }
                texts.addView(t); texts.addView(sub)
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(row)
                return Holder(card, img, t, sub)
            }

            override fun onBindViewHolder(h: Holder, position: Int) {
                val r = shown[position]
                val key = r.info.provider.flattenToString()
                h.key = key
                h.title.text = r.label
                h.sub.text = r.app + "  ·  " + r.size
                h.img.setImageDrawable(null)
                h.card.setOnClickListener { _ -> sheet.dismiss(); startBind(r.info) }
                if (previews.containsKey(key)) { h.img.setImageDrawable(previews[key]?.constantState?.newDrawable()?.mutate() ?: previews[key]); return }
                scope.launch {
                    val d = withContext(Dispatchers.IO) {
                        try { r.info.loadPreviewImage(ctx, 0) ?: r.info.loadIcon(ctx, 0) } catch (_: Throwable) { null }
                    }
                    previews[key] = d
                    if (h.key == key) h.img.setImageDrawable(d?.constantState?.newDrawable()?.mutate() ?: d)
                }
            }
        }
        val list = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = listAdapter
            clipToPadding = false
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (screenH * 0.62f).toInt()))
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString().orEmpty().trim().lowercase()
                shown = if (q.isEmpty()) all else all.filter { it.label.lowercase().contains(q) || it.app.lowercase().contains(q) }
                listAdapter.notifyDataSetChanged()
            }
        })
        sheet = sheetOf(root, full = true)
        sheet.show()
    }

    private fun startBind(info: android.appwidget.AppWidgetProviderInfo) {
        try {
            val id = com.youki.engine.livewallpaper.gl.WidgetStage.host(ctx).allocateAppWidgetId()
            pendingId = id; pendingInfo = info
            val mgr = android.appwidget.AppWidgetManager.getInstance(ctx)
            if (mgr.bindAppWidgetIdIfAllowed(id, info.provider)) afterBound()
            else (fragment as? UnifiedEditorFragment)?.launchWidgetBind(
                android.content.Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider))
        } catch (_: Throwable) { cancelPending() }
    }

    /** Result of the system's "allow this app to create widgets?" screen. */
    fun onBindResult(ok: Boolean) { if (ok) afterBound() else cancelPending() }

    private fun afterBound() {
        val info = pendingInfo ?: return
        val cfg = info.configure
        if (cfg == null) { finishWidget(); return }
        try {
            (fragment as? UnifiedEditorFragment)?.launchWidgetConfig(
                android.content.Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(cfg)
                    .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId))
        } catch (_: Throwable) { finishWidget() }          // a config screen we cannot open: use the widget as it is
    }

    /** Result of the widget's own settings screen. */
    fun onConfigResult(ok: Boolean) { if (ok) finishWidget() else cancelPending() }

    private fun finishWidget() {
        val info = pendingInfo ?: return
        val id = pendingId
        pendingId = -1; pendingInfo = null
        val nat = com.youki.engine.livewallpaper.gl.WidgetStage.naturalSize(id)
        val shape = if (nat != null) nat[1].toFloat() / nat[0] else 0.5f
        val bw = 0.7f
        val bh = (bw * shape).coerceIn(0.1f, 2.5f)
        addHere(OverlayItem(Overlays.newId(), OverlayItem.WIDGET, "appwidget", src = id.toString(),
            y = 0.3f, sizePct = bw, boxW = bw, boxH = bh, text = info.provider.flattenToString()))
    }

    private fun cancelPending() {
        if (pendingId != -1) try { com.youki.engine.livewallpaper.gl.WidgetStage.host(ctx).deleteAppWidgetId(pendingId) } catch (_: Throwable) { }
        pendingId = -1; pendingInfo = null
    }

    private fun defaultEffect(kind: String): OverlayItem {
        val id = Overlays.newId()
        return if (kind == "blur") OverlayItem(id, OverlayItem.EFFECT, kind, regionW = 0.7f, regionH = 0.3f, intensity = 0.5f)
        else OverlayItem(id, OverlayItem.EFFECT, kind, color = "#FF000000", intensity = 0.6f)
    }

    /**
     * Adds a new item. It gets its own landscape copy straight away and is switched on in the orientation being
     * edited only: the other orientation has it (off) and can place and set it up on its own.
     */
    private fun addHere(o: OverlayItem) {
        val land = activity.isLandscapeNow()
        val both = o.withOwnLandscape()
        val item = if (land) both.copy(visible = false) else both.copy(land = both.land!!.copy(visible = false))
        setExtras { it.copy(overlays = it.overlays + item) }
        activity.selectedLayer.value = item.id          // start placing it right away
    }

    /** Called by the fragment once a picture / GIF was chosen. */
    fun addMedia(uri: Uri) {
        try {
            val dir = com.youki.engine.utils.YoukiStorage.overlays(ctx)
            val name = ctx.contentResolver.getType(uri)?.let { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: "png"
            val dest = File(dir, Overlays.newId() + "." + name)
            ctx.contentResolver.openInputStream(uri)?.use { i -> dest.outputStream().use { o -> i.copyTo(o) } } ?: return
            addHere(OverlayItem(Overlays.newId(), OverlayItem.MEDIA, "gif", src = dest.absolutePath, sizePct = 0.4f))
        } catch (_: Throwable) {
            android.widget.Toast.makeText(ctx, ctx.getString(R.string.ye_fx_read_fail), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
