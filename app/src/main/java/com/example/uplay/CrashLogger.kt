package com.example.uplay

import android.os.Build
import java.util.Date

object CrashLogger {
    private const val TAG = "Uplay"

    @Volatile
    private var lastHash: Int = 0

    @Volatile
    private var lastAt: Long = 0L

    // Only the most recent report, kept in memory so the home dialog can show/share it
    // in this process lifetime. Nothing is written to phone storage anymore.
    @Volatile
    var lastReport: String? = null
        private set

    @Volatile
    private var lastShownHash: Int = 0

    fun consumeLastReport(): String? {
        val text = lastReport ?: return null
        if (text.hashCode() == lastShownHash) return null
        lastShownHash = text.hashCode()
        return text
    }

    fun log(context: android.content.Context?, throwable: Throwable, note: String = "", blocking: Boolean = false) {
        try {
            android.util.Log.e(TAG, "Crash${if (note.isNotBlank()) " ($note)" else ""}", throwable)

            val now = System.currentTimeMillis()
            val hash = throwable.stackTraceToString().hashCode()
            synchronized(this) {
                if (hash == lastHash && now - lastAt < 60_000L) return
                lastHash = hash
                lastAt = now
            }

            val text = buildString {
                appendLine("Uplay crash report")
                appendLine("time   : ${Date(now)}")
                if (note.isNotBlank()) appendLine("note   : $note")
                appendLine("device : ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine()
                appendLine(throwable.stackTraceToString())
            }
            lastReport = text

            // Send-only. Trade-off (accepted): if the VPS endpoint is unreachable the
            // report is lost — no retry queue files on the phone by design.
            if (blocking) CrashReporter.sendBlocking(text) else CrashReporter.send(text)
        } catch (ignored: Throwable) {
            android.util.Log.w(TAG, "crash logger failed", ignored)
        }
    }
}
