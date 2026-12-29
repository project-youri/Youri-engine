package com.youki.engine.permissions

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.youki.engine.R
import com.youki.engine.activities.BaseActivity
import com.youki.engine.utils.StorageAccess

/**
 * The three permissions the engine cares about:
 *  1. Battery  — exempt from battery optimization so the wallpaper isn't killed.
 *  2. Notification access — read the playing song's title + cover (MediaSession).
 *  3. Storage — All-files access (MANAGE_EXTERNAL_STORAGE) on Android 11+, the normal
 *     read/write storage permissions on Android 8–10. The ONLY storage permission the
 *     engine uses: the wallpaper reads videos straight from the folders, and the
 *     Workshop saves downloads there.
 *  4. Record audio — required by android.media.audiofx.Visualizer. We do NOT
 *     record the microphone; we only analyse the frequencies of what is playing.
 */
class PermissionsActivity : BaseActivity() {

    private class Row(val status: ImageView, val summary: TextView, val button: MaterialButton)

    private lateinit var battery: Row
    private lateinit var notifications: Row
    private lateinit var storage: Row
    private lateinit var audio: Row

    // Android 8–10: the normal storage permissions (there is no "all files access" before Android 11)
    private val requestLegacyStorage =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private val requestAudio =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_permissions)

        findViewById<MaterialToolbar>(R.id.permissions_toolbar)
            .setNavigationOnClickListener { finish() }

        battery = row(R.id.perm_battery_status, R.id.perm_battery_summary, R.id.perm_battery_button)
        notifications = row(R.id.perm_notif_status, R.id.perm_notif_summary, R.id.perm_notif_button)
        storage = row(R.id.perm_storage_status, R.id.perm_storage_summary, R.id.perm_storage_button)
        audio = row(R.id.perm_audio_status, R.id.perm_audio_summary, R.id.perm_audio_button)

        battery.button.setOnClickListener { requestBattery() }
        storage.button.setOnClickListener { requestAllFilesAccess() }
        notifications.button.setOnClickListener { openNotificationAccess() }
        audio.button.setOnClickListener { requestAudio.launch(Manifest.permission.RECORD_AUDIO) }
    }

    override fun onResume() {
        super.onResume()
        refresh() // the user comes back from system settings → re-check everything
    }

    private fun row(status: Int, summary: Int, button: Int) =
        Row(findViewById(status), findViewById(summary), findViewById(button))

    private fun refresh() {
        bind(battery, isBatteryExempt(), R.string.ye_perm_battery_summary)
        bind(notifications, hasNotificationAccess(), R.string.ye_perm_notif_summary)
        bind(storage, StorageAccess.hasAccess(this), R.string.ye_perm_storage_summary)
        bind(audio, hasAudioPermission(), R.string.ye_perm_audio_summary)
    }

    private fun bind(row: Row, granted: Boolean, summaryRes: Int) {
        row.summary.setText(summaryRes)
        row.status.setImageResource(if (granted) R.drawable.ic_granted else R.drawable.ic_alert)
        row.button.setText(if (granted) R.string.ye_perm_granted else R.string.ye_perm_grant)
        row.button.isEnabled = !granted
    }

    // ── 1. Battery ─────────────────────────────────────────────────────────
    private fun isBatteryExempt(): Boolean =
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun requestBattery() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            // Some OEM builds block the direct dialog — fall back to the list screen.
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    // ── All-files access (MANAGE_EXTERNAL_STORAGE) ─────────────────────────
    private fun requestAllFilesAccess() {
        if (!StorageAccess.USES_ALL_FILES_ACCESS) {
            requestLegacyStorage.launch(StorageAccess.LEGACY_PERMISSIONS)
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    // ── 2. Notification access (NotificationListenerService) ───────────────
    private fun hasNotificationAccess(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun openNotificationAccess() {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    // ── 3. Record audio ────────────────────────────────────────────────────
    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}
