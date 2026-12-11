package com.example.uplay

import android.content.Context
import android.os.Build
import com.example.uplay.download.MediaStoreSaver
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLogger {
    private const val TAG = "Uplay"
    private const val PENDING_DIR = "pending-crashes"
    private const val MAX_PENDING = 20

    @Volatile
    private var lastHash: Int = 0

    @Volatile
    private var lastAt: Long = 0L

    fun log(context: Context?, throwable: Throwable, note: String = "", blocking: Boolean = false) {
        try {
            android.util.Log.e(TAG, "Crash${if (note.isNotBlank()) " ($note)" else ""}", throwable)

            val now = System.currentTimeMillis()
            val hash = throwable.stackTraceToString().hashCode()
            synchronized(this) {
                if (hash == lastHash && now - lastAt < 5000L) return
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

            val app = context?.applicationContext
            var pending: File? = null
            if (app != null) {
                runCatching {
                    synchronized(this) {
                        val dir = File(app.filesDir, PENDING_DIR).apply { mkdirs() }
                        val existing = dir.listFiles()
                        if (existing != null && existing.size >= MAX_PENDING) {
                            existing.sortedBy { it.name }
                                .take(existing.size - MAX_PENDING + 1)
                                .forEach { it.delete() }
                        }
                        pending = File(dir, "crash-$now-$hash.txt").apply { writeText(text) }
                    }
                }
            }

            if (blocking) {
                if (CrashReporter.sendBlocking(text)) pending?.delete()
            } else {
                CrashReporter.send(text, pending)
            }

            if (app == null) return
            runCatching { File(app.filesDir, "crash.txt").writeText(text) }
            runCatching {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
                val tmp = File(app.cacheDir, "uplay-crash-$stamp.txt")
                tmp.writeText(text)
                MediaStoreSaver.writeDefault(app, tmp, "uplay-crash-$stamp.txt", "text/plain")
            }
        } catch (ignored: Throwable) {
            android.util.Log.w(TAG, "crash logger failed", ignored)
        }
    }
}
