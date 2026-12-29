package com.youki.engine.activities

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Base Activity for every Youki Engine screen.
 *
 * Android 15+ (targetSdk 35) forces edge-to-edge, so the window draws behind
 * the system bars. We keep the window background edge-to-edge (no seam) but
 * pad the content root by the real status-bar / cutout inset so toolbars and
 * buttons never end up underneath the status bar.
 *
 * (Replaces YoukiDex's BaseFontScaleActivity — the app-wide text-size feature
 * was dropped together with the font system.)
 */
open class BaseActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        com.youki.engine.utils.WallpaperTheme.apply(this)   // before super: colors must exist before inflation
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val contentRoot = window.decorView.findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(view.paddingLeft, bars.top, view.paddingRight, bars.bottom)
            insets
        }
    }

    // Bars come back after a dialog or the keyboard: hide them again on screens that use full screen.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) com.youki.engine.utils.MainNav.applyFullscreen(this)
    }
}
