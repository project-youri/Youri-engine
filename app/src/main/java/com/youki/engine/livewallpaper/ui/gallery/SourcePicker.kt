package com.youki.engine.livewallpaper.ui.gallery

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youki.engine.R

/**
 * "Which app do you want to pick the file with?" — asked BEFORE the picker opens, like the system's own
 * "Open with" box: choose an app, then [Always] or [Just once].
 *
 *  • Always   → remembered; the next "+" goes straight to that app.
 *  • Just once → asked again next time.
 *  • Long-press "+" in the gallery → forget the remembered app ([reset]).
 *
 * If only one file app exists (or the list can't be read) the picker simply opens.
 */
object SourcePicker {

    private const val PREFS = "youki_engine_prefs"
    private const val KEY_DEFAULT = "picker_default_pkg"

    private fun baseIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }

    private fun intentFor(ri: ResolveInfo) = baseIntent().setClassName(ri.activityInfo.packageName, ri.activityInfo.name)

    /** Every app that can hand us a file, the system "Files" app first. */
    private fun candidates(context: Context): List<ResolveInfo> =
        try {
            context.packageManager.queryIntentActivities(baseIntent(), 0)
                .distinctBy { it.activityInfo.packageName }
                .sortedBy { if (it.activityInfo.packageName.contains("documentsui")) 0 else 1 }
        } catch (_: Throwable) { emptyList() }

    fun hasDefault(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DEFAULT, null) != null

    fun reset(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_DEFAULT).apply()
    }

    /** Calls [launch] with the intent to start (for registerForActivityResult(StartActivityForResult)). */
    fun open(activity: Activity, launch: (Intent) -> Unit) {
        val apps = candidates(activity)
        if (apps.size <= 1) { launch(baseIntent()); return }

        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_DEFAULT, null)
        if (saved != null) {
            val app = apps.firstOrNull { it.activityInfo.packageName == saved }
            if (app != null) { launch(intentFor(app)); return }
            prefs.edit().remove(KEY_DEFAULT).apply()        // that app is gone → ask again
        }

        val pm = activity.packageManager
        val labels = apps.map { it.loadLabel(pm).toString() }.toTypedArray()
        var chosen = 0
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ye_pick_title)
            .setSingleChoiceItems(labels, chosen) { _, which -> chosen = which }
            .setPositiveButton(R.string.ye_pick_always) { _, _ ->
                prefs.edit().putString(KEY_DEFAULT, apps[chosen].activityInfo.packageName).apply()
                launch(intentFor(apps[chosen]))
            }
            .setNeutralButton(R.string.ye_pick_once) { _, _ -> launch(intentFor(apps[chosen])) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
