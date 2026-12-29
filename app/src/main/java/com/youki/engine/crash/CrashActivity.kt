package com.youki.engine.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity
import com.youki.engine.livewallpaper.ui.gallery.GalleryActivity

/**
 * Crash screen — ported from YoukiDEX's DebugActivity.
 * Shows the report with: Copy · Open Issue (copies, then opens GitHub issues) · Open app again.
 * Reads the report from the Intent (opened right after a crash) or from disk (opened by the
 * Gallery after a crash in the ":wallpaper" process), and clears the pending file so it shows once.
 */
class CrashActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val report = intent.getStringExtra(EXTRA_REPORT) ?: CrashReporter.readPending(this)
        if (report == null) { finish(); return }
        CrashReporter.clearPending(this)   // shown once — also stops any crash→dialog→crash loop

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.something_wrong)
            .setMessage(report)
            .setPositiveButton(R.string.copy_log) { _, _ ->
                copy(report)
                finish()
            }
            .setNeutralButton(R.string.open_github_issue) { _, _ ->
                copy(report)
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ISSUES_URL)))
                } catch (_: Exception) { /* no browser */ }
                finish()
            }
            .setNegativeButton(R.string.open_again) { _, _ ->
                startActivity(Intent(this, GalleryActivity::class.java))
                finish()
            }
            .setCancelable(false)
            .show()
    }

    private fun copy(report: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Youri Engine crash log", report))
        // Android 13+ shows its own "Copied" confirmation.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.log_copied_toast, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_REPORT = "report"
        // TODO: point at the Youki Engine repo once it exists.
        private const val ISSUES_URL = "https://github.com/project-youri/youri-engine/issues"
    }
}
