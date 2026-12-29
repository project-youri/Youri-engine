package com.youki.engine.utils

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat

/**
 * One place that answers "can the engine read/write wallpaper files?" on every Android version.
 *
 *  • Android 11+ (API 30+): All-files access (MANAGE_EXTERNAL_STORAGE) — the only storage permission.
 *  • Android 8–10 (API 26–29): that permission doesn't exist, so the normal READ + WRITE
 *    storage permissions play the same role (the manifest limits them to API ≤ 29).
 */
object StorageAccess {

    val USES_ALL_FILES_ACCESS: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    val LEGACY_PERMISSIONS = arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
    )

    fun hasAccess(context: Context): Boolean =
        if (USES_ALL_FILES_ACCESS) {
            Environment.isExternalStorageManager()
        } else {
            LEGACY_PERMISSIONS.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        }
}
