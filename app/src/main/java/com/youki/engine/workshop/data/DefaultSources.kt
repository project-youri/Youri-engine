package com.youki.engine.workshop.data

object DefaultSources {

    fun list(): List<WorkshopSource> = listOf(

        // ── Wallpapers ─────────────────────────────────────────────────────

        WorkshopSource(
            searchUrlTemplate = "https://motionbgs.com/tag:%s/",
            browseUrlTemplate = "https://motionbgs.com/",
            displayName       = "MotionBGs",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://www.desktophut.com/search/%s",
            browseUrlTemplate = "https://www.desktophut.com/",
            displayName       = "DesktopHut",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        // Resolved issue: unnecessary sites. LiveWall and WallpaperFlare were removed from the
        // default sources based on an explicit request — they used to be added
        // automatically for every new user despite not being needed. Existing users
        // who already had these two sources are handled in WorkshopDatabase
        // .onUpgrade(), where we added an explicit step to delete them (only if
        // isCustom=0, i.e. the user didn't manually add them with the exact same
        // name) during the database upgrade.
        //
        // Resolved issue: moved to direct WebView. MyLiveWallpapers was removed from the
        // default sources since the app now uses a direct WebView browsing flow
        // instead of the custom scraping/ad-bypass workaround this site needed.
        // See WorkshopDatabase.onUpgrade() for the matching cleanup step for
        // existing users.

        WorkshopSource(
            searchUrlTemplate = "https://wallsflow.com/?do=search&subaction=search&story=%s",
            browseUrlTemplate = "https://wallsflow.com/live-wallpapers/",
            displayName       = "WallsFlow",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://mylivewallpapers.com/?s=%s",
            browseUrlTemplate = "https://mylivewallpapers.com/",
            displayName       = "MyLiveWallpapers",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://backiee.com/search?q=%s",
            browseUrlTemplate = "https://backiee.com/",
            displayName       = "Backiee",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://livelywallpaper.app/live-wallpapers/?s=%s",
            browseUrlTemplate = "https://livelywallpaper.app/live-wallpapers/",
            displayName       = "Lively Wallpaper",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://wallpaperwaves.com/?s=%s",
            browseUrlTemplate = "https://wallpaperwaves.com/",
            displayName       = "WallpaperWaves",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://vsthemes.org/en/index.php?do=search&subaction=search&story=%s",
            browseUrlTemplate = "https://vsthemes.org/en/wallpapers/",
            displayName       = "VSThemes",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://4kwallpapers.com/search/?text=%s",
            browseUrlTemplate = "https://4kwallpapers.com/",
            displayName       = "4K Wallpapers",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://alphacoders.com/search?search=%s",
            browseUrlTemplate = "https://alphacoders.com/",
            displayName       = "Alpha Coders",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),



        WorkshopSource(
            searchUrlTemplate = "https://wallpapersden.com/search/?q=%s",
            browseUrlTemplate = "https://wallpapersden.com/tag/anime-wallpapers/",
            displayName       = "WallpapersDen Anime",
            contentType       = "WALLPAPER",
            isCustom          = false
        ),

        WorkshopSource(
            searchUrlTemplate = "https://moewalls.com/?s=%s",
            browseUrlTemplate = "https://moewalls.com/",
            displayName       = "MoeWalls",
            contentType       = "WALLPAPER",
            isCustom          = false
        )
    )
}
