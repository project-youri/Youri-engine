package com.youki.engine

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import com.youki.engine.crash.CrashActivity
import com.youki.engine.crash.CrashReporter
import kotlin.system.exitProcess

/**
 * Application class — installs the crash system in EVERY process (UI + ":wallpaper").
 *
 * On an uncaught exception:
 *  1. The full report is saved to disk first (so it survives even if the next steps fail).
 *  2. UI process only: schedule [CrashActivity] to open ~1 s after the process dies.
 *     (An alarm-launched PendingIntent is allowed to start an activity from the background;
 *      a plain startActivity() from a dying process is not.)
 *  3. ":wallpaper" process: no dialog over the home screen — the report waits on disk and
 *     the UI shows it the next time the app is opened. The system restarts the service itself.
 *  4. Circuit breaker: if the UI process dies within 10 s of starting we do NOT auto-open the
 *     crash screen again (that is how boot loops happen) — the report is still saved.
 */
class YoukiApp : Application() {

    private val startedAt = SystemClock.elapsedRealtime()

    override fun onCreate() {
        super.onCreate()
        com.youki.engine.livewallpaper.gl.WidgetStage.init(this)
        com.youki.engine.livewallpaper.we.WeAssets.init(this)

        // Colors: each Activity applies them itself in BaseActivity (see WallpaperTheme) — it needs the
        // wallpaper's CURRENT color, which an Application-level callback can't re-read on every launch.

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val processName = CrashReporter.processName(this)
        val isMainProcess = processName == packageName

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val report = CrashReporter.buildReport(this, thread, throwable, processName)
                CrashReporter.save(this, report)

                val uptime = SystemClock.elapsedRealtime() - startedAt
                if (isMainProcess && uptime >= CRASH_LOOP_THRESHOLD_MS) {
                    val intent = Intent(applicationContext, CrashActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        putExtra(CrashActivity.EXTRA_REPORT, report)
                    }
                    val pending = PendingIntent.getActivity(
                        applicationContext, REQUEST_CODE, intent,
                        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                    )
                    (getSystemService(ALARM_SERVICE) as AlarmManager)
                        .set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1000, pending)
                }
            } catch (_: Throwable) {
                // Last resort: hand it to the system's default handler (normal crash dialog / logcat).
                previous?.uncaughtException(thread, throwable)
            } finally {
                Process.killProcess(Process.myPid())
                exitProcess(2)
            }
        }
    }

    private companion object {
        const val CRASH_LOOP_THRESHOLD_MS = 10_000L
        const val REQUEST_CODE = 11111
    }
}
