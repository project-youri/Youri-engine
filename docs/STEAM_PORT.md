# Steam Workshop for Wallpaper Engine (plan)

Taken from Apricityx/WorkshopAndroidDownloader (Apache-2.0, commit 002e0b1): `steam-protocol` (login, Steam CM, content servers)
and `workshop-core` (manifests, chunks, checks, file assembly). Both are plain Kotlin/JVM, so they are separate Gradle modules.

## State
- Modules copied and NOT linked to `:app` yet, so `assembleDebug` is unaffected.
- Check them alone:  `./gradlew :steam-protocol:compileKotlin :workshop-core:compileKotlin`
- Protobuf classes are pre-generated (protoc 29.1 for protobuf-javalite 4.29.1) because protoc can't run on a phone.

## Next
1. Fix whatever the first compile reports (JDK 21 -> 17 differences, if any).
2. `:app` depends on both modules (+ `com.github.luben:zstd-jni:1.5.6-9@aar`).
3. Sign-in screen (Settings): username + password + Steam Guard code via `SteamAuthenticationClient`; keep only the refresh token.
4. Workshop source "Steam (Wallpaper Engine)": steamcommunity.com/app/431960/workshop in the WebView, plus a Download button when the page is an item (`?id=`).
5. Download with `WorkshopDownloadEngine`, then import the folder into the library like any Wallpaper Engine project.

## Open questions
- Whether Wallpaper Engine items download without an account that owns the app (not verified).
- Steam / Wallpaper Engine terms for downloading outside the Steam client: read them before releasing.
