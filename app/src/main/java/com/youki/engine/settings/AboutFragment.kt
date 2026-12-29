package com.youki.engine.settings

import android.content.Intent
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youki.engine.BuildConfig
import com.youki.engine.R
import com.youki.engine.easteregg.EasterEggActivity

/**
 * About screen — ported 1:1 from YoukiShell's HelpAboutPreferences.
 *
 * Same cards: app identity, Developers, Links (GitHub / Discord / License),
 * Version (animated GIF) and Contributors — all always visible (no Developer-Mode gate).
 *
 * Easter Egg: 7 quick taps on the Version card (all within 1.5 s of the first tap)
 * open [EasterEggActivity]. Watching it for 30 continuous seconds unlocks the "Yuki" row.
 */
class AboutFragment : Fragment(R.layout.fragment_about) {

    // Fixed window from the FIRST tap: all taps must land within EGG_WINDOW_MS or the count restarts.
    private var eggTapCount = 0
    private var eggFirstTapAt = 0L

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<View>(R.id.app_version_title).setOnClickListener { handleVersionTap() }

        bindVersionGif(view.findViewById(R.id.version_gif))
        view.findViewById<TextView>(R.id.about_version_number).text = BuildConfig.VERSION_NAME

        view.findViewById<View>(R.id.row_github).setOnClickListener { openUrl(GITHUB_URL) }
        view.findViewById<View>(R.id.row_discord).setOnClickListener { openUrl(DISCORD_URL) }
        view.findViewById<View>(R.id.row_license).setOnClickListener { openUrl(LICENSE_URL) }

        view.findViewById<View>(R.id.row_app_identity).setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.discord_is_faster_notice)
                .setPositiveButton(R.string.ok, null)
                .show()
        }

        bindDevelopers(view)
        bindContributors(view)
    }

    /** Bundled GIF decoded with Android's own ImageDecoder (works offline, no image library). */
    private fun bindVersionGif(gifView: ImageView) {
        val uri = Uri.parse("android.resource://${requireContext().packageName}/${R.raw.version_gif}")
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
            // Android 8: no ImageDecoder → show the GIF's first frame (still looks right, just not animated)
            try { gifView.setImageURI(uri) } catch (_: Exception) { }
            return
        }
        try {
            val source = ImageDecoder.createSource(requireContext().contentResolver, uri)
            val drawable = ImageDecoder.decodeDrawable(source) { decoder, _, _ ->
                decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
            }
            gifView.setImageDrawable(drawable)
            (drawable as? AnimatedImageDrawable)?.start()
        } catch (_: Exception) {
            try { gifView.setImageURI(uri) } catch (_: Exception) { /* leave empty */ }
        }
    }

    private fun bindDevelopers(root: View) {
        val list = root.findViewById<ViewGroup>(R.id.contributors_list)
        list.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())

        data class Dev(val name: String, val role: String, val iconRes: Int)

        listOf(
            Dev("Mr Youki", getString(R.string.role_app_developer), R.drawable.contributor_mr_youki),
            Dev("MystiKitsu", getString(R.string.role_developer_assistant), R.drawable.contributor_mystikitsu),
            Dev("Yuki", getString(R.string.role_gf_developer), R.drawable.contributor_yuki),
        ).filter { it.name != "Yuki" || yukiUnlocked() }.forEach { d ->
            val row = inflater.inflate(R.layout.contributor_row, list, false)
            row.findViewById<ImageView>(R.id.contributor_avatar).setImageResource(d.iconRes)
            row.findViewById<TextView>(R.id.contributor_name).text = d.name
            row.findViewById<TextView>(R.id.contributor_role).text = d.role
            list.addView(row)
        }
    }

    private fun bindContributors(root: View) {
        val list = root.findViewById<ViewGroup>(R.id.contributors_extra_list)
        list.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())

        data class Person(val name: String, val iconRes: Int)

        listOf(
            Person("Kaito", R.drawable.contributor_vi),
            Person("ユザスキくん", R.drawable.contributor_yuzasuki),
            Person("KNIGHT", R.drawable.contributor_knight),
            Person("Bobby the Cat", R.drawable.contributor_bobby),
            Person("Inter", R.drawable.contributor_inter),
            Person("Farelmalas", R.drawable.contributor_farelmalas),
            Person("Frosty", R.drawable.contributor_frosty),
            Person("NITTANI", R.drawable.contributor_nittani),
        ).chunked(2).forEach { pair ->
            val row = inflater.inflate(R.layout.contributor_row_pair, list, false)
            row.findViewById<ImageView>(R.id.contributor_avatar_start).setImageResource(pair[0].iconRes)
            row.findViewById<TextView>(R.id.contributor_name_start).text = pair[0].name

            val endSlot = row.findViewById<View>(R.id.contributor_slot_end)
            val second = pair.getOrNull(1)
            if (second != null) {
                row.findViewById<ImageView>(R.id.contributor_avatar_end).setImageResource(second.iconRes)
                row.findViewById<TextView>(R.id.contributor_name_end).text = second.name
            } else {
                endSlot.visibility = View.INVISIBLE // keep the slot so the first person doesn't stretch
            }
            list.addView(row)
        }
    }

    /** Set by EasterEggActivity after 30 continuous seconds of watching. */
    private fun yukiUnlocked() =
        EasterEggActivity.prefs(requireContext()).getBoolean(EasterEggActivity.PREF_YUKI_UNLOCKED, false)

    /** Reloads the Developers card when coming back from the egg, so Yuki appears right away. */
    override fun onResume() {
        super.onResume()
        view?.let { bindDevelopers(it) }
    }

    private fun handleVersionTap() {
        val now = System.currentTimeMillis()
        if (eggTapCount == 0 || now - eggFirstTapAt > EGG_WINDOW_MS) {
            eggTapCount = 1
            eggFirstTapAt = now
        } else {
            eggTapCount++
        }
        if (eggTapCount >= EGG_TAPS) {
            eggTapCount = 0
            startActivity(Intent(requireContext(), EasterEggActivity::class.java))
            @Suppress("DEPRECATION")
            requireActivity().overridePendingTransition(android.R.anim.fade_in, 0)
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) { /* no browser installed */ }
    }

    companion object {
        private const val EGG_TAPS = 7
        private const val EGG_WINDOW_MS = 1500L
        // TODO: point GITHUB_URL at the Youki Engine repo once it exists.
        private const val GITHUB_URL = "https://github.com/project-youri"
        private const val DISCORD_URL = "https://discord.gg/mKkaMxd5M2"
        private const val LICENSE_URL = "https://www.gnu.org/licenses/gpl-3.0.html"
    }
}
