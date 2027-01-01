package com.youki.engine.utils

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.youki.engine.R
import com.youki.engine.settings.SettingsActivity
import com.youki.engine.workshop.WorkshopActivity

/**
 * The three top-level tabs (Library, Workshop, Settings). Each screen stays its own Activity, but all of them
 * show the same bar, so you can jump between tabs from anywhere. The Library is always at the bottom of the stack.
 */
object MainNav {
    enum class Tab(val id: Int) { LIBRARY(R.id.nav_library), PLAYLISTS(R.id.nav_playlists), WORKSHOP(R.id.nav_workshop), SETTINGS(R.id.nav_settings) }

    /** Puts the tabs around whatever [setContentView] just inflated. */
    fun attach(a: Activity, tab: Tab) {
        val content = a.findViewById<ViewGroup>(android.R.id.content)
        val inner = content.getChildAt(0)
        content.removeView(inner)
        val shell = LayoutInflater.from(a).inflate(R.layout.main_nav_shell, content, false)
        shell.findViewById<FrameLayout>(R.id.yk_shell_content)
            .addView(inner, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        content.addView(shell)
        bind(a, shell, tab)
    }

    /** Wires the bar found inside [root] (also used by the Library, whose layout already contains it). */
    fun bind(a: Activity, root: View, tab: Tab) {
        val rail = root.findViewById<NavigationRailView>(R.id.yk_rail)
        val bottom = root.findViewById<BottomNavigationView>(R.id.yk_bottom_nav)
        listOf<NavigationBarView>(rail, bottom).forEach { nav ->
            nav.selectedItemId = tab.id
            nav.setOnItemSelectedListener { go(a, tab, it.itemId); true }
        }
        place(root)
        edgeToEdge(a, root, bottom)
    }

    /** The Library calls this when it comes back to the front, so its own tab is lit again. */
    fun select(root: View, tab: Tab) {
        root.findViewById<NavigationRailView>(R.id.yk_rail).selectedItemId = tab.id
        root.findViewById<BottomNavigationView>(R.id.yk_bottom_nav).selectedItemId = tab.id
    }

    /** Bottom bar on phones, side rail on wide screens. */
    fun place(root: View) {
        val wide = root.resources.configuration.screenWidthDp >= 600
        root.findViewById<View>(R.id.yk_rail).visibility = if (wide) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.yk_bottom_nav).visibility = if (wide) View.GONE else View.VISIBLE
    }

    private fun go(a: Activity, from: Tab, itemId: Int) {
        val to = Tab.values().first { it.id == itemId }
        if (to == from) return
        when (to) {
            Tab.LIBRARY -> a.finish()
            Tab.PLAYLISTS -> open(a, from, com.youki.engine.livewallpaper.ui.playlists.PlaylistsActivity::class.java)
            Tab.WORKSHOP -> open(a, from, WorkshopActivity::class.java)
            Tab.SETTINGS -> open(a, from, SettingsActivity::class.java)
        }
        @Suppress("DEPRECATION") a.overridePendingTransition(0, 0)
    }

    private fun open(a: Activity, from: Tab, target: Class<*>) {
        a.startActivity(Intent(a, target))
        if (from != Tab.LIBRARY) a.finish()   // tabs replace each other; only the Library stays underneath
    }

    fun isFullscreen(c: android.content.Context) = c.getSharedPreferences("appearance", 0).getBoolean("fullscreen", true)

    fun setFullscreen(c: android.content.Context, on: Boolean) =
        c.getSharedPreferences("appearance", 0).edit().putBoolean("fullscreen", on).apply()

    /** Hides the status and navigation bars (a swipe from the edge shows them for a moment). */
    fun applyFullscreen(a: Activity) {
        if (a.window.decorView.getTag(R.id.yk_shell_root) != true) return
        val c = WindowCompat.getInsetsController(a.window, a.window.decorView)
        if (isFullscreen(a)) {
            c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else c.show(WindowInsetsCompat.Type.systemBars())
    }

    /** Draws behind the system bars and keeps content clear of them and of camera cut-outs. */
    private fun edgeToEdge(a: Activity, root: View, bottom: View) {
        WindowCompat.setDecorFitsSystemWindows(a.window, false)
        a.window.statusBarColor = Color.TRANSPARENT
        a.window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) {
            a.window.attributes = a.window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val night = (root.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(a.window, root).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        // Only OUR root handles the bars. Anything above it (the content frame, AppCompat's own wrappers with
        // fitsSystemWindows) padded as well, which made the big empty band on top.
        var parent = root.parent
        while (parent is View && parent !== a.window.decorView) {
            parent.fitsSystemWindows = false
            ViewCompat.setOnApplyWindowInsetsListener(parent) { v, insets -> v.setPadding(0, 0, 0, 0); insets }
            parent = parent.parent
        }
        a.window.decorView.setTag(R.id.yk_shell_root, true)   // marks screens that follow the full-screen setting
        applyFullscreen(a)
        val basePad = bottom.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // Full screen: the toolbars have their own spacing, no extra band for the camera hole.
            v.setPadding(b.left, if (isFullscreen(a)) 0 else b.top, b.right, 0)
            bottom.setPadding(bottom.paddingLeft, bottom.paddingTop, bottom.paddingRight, basePad + b.bottom)
            WindowInsetsCompat.CONSUMED   // the bar must not apply the insets a second time
        }
        ViewCompat.requestApplyInsets(root)
    }
}
