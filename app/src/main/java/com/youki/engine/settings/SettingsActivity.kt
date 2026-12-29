package com.youki.engine.settings

import com.youki.engine.activities.WorkshopSourcesActivity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.google.android.material.color.MaterialColors
import com.youki.engine.R
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.youki.engine.activities.BaseActivity
import com.youki.engine.livewallpaper.we.WeAssets
import com.youki.engine.livewallpaper.engine.VideoQuality
import com.youki.engine.livewallpaper.ui.WallpaperDestination

/**
 * Main settings screen — rows in the YoukiShell style (icon circle + title + summary).
 * Quick and simple on purpose: add a row = add one `row(...)` call below.
 *
 *   • Workshop sources — was buried in YoukiDEX "Advanced settings", now one tap away.
 *   • About            — ported from YoukiShell.
 */
class SettingsActivity : BaseActivity() {

    private var lastClickAt = 0L
    private var rowIndex = 0
    private lateinit var list: LinearLayout
    private lateinit var whereSummary: TextView

    private lateinit var assetsSummary: TextView

    private val pickAssets = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val app = applicationContext
        assetsSummary.setText(R.string.ye_assets_importing)
        kotlin.concurrent.thread {
            val error = try { WeAssets.importZip(app, uri); null } catch (t: Throwable) { t.message ?: t.javaClass.simpleName }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                assetsSummary.text = assetsText()
                val msg = error ?: getString(R.string.ye_assets_done)
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun assetsText(): String =
        getString(if (WeAssets.isInstalled()) R.string.ye_assets_installed else R.string.ye_assets_missing)

    private fun chooseAssets() {
        val pick = { pickAssets.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
        if (!WeAssets.isInstalled()) { pick(); return }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ye_assets_title)
            .setPositiveButton(R.string.ye_assets_replace) { _, _ -> pick() }
            .setNegativeButton(R.string.ye_assets_delete) { _, _ -> WeAssets.delete(); assetsSummary.text = assetsText() }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun engineText(): String =
        com.youki.engine.engine.EngineManager.installedTag(this)
            ?.let { getString(R.string.ye_engine_installed, it) } ?: getString(R.string.ye_engine_none)

    /** Download / update / remove the native engine. Scenes use the built-in engine until one is installed. */
    private fun chooseEngine(summary: () -> TextView) {
        val em = com.youki.engine.engine.EngineManager
        if (em.isInstalled(this)) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ye_engine_title)
                .setPositiveButton(R.string.ye_engine_download) { _, _ -> downloadEngine(summary) }
                .setNegativeButton(R.string.ye_engine_remove) { _, _ -> em.uninstall(this); summary().text = engineText() }
                .setNeutralButton(android.R.string.cancel, null)
                .show()
        } else downloadEngine(summary)
    }

    private fun downloadEngine(summary: () -> TextView) {
        if (com.youki.engine.engine.EngineManager.PUBLIC_KEY_B64.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.ye_engine_no_key, android.widget.Toast.LENGTH_LONG).show(); return
        }
        val app = applicationContext
        summary().setText(R.string.ye_engine_checking)
        kotlin.concurrent.thread {
            val msg = try {
                val release = com.youki.engine.engine.EngineManager.latest()
                if (release == null) getString(R.string.ye_engine_no_release)
                else { com.youki.engine.engine.EngineManager.install(app, release); getString(R.string.ye_engine_done) }
            } catch (t: Throwable) { getString(R.string.ye_engine_failed, t.message ?: t.javaClass.simpleName) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                summary().text = engineText()
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun steamText(): String =
        com.youki.engine.steam.SteamTokenStore.load(this)?.let { getString(R.string.ye_steam_signed_in, it.accountName) }
            ?: getString(R.string.ye_steam_signed_out)

    private fun field(hintRes: Int, password: Boolean = false) = android.widget.EditText(this).apply {
        hint = getString(hintRes)
        isSingleLine = true
        inputType = if (password) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    private fun dialog() = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)

    private fun steamAccount(summary: () -> TextView) {
        if (com.youki.engine.steam.SteamTokenStore.load(this) != null) {
            dialog().setTitle(R.string.ye_steam_account)
                .setPositiveButton(R.string.ye_steam_sign_out) { _, _ ->
                    com.youki.engine.steam.SteamTokenStore.clear(this); summary().text = steamText()
                }
                .setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        val user = field(R.string.ye_steam_user)
        val pass = field(R.string.ye_steam_password, password = true)
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0); addView(user); addView(pass)
        }
        dialog().setTitle(R.string.ye_steam_account).setMessage(R.string.ye_steam_notice).setView(box)
            .setPositiveButton(R.string.ye_steam_sign_in) { _, _ ->
                val name = user.text.toString().trim(); val secret = pass.text.toString()
                if (name.isEmpty() || secret.isEmpty()) return@setPositiveButton
                summary().setText(R.string.ye_steam_signing_in)
                lifecycleScope.launch {
                    val message = try {
                        val who = com.youki.engine.steam.SteamManager.signIn(applicationContext, name, secret) { email -> askGuardCode(email) }
                        getString(R.string.ye_steam_signed_in, who)
                    } catch (t: Throwable) { getString(R.string.ye_steam_failed, (t.message ?: t.javaClass.simpleName).take(160)) }
                    summary().text = steamText()
                    android.widget.Toast.makeText(this@SettingsActivity, message, android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** "" = approve in the Steam app instead; null = give up. */
    private suspend fun askGuardCode(email: Boolean): String? = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val code = field(R.string.ye_steam_code)
        var answer: String? = null
        dialog().setTitle(if (email) R.string.ye_steam_code_email else R.string.ye_steam_code_app).setView(code)
            .setPositiveButton(android.R.string.ok) { _, _ -> answer = code.text.toString() }
            .setNeutralButton(R.string.ye_steam_approve) { _, _ -> answer = "" }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (cont.isActive) cont.resumeWith(Result.success(answer)) }
            .show()
    }

    private fun steamDownloadDialog() {
        val link = field(R.string.ye_steam_download_hint)
        dialog().setTitle(R.string.ye_steam_download).setView(link)
            .setPositiveButton(R.string.ye_steam_download_go) { _, _ ->
                val id = com.youki.engine.steam.SteamManager.itemId(link.text.toString())
                if (id == null) android.widget.Toast.makeText(this, R.string.ye_steam_bad_link, android.widget.Toast.LENGTH_LONG).show()
                else com.youki.engine.steam.SteamManager.download(this, id)
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun sideLabel(side: Int) = if (side == 0) getString(R.string.ye_video_original) else "${side}p"

    private fun videoText(): String {
        val (side, profile) = VideoQuality.load(this)
        val last = VideoQuality.loadInfo(this)?.let { "\n" + getString(R.string.ye_video_last, it) } ?: ""
        return sideLabel(side) + " • " + resources.getStringArray(R.array.ye_video_profiles)[profile] + last
    }

    private fun choose(title: Int, items: Array<String>, checked: Int, picked: (Int) -> Unit) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(items, checked) { dialog, which -> dialog.dismiss(); picked(which) }
            .show()
    }

    /** Resolution first, then quality. Applies the next time a video starts. */
    private fun chooseVideo(summary: () -> TextView) {
        val (side, profile) = VideoQuality.load(this)
        choose(R.string.ye_video_resolution, VideoQuality.SIDES.map { sideLabel(it) }.toTypedArray(),
            VideoQuality.SIDES.indexOf(side)) { s ->
            choose(R.string.ye_video_quality, resources.getStringArray(R.array.ye_video_profiles), profile) { p ->
                VideoQuality.save(this, VideoQuality.SIDES[s], p)
                summary().text = videoText()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        com.youki.engine.utils.MainNav.attach(this, com.youki.engine.utils.MainNav.Tab.SETTINGS)

        findViewById<View>(R.id.settings_back).setOnClickListener { finish() }
        list = findViewById(R.id.settings_list)

        // ── Wallpaper status (detected from the system, not remembered) ──────
        header(R.string.ye_settings_wallpaper)
        whereSummary = row(R.drawable.ic_lock, R.string.ye_where_title, whereText()) {
            if (!WallpaperDestination.openPicker(this)) {
                android.widget.Toast.makeText(this, R.string.lw_apply_unsupported, android.widget.Toast.LENGTH_LONG).show()
            }
        }

        // ── General ────────────────────────────────────────────────────────
        header(R.string.ye_settings_general)
        row(R.drawable.ic_workshop, R.string.workshop_sources, getString(R.string.ye_settings_sources_summary)) {
            startActivity(Intent(this, WorkshopSourcesActivity::class.java))
        }
        header(R.string.ye_appearance)
        row(R.drawable.ic_info, R.string.ye_theme_wallpaper,
            getString(if (com.youki.engine.utils.WallpaperTheme.fromWallpaper(this)) R.string.ye_theme_on else R.string.ye_theme_off)) {
            val now = com.youki.engine.utils.WallpaperTheme.fromWallpaper(this)
            com.youki.engine.utils.WallpaperTheme.setFromWallpaper(this, !now)
            recreate()
        }
        row(R.drawable.ic_info, R.string.ye_fullscreen_title,
            getString(if (com.youki.engine.utils.MainNav.isFullscreen(this)) R.string.ye_fullscreen_on else R.string.ye_fullscreen_off)) {
            com.youki.engine.utils.MainNav.setFullscreen(this, !com.youki.engine.utils.MainNav.isFullscreen(this))
            recreate()
        }
        header(R.string.ye_settings_engine)
        lateinit var engineSummary: TextView
        engineSummary = row(R.drawable.ic_workshop, R.string.ye_engine_title, engineText()) { chooseEngine { engineSummary } }
        if (com.youki.engine.engine.NativeEngine.load(this)) {
            row(R.drawable.ic_workshop, R.string.ye_native_switch,
                getString(if (com.youki.engine.engine.NativeSwitch.isEnabled(this)) R.string.ye_native_on else R.string.ye_native_off)) {
                com.youki.engine.engine.NativeSwitch.setEnabled(this, !com.youki.engine.engine.NativeSwitch.isEnabled(this))
                recreate()
            }
        }
        assetsSummary = row(R.drawable.ic_workshop, R.string.ye_assets_title, assetsText()) { chooseAssets() }
        lateinit var videoSummary: TextView
        videoSummary = row(R.drawable.ic_info, R.string.ye_video_title, videoText()) { chooseVideo { videoSummary } }
        header(R.string.ye_steam_header)
        lateinit var steamSummary: TextView
        steamSummary = row(R.drawable.ic_workshop, R.string.ye_steam_account, steamText()) { steamAccount { steamSummary } }
        row(R.drawable.ic_workshop, R.string.ye_steam_download, getString(R.string.ye_steam_download_hint)) { steamDownloadDialog() }
        header(R.string.ye_about)
        row(R.drawable.ic_info, R.string.ye_about, getString(R.string.ye_about_summary)) {
            startActivity(Intent(this, AboutActivity::class.java))
        }
    }

    // ── Where Youki is set: Home / Lock / Both ─────────────────────────────
    private fun whereText(): String = WallpaperDestination.describe(this, WallpaperDestination.detect(this))

    override fun onResume() {
        super.onResume()
        whereSummary.text = whereText()   // the user may just have changed it in the system screen
    }

    // ── Row / header builders ──────────────────────────────────────────────
    private fun header(@StringRes title: Int) {
        val h = LayoutInflater.from(this).inflate(R.layout.settings_section_header, list, false) as TextView
        h.setText(title)
        list.addView(h)
    }

    /** Adds a row and returns its summary TextView so it can be updated after a change. */
    private fun row(
        @DrawableRes icon: Int, @StringRes title: Int, summary: CharSequence,
        onClick: () -> Unit
    ): TextView {
        val v = LayoutInflater.from(this).inflate(R.layout.settings_row, list, false)
        v.findViewById<ImageView>(R.id.row_icon).apply {
            setImageResource(icon)
            setColorFilter(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
        }
        v.findViewById<TextView>(R.id.row_title).setText(title)
        val summaryView = v.findViewById<TextView>(R.id.row_summary)
        summaryView.text = summary
        v.setOnClickListener {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastClickAt < 600L) return@setOnClickListener   // double-tap → 2 stacked dialogs/screens
            lastClickAt = now
            onClick()
        }
        list.addView(v)

        // Soft staggered entrance (fade + slight rise), same feel as YoukiShell.
        v.alpha = 0f
        v.translationY = 24f
        v.animate().alpha(1f).translationY(0f)
            .setStartDelay((rowIndex++ * 28L).coerceAtMost(280L))
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        return summaryView
    }
}
