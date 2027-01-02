package com.youki.engine.utils

import android.app.Activity
import android.app.WallpaperManager
import android.os.Build
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.youki.engine.crash.CrashReporter

/**
 * Makes every screen of the app take its colors from the wallpaper.
 *
 * Plain DynamicColors uses the SYSTEM palette — which only follows the wallpaper if the phone's ROM
 * implements Material You properly. Some ROMs (the screenshots: itel/Transsion) keep the stock blue
 * palette no matter what wallpaper is set, so the app never changed color.
 *
 * Fix: ask the system for the wallpaper's own colors (the ones our engine reports through
 * onComputeColors) and hand that color to Material as a "content-based" seed. Material builds the
 * whole palette from it — independent of how good the ROM's Material You is.
 * Falls back to the normal system palette when the wallpaper colors aren't known yet.
 */
object WallpaperTheme {

    /** Call BEFORE super.onCreate() of every Activity, so the colors exist before any view is inflated. */
    fun apply(activity: Activity) {
        try {
            // Off by default: a grey or odd wallpaper made grey or clashing screens. Can be turned on in Settings > Appearance.
            if (!fromWallpaper(activity)) return
            if (!DynamicColors.isDynamicColorAvailable()) return   // Android 12+ on a supported ROM
            val builder = DynamicColorsOptions.Builder()
            seedColor(activity)?.let { builder.setContentBasedSource(it) }
            DynamicColors.applyToActivityIfAvailable(activity, builder.build())
        } catch (t: Throwable) {
            // Colors are cosmetic: a failure here must never stop the screen from opening.
            CrashReporter.logNonFatal(activity.applicationContext, "WallpaperTheme.apply", t)
        }
    }

    fun fromWallpaper(c: android.content.Context) = c.getSharedPreferences("appearance", 0).getBoolean("wallpaper_colors", false)

    fun setFromWallpaper(c: android.content.Context, on: Boolean) =
        c.getSharedPreferences("appearance", 0).edit().putBoolean("wallpaper_colors", on).apply()

    /** The dominant color of the current system wallpaper, or null if the system doesn't know it. */
    private fun seedColor(activity: Activity): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
        return try {
            WallpaperManager.getInstance(activity)
                .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?.primaryColor?.toArgb()
        } catch (_: Throwable) { null }
    }
}
