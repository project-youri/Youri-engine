package com.youki.engine.engine

import android.content.Context
import android.os.Build
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/**
 * Downloads the native engine (youri-engine-core) from its GitHub releases, checks the signature and keeps it in the
 * app's private folder. Meant for builds installed outside Google Play, which does not allow downloaded native code.
 */
object EngineManager {
    private const val REPO = "project-youri/youri-engine-core"
    private const val LIB = "libyouriengine.so"
    private const val API_VERSION = NativeEngine.API_VERSION

    /**
     * Ed25519 public key of the release signing key, base64 (raw 32 bytes). Empty until the key exists:
     * nothing is installed without a signature that checks out. See the youri-engine-core README.
     */
    const val PUBLIC_KEY_B64 = ""

    class Release(val tag: String, val assets: Map<String, String>)

    private fun dir(c: Context) = File(c.filesDir, "engine")
    fun installedTag(c: Context): String? = File(dir(c), "tag.txt").takeIf { it.isFile }?.readText()?.trim()
    fun isInstalled(c: Context) = File(dir(c), LIB).isFile && installedTag(c) != null
    fun libraryFile(c: Context) = File(dir(c), LIB)

    /** Latest release, or null when none is published. Call off the main thread. */
    fun latest(): Release? {
        val json = JSONObject(get("https://api.github.com/repos/$REPO/releases/latest") ?: return null)
        val arr = json.optJSONArray("assets") ?: return null
        val assets = (0 until arr.length()).associate {
            val a = arr.getJSONObject(it); a.getString("name") to a.getString("browser_download_url")
        }
        return Release(json.optString("tag_name"), assets)
    }

    /** Throws with a readable message on any problem; nothing is kept unless every check passes. Off the main thread. */
    fun install(c: Context, r: Release) {
        require(PUBLIC_KEY_B64.isNotEmpty()) { "The signing key is not set in this build" }
        val lib = r.assets[LIB]?.let { download(it) } ?: error("$LIB is missing in release ${r.tag}")
        val manifest = r.assets["manifest.json"]?.let { download(it) } ?: error("manifest.json is missing")
        val libSig = r.assets["$LIB.sig"]?.let { download(it) } ?: error("$LIB.sig is missing")
        val manifestSig = r.assets["manifest.json.sig"]?.let { download(it) } ?: error("manifest.json.sig is missing")

        check(verify(lib, libSig)) { "Signature of $LIB does not match" }
        check(verify(manifest, manifestSig)) { "Signature of manifest.json does not match" }
        val m = JSONObject(String(manifest))
        check(m.optInt("engine_api") == API_VERSION) { "This app needs engine API $API_VERSION, the release has ${m.optInt("engine_api")}" }
        check(Build.SUPPORTED_ABIS.contains(m.optString("abi"))) { "Release is for ${m.optString("abi")}, not for this phone" }

        val d = dir(c); d.deleteRecursively(); d.mkdirs()
        File(d, LIB).apply { writeBytes(lib); setReadOnly() }   // Android 14+: loaded code must be read-only
        // Prove it loads and speaks our version before calling it installed.
        try {
            System.load(File(d, LIB).absolutePath)
            check(NativeEngine.apiVersion() == API_VERSION) { "The library reports another engine API" }
        } catch (e: Throwable) { d.deleteRecursively(); throw e }
        File(d, "tag.txt").writeText(r.tag)
    }

    fun uninstall(c: Context) { dir(c).deleteRecursively() }

    private fun verify(data: ByteArray, sig: ByteArray): Boolean = try {
        val key = Ed25519PublicKeyParameters(Base64.getDecoder().decode(PUBLIC_KEY_B64), 0)
        Ed25519Signer().apply { init(false, key); update(data, 0, data.size) }.verifySignature(sig)
    } catch (_: Exception) { false }

    private fun get(url: String): String? = (URL(url).openConnection() as HttpURLConnection).run {
        setRequestProperty("Accept", "application/vnd.github+json"); connectTimeout = 15_000; readTimeout = 30_000
        try { if (responseCode == 200) inputStream.bufferedReader().readText() else null } finally { disconnect() }
    }

    private fun download(url: String): ByteArray = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
        try { check(responseCode == 200) { "Download failed ($responseCode)" }; inputStream.readBytes() } finally { disconnect() }
    }
}
