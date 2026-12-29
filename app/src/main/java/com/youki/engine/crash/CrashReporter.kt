package com.youki.engine.crash

import android.content.Context
import android.os.Build
import com.youki.engine.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash report builder + the on-disk "pending report" slot.
 *
 * Why a FILE and not just an Intent extra (the way YoukiDEX did it): the app has TWO processes —
 * the UI and ":wallpaper" (the live-wallpaper service). A crash in the wallpaper process must not
 * throw a dialog over the user's home screen, but it must not be lost either. Both processes share
 * filesDir, so the report is written there and the UI shows it the next time the app is opened.
 */
object CrashReporter {

    private const val FILE_NAME = "last_crash.txt"
    private const val MAX_CHARS = 60_000   // keeps the dialog / clipboard / intent sane

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    /** Full report: header (app/device/process/thread) + the whole cause chain. */
    fun buildReport(context: Context, thread: Thread?, throwable: Throwable, processName: String): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))   // includes every "Caused by:" with its trace
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return buildString {
            append("Youri Engine ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) — crash report\n")
            append("Time: $time\n")
            append("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            append("Process: $processName\n")
            if (thread != null) append("Thread: ${thread.name}\n")
            append("\n")
            append(sw.toString())
        }.take(MAX_CHARS)
    }

    /** Application.getProcessName() needs API 28; on Android 8 read it from /proc instead. */
    fun processName(context: Context): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) android.app.Application.getProcessName()
        else try { File("/proc/self/cmdline").readText().trim('\u0000', ' ') } catch (_: Throwable) { context.packageName }

    /** Writes via temp-file + rename so a half-written report can never be read back. */
    fun save(context: Context, report: String) {
        try {
            val target = file(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(report)
            if (!tmp.renameTo(target)) { target.writeText(report); tmp.delete() }
        } catch (_: Throwable) { /* we are already crashing — never throw from here */ }
    }

    fun hasPending(context: Context): Boolean = file(context).isFile

    fun readPending(context: Context): String? =
        try { file(context).takeIf { it.isFile }?.readText() } catch (_: Throwable) { null }

    fun clearPending(context: Context) {
        try { file(context).delete() } catch (_: Throwable) { }
    }

    /** For errors we caught and survived — saved the same way, shown next launch as "non-fatal". */
    fun logNonFatal(context: Context, where: String, throwable: Throwable) {
        android.util.Log.e("YoukiEngine", "[NON-FATAL] $where", throwable)
        if (hasPending(context)) return   // never overwrite a real crash with a survived one
        save(context, "[NON-FATAL — the app did not crash]\nWhere: $where\n\n" +
            buildReport(context, Thread.currentThread(), throwable, processName(context)))
    }
}
