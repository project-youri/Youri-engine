package com.youki.engine.engine

import android.content.Context
import android.os.Build
import android.util.Base64
import com.youki.engine.BuildConfig
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Downloads the scene engine (youri-engine-core) from its GitHub releases, so the APK stays small and the engine
 * can be updated on its own. Nothing is installed unless its signature matches the key built into this app.
 * (Google Play does not allow downloaded native code: this is for APKs from GitHub.)
 */
object EngineManager {
    private const val REPO = "project-youri/youri-engine-core"
    private const val LIB = "libyouriengine.so"

    class Release(val tag: String, val assets: Map<String, String>)

    private fun dir(c: Context) = File(c.filesDir, "engine")
    fun libraryFile(c: Context) = File(dir(c), LIB)
    fun installedTag(c: Context): String? = File(dir(c), "tag.txt").takeIf { it.isFile }?.readText()?.trim()
    fun isInstalled(c: Context) = libraryFile(c).isFile && installedTag(c) != null

    /** Latest release, or null when none is published. Call off the main thread. */
    fun latest(): Release? {
        val json = JSONObject(String(fetch("https://api.github.com/repos/$REPO/releases/latest") ?: return null))
        val arr = json.optJSONArray("assets") ?: return null
        val assets = (0 until arr.length()).associate {
            val a = arr.getJSONObject(it); a.getString("name") to a.getString("browser_download_url")
        }
        return Release(json.optString("tag_name"), assets)
    }

    /** Throws with a readable message; nothing is kept unless every check passes. Call off the main thread. */
    fun install(c: Context, r: Release) {
        require(BuildConfig.ENGINE_PUBLIC_KEY.isNotEmpty()) { "This build has no engine signing key (engine_public_key.txt)" }
        fun asset(name: String): ByteArray =
            fetch(r.assets[name] ?: error("$name is missing in release ${r.tag}")) ?: error("Could not download $name")

        val manifest = asset("manifest.json")
        check(verify(manifest, asset("manifest.json.sig"))) { "Signature of manifest.json does not match" }
        val m = JSONObject(String(manifest))
        check(m.optInt("engine_api") == NativeEngine.API_VERSION) {
            "This app needs engine API ${NativeEngine.API_VERSION}, the release has ${m.optInt("engine_api")}"
        }
        check(Build.SUPPORTED_ABIS.contains(m.optString("abi"))) { "The release is for ${m.optString("abi")}, not for this phone" }
        val lib = asset(LIB)
        check(verify(lib, asset("$LIB.sig"))) { "Signature of $LIB does not match" }

        val d = dir(c); d.deleteRecursively(); d.mkdirs()
        libraryFile(c).apply { writeBytes(lib); setReadOnly() }   // Android 14+: loaded code must be read-only
        File(d, "tag.txt").writeText(r.tag)
    }

    fun uninstall(c: Context) { dir(c).deleteRecursively() }

    // ECDSA P-256 with SHA-256: built into every Android version, so no crypto library is shipped.
    private fun verify(data: ByteArray, sig: ByteArray): Boolean = try {
        val key = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.decode(BuildConfig.ENGINE_PUBLIC_KEY, Base64.DEFAULT)))
        Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(data); verify(sig) }
    } catch (_: Exception) { false }

    private fun fetch(url: String): ByteArray? = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
        try { if (responseCode == 200) inputStream.readBytes() else null } finally { disconnect() }
    }
}
