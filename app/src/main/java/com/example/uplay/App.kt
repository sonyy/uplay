package com.example.uplay

import android.app.Application
import android.content.Context
import com.example.uplay.download.HistoryStore
import com.example.uplay.extractor.Extractor

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.init(this)
        installCrashHandler()
        Extractor.init()
        clearInitialHistoryOnce()
        LocalFileSyncObserver.install(this)
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { CrashLogger.log(this, throwable, "uncaught on ${thread.name}", blocking = true) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun clearInitialHistoryOnce() {
        // Search history is user data, not a migration artifact: never wipe it here.
        // Downloads kept the legacy one-time clear; search history survives updates.
        val prefs = getSharedPreferences(MISC_PREF, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_INITIAL_HISTORY_CLEARED, false)) return
        HistoryStore.clearDownloads(this)
        prefs.edit().putBoolean(KEY_INITIAL_HISTORY_CLEARED, true).apply()
    }

    private companion object {
        const val MISC_PREF = "uplay_misc"
        const val KEY_INITIAL_HISTORY_CLEARED = "initial_history_cleared_v1"
    }
}
