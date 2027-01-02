package com.youki.engine.steam

import android.content.Context
import android.widget.Toast
import com.youki.engine.R
import com.youki.engine.livewallpaper.we.WeImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import top.apricityx.workshop.steam.protocol.OkHttpSteamCmSession
import top.apricityx.workshop.steam.protocol.SteamAccountSession
import top.apricityx.workshop.steam.protocol.SteamAuthSessionDetails
import top.apricityx.workshop.steam.protocol.SteamAuthenticationClient
import top.apricityx.workshop.steam.protocol.SteamDirectoryClient
import top.apricityx.workshop.steam.protocol.SteamGuardChallengeType
import top.apricityx.workshop.workshop.DownloadEvent
import top.apricityx.workshop.workshop.DownloadState
import top.apricityx.workshop.workshop.WorkshopDownloadEngine
import top.apricityx.workshop.workshop.WorkshopDownloadRequest
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Steam sign-in and Wallpaper Engine Workshop downloads (protocol code from WorkshopAndroidDownloader). */
object SteamManager {
    private const val WALLPAPER_ENGINE_APP = 431960
    private val http by lazy { OkHttpClient() }
    // Outlives screens: a download keeps going when you leave the Workshop.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = ConcurrentHashMap.newKeySet<String>()

    /** The id in a Workshop item link, or a bare number. */
    fun itemId(text: String): String? {
        val t = text.trim()
        if (t.matches(Regex("\\d{6,20}"))) return t
        if (!t.contains("steamcommunity.com") || !t.contains("filedetails")) return null
        return Regex("[?&]id=(\\d{6,20})").find(t)?.groupValues?.get(1)
    }

    /**
     * Signs in. [askCode] is called when Steam Guard wants a code; return "" to approve in the Steam app instead,
     * or null to give up.
     */
    suspend fun signIn(c: Context, user: String, password: String, askCode: suspend (email: Boolean) -> String?): String {
        val auth = SteamAuthenticationClient(SteamDirectoryClient(http)) { OkHttpSteamCmSession(http) }
        val session = withContext(Dispatchers.IO) { auth.beginAuthSession(SteamAuthSessionDetails(username = user, password = password)) }
        try {
            val needsCode = session.challenges.firstOrNull {
                it.type == SteamGuardChallengeType.DeviceCode || it.type == SteamGuardChallengeType.EmailCode
            }
            if (needsCode != null) {
                val code = askCode(needsCode.type == SteamGuardChallengeType.EmailCode) ?: error(c.getString(R.string.ye_steam_cancelled))
                if (code.isNotBlank()) withContext(Dispatchers.IO) { session.submitGuardCode(needsCode.type, code.trim()) }
            }
            val result = withContext(Dispatchers.IO) { withTimeout(120_000) { session.awaitResult() } }
            SteamTokenStore.save(c, SteamAccountSession(accountName = result.accountName, steamId = result.steamId, refreshToken = result.refreshToken))
            return result.accountName
        } finally {
            session.close()
        }
    }

    /** Downloads a Workshop item and adds it to the library. Progress and the result are shown as toasts. */
    fun download(context: Context, id: String) {
        val app = context.applicationContext
        if (!running.add(id)) return
        fun toast(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()
        toast(app.getString(R.string.ye_steam_downloading))
        scope.launch {
            val out = File(app.cacheDir, "steam/$id")
            try {
                val account = SteamTokenStore.load(app)
                var failed = false
                var lastLog = ""
                withContext(Dispatchers.IO) {
                    out.deleteRecursively()
                    val engine = WorkshopDownloadEngine.createDefault(
                        client = http,
                        sessionConnector = { session, servers ->
                            if (account == null) session.connectAnonymous(servers)
                            else session.connectWithRefreshToken(servers, account)
                        },
                        allowPublicCdnFallbackOnSessionFailure = account == null,
                    )
                    engine.download(
                        WorkshopDownloadRequest(appId = WALLPAPER_ENGINE_APP.toUInt(), publishedFileId = id.toULong(), outputDir = out)
                    ).collect { event ->
                        if (event is DownloadEvent.LogAppended) lastLog = event.line
                        if (event is DownloadEvent.StateChanged && event.state == DownloadState.Failed) failed = true
                        if (event is DownloadEvent.Failed) { failed = true; lastLog = event.message }
                    }
                }
                check(!failed) { lastLog }
                val result = withContext(Dispatchers.IO) { import(app, out, id) }
                check(result is WeImporter.Result.Ok) { app.getString(R.string.ye_steam_not_importable) }
                toast(app.getString(R.string.ye_steam_done))
            } catch (t: Throwable) {
                val hint = when {
                    SteamTokenStore.load(app) == null -> "\n" + app.getString(R.string.ye_steam_sign_in_hint)
                    t.message?.contains("401") == true -> "\n" + app.getString(R.string.ye_steam_401_hint)
                    else -> ""
                }
                toast(app.getString(R.string.ye_steam_failed, (t.message ?: t.javaClass.simpleName).take(160)) + hint)
            } finally {
                withContext(Dispatchers.IO) { out.deleteRecursively() }
                running.remove(id)
            }
        }
    }

    private fun import(c: Context, dir: File, id: String): WeImporter.Result {
        File(dir, "download.log").delete()
        File(dir, "metadata.json").delete()
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        check(files.isNotEmpty()) { "Nothing was downloaded" }
        // A project folder (project.json / .pkg) is imported as it is; a lone video or archive as a single file.
        if (File(dir, "project.json").isFile || files.any { it.extension.lowercase() in setOf("pkg", "mpkg") }) {
            return WeImporter.importProjectFolder(c, dir, "workshop_$id")
        }
        val main = files.maxByOrNull { it.length() }!!
        return WeImporter.importLocal(c, main, main.nameWithoutExtension, main.extension)
    }
}
