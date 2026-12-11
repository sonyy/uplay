package com.example.uplay

import android.app.Application
import android.content.Context
import com.example.uplay.download.HistoryStore
import com.example.uplay.extractor.Extractor

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        CrashReporter.flushPending(this)
        Extractor.init(this)
        clearInitialHistoryOnce()
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { CrashLogger.log(this, throwable, "uncaught on ${thread.name}", blocking = true) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun clearInitialHistoryOnce() {
        val prefs = getSharedPreferences(MISC_PREF, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_INITIAL_HISTORY_CLEARED, false)) return
        HistoryStore.clearSearch(this)
        HistoryStore.clearDownloads(this)
        prefs.edit().putBoolean(KEY_INITIAL_HISTORY_CLEARED, true).apply()
    }

    private companion object {
        const val MISC_PREF = "uplay_misc"
        const val KEY_INITIAL_HISTORY_CLEARED = "initial_history_cleared_v1"
    }
}
