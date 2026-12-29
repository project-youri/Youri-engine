package com.youki.engine.livewallpaper.ui

import android.app.Activity
import android.app.WallpaperInfo
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import com.youki.engine.R
import com.youki.engine.livewallpaper.data.WallpaperSlot
import com.youki.engine.livewallpaper.service.YoukiGLWallpaperService

/**
 * Where is Youki set as the system wallpaper — Home, Lock, or both?
 *
 * The system picker decides that (not us), so the only way to "know" is to ask the system afterwards.
 * That is how other wallpaper apps can say "detected: lock screen":
 *
 *  • Android 14+  : getWallpaperInfo(FLAG_SYSTEM) and getWallpaperInfo(FLAG_LOCK) — one answer per screen.
 *  • Android 7–13 : a live wallpaper is on home if getWallpaperInfo() is ours. The lock screen follows
 *                   the same live wallpaper unless it has its OWN image — and getWallpaperId(FLAG_LOCK)
 *                   is negative exactly when it doesn't.
 *  • Android < 7  : always both.
 */
object WallpaperDestination {

    enum class Where { NONE, HOME, LOCK, BOTH }

    /**
     * Set when we send the user to the system wallpaper screen; the Gallery reads and clears it when
     * the user comes back, and then tells them what was detected.
     */
    @Volatile var reportPending = false

    private fun isOurs(context: Context, info: WallpaperInfo?): Boolean =
        info != null &&
            info.packageName == context.packageName &&
            info.serviceName == YoukiGLWallpaperService::class.java.name

    fun detect(context: Context): Where {
        val wm = WallpaperManager.getInstance(context)
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                val home = isOurs(context, wm.getWallpaperInfo(WallpaperManager.FLAG_SYSTEM))
                val lock = isOurs(context, wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK))
                when {
                    home && lock -> Where.BOTH
                    home -> Where.HOME
                    lock -> Where.LOCK
                    else -> Where.NONE
                }
            } else {
                @Suppress("DEPRECATION")
                val home = isOurs(context, wm.wallpaperInfo)
                if (!home) {
                    Where.NONE
                } else {
                    val lockFollowsHome =
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.N ||
                            wm.getWallpaperId(WallpaperManager.FLAG_LOCK) < 0
                    if (lockFollowsHome) Where.BOTH else Where.HOME
                }
            }
        } catch (_: Exception) {
            @Suppress("DEPRECATION")
            if (isOurs(context, wm.wallpaperInfo)) Where.BOTH else Where.NONE
        }
    }

    fun describe(context: Context, where: Where): String = context.getString(
        when (where) {
            Where.NONE -> R.string.ye_where_none
            Where.HOME -> R.string.ye_where_home
            Where.LOCK -> R.string.ye_where_lock
            Where.BOTH -> R.string.ye_where_both
        }
    )

    /**
     * True when the slots the user just chose need the system screen: e.g. they picked a LOCK slot
     * but Youki isn't on the lock screen yet. (If everything they picked is already covered, the
     * running service just picks the change up by itself — no system screen needed.)
     */
    fun needsSystemScreen(context: Context, slots: Set<WallpaperSlot>): Boolean {
        val where = detect(context)
        val wantsHome = slots.any { !it.isLock }
        val wantsLock = slots.any { it.isLock }
        val homeOk = !wantsHome || where == Where.HOME || where == Where.BOTH
        val lockOk = !wantsLock || where == Where.LOCK || where == Where.BOTH
        return !(homeOk && lockOk)
    }

    /** The system "set live wallpaper" confirmation for Youki; falls back to the general chooser. */
    fun changeIntent(context: Context): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(context, YoukiGLWallpaperService::class.java)
            )
        }

    /** Opens the system screen. Returns false if this device has neither screen. */
    fun openPicker(activity: Activity): Boolean {
        reportPending = true
        return try {
            activity.startActivity(changeIntent(activity))
            true
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
                true
            } catch (_: Exception) {
                reportPending = false
                false
            }
        }
    }
}
