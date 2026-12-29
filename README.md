# Youri Engine

Live wallpapers for Android: video, web pages and Wallpaper Engine scenes.
A fork of [YoukiDEX](https://github.com/mrYouki/YoukiDex-Android-Desktop), part of [Project Youri](https://github.com/project-youri).

> Independent project. Not affiliated with, or endorsed by, Wallpaper Engine or its developers.
> **Early stage:** large parts are new and have had little testing. Expect bugs.

## Features
- **Video wallpapers** played with libmpv, with a cap on output resolution (720p / 1080p / 1440p / original) and a quality profile.
- **Wallpaper Engine content**: scenes (own renderer, with particles, effects, SceneScript and touch input), web and image wallpapers.
  Scenes need Wallpaper Engine's `assets` folder from **your own copy** of the app: import it as a `.zip` under *Settings*. It is not included.
- **Library**: search, type filters, favourites, folders, folder playlists (change every 5–60 min), details sheet.
- Responsive layout: bottom bar on phones, side rail and side sheet on wide screens.
- Workshop browser and downloader, editor, `.youki` packages (a wallpaper plus its settings).

## Build
Android Studio or `./gradlew assembleDebug` (JDK 17). A GitHub Actions workflow builds the APK.
The native engine (`youri-engine-core`) is developed separately and is not used yet.

## Related
- [youri-engine-core](https://github.com/project-youri/youri-engine-core): linux-wallpaperengine ported to Android (work in progress).

## License
Copyright (c) 2026 mrYouki and Project Youri contributors.
GPL-3.0, see [LICENSE](LICENSE). Third-party components are listed in [NOTICE](NOTICE).
