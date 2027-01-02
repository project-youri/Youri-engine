package com.youki.engine.engine

import android.app.Activity
import android.widget.Toast
import com.youki.engine.R
import kotlin.concurrent.thread

/** Download button, update check and their messages. */
object EngineUi {

    fun download(a: Activity, done: () -> Unit = {}) {
        val app = a.applicationContext
        Toast.makeText(app, R.string.ye_engine_checking, Toast.LENGTH_SHORT).show()
        thread {
            val message = try {
                val release = EngineManager.latest()
                if (release == null) app.getString(R.string.ye_engine_no_release)
                else { EngineManager.install(app, release); app.getString(R.string.ye_engine_done) }
            } catch (t: Throwable) { app.getString(R.string.ye_engine_failed, t.message ?: t.javaClass.simpleName) }
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                done()
            }
        }
    }

    /** Calls [newer] (with the tag) at most once a day when a newer engine than the installed one is out. */
    fun checkForUpdate(a: Activity, newer: (String) -> Unit) {
        val installed = EngineManager.installedTag(a) ?: return
        val prefs = a.getSharedPreferences("engine", 0)
        if (System.currentTimeMillis() - prefs.getLong("checked", 0) < 86_400_000L) return
        thread {
            val tag = runCatching { EngineManager.latest()?.tag }.getOrNull() ?: return@thread
            prefs.edit().putLong("checked", System.currentTimeMillis()).apply()
            if (tag != installed) a.runOnUiThread { if (!a.isDestroyed) newer(tag) }
        }
    }
}
