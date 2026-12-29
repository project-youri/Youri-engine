package com.youki.engine.livewallpaper.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youki.engine.R
import com.youki.engine.livewallpaper.data.WallpaperConfigRepository
import com.youki.engine.livewallpaper.data.WallpaperSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The "where should this wallpaper go?" flow, shared by the Gallery and the Editor.
 *
 *  • FIRST wallpaper ever (nothing assigned yet) → goes to all 4 slots, no question asked.
 *  • Any later one → a simple list:  Home·Portrait · Home·Landscape · Lock·Portrait · Lock·Landscape
 *    (tick one or several). The slots you don't tick keep their current wallpaper.
 */
object SlotPicker {

    private val ORDER = listOf(
        WallpaperSlot.HOME_PORTRAIT, WallpaperSlot.HOME_LANDSCAPE,
        WallpaperSlot.LOCK_PORTRAIT, WallpaperSlot.LOCK_LANDSCAPE
    )

    fun label(context: Context, slot: WallpaperSlot): String = context.getString(
        when (slot) {
            WallpaperSlot.HOME_PORTRAIT  -> R.string.ye_slot_home_portrait
            WallpaperSlot.HOME_LANDSCAPE -> R.string.ye_slot_home_landscape
            WallpaperSlot.LOCK_PORTRAIT  -> R.string.ye_slot_lock_portrait
            WallpaperSlot.LOCK_LANDSCAPE -> R.string.ye_slot_lock_landscape
        }
    )

    /**
     * [onApplied] runs on the main thread after the database write finished
     * (so a service that is started right after it already sees the new assignment),
     * and receives the slots that were just assigned.
     */
    fun apply(
        context: Context,
        scope: CoroutineScope,
        videoUri: String,
        onApplied: (Set<WallpaperSlot>) -> Unit
    ) {
        val repo = WallpaperConfigRepository.get(context)
        scope.launch {
            try {
                val first = withContext(Dispatchers.IO) { !repo.hasAnyAssignment() }
                if (first) {
                    withContext(Dispatchers.IO) { repo.assignAll(videoUri) }
                    onApplied(ORDER.toSet())
                } else {
                    showDialog(context, scope, repo, videoUri, onApplied)
                }
            } catch (e: Exception) {
                // Say what went wrong (and keep a report for the crash screen) instead of doing nothing.
                com.youki.engine.crash.CrashReporter.logNonFatal(context.applicationContext, "SlotPicker.apply", e)
                android.widget.Toast.makeText(
                    context, "Couldn't apply: ${e.message ?: e.javaClass.simpleName}", android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showDialog(
        context: Context,
        scope: CoroutineScope,
        repo: WallpaperConfigRepository,
        videoUri: String,
        onApplied: (Set<WallpaperSlot>) -> Unit
    ) {
        fun assign(slots: Set<WallpaperSlot>) {
            scope.launch {
                withContext(Dispatchers.IO) { repo.assign(videoUri, slots) }
                onApplied(slots)
            }
        }

        val labels = ORDER.map { label(context, it) }.toTypedArray()
        val checked = BooleanArray(ORDER.size)

        val dialog: AlertDialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.ye_slot_title)
            .setMultiChoiceItems(labels, checked) { d, which, isChecked ->
                checked[which] = isChecked
                (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checked.any { it }
            }
            .setPositiveButton(R.string.lw_apply) { _, _ ->
                assign(ORDER.filterIndexed { i, _ -> checked[i] }.toSet())
            }
            .setNeutralButton(R.string.ye_slot_all) { _, _ -> assign(ORDER.toSet()) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        // "Apply" stays disabled until at least one slot is ticked.
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false }
        dialog.show()
    }
}
