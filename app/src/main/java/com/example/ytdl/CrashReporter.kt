package com.example.ytdl

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object CrashReporter {
    private const val PENDING_DIR = "pending-crashes"

    fun send(report: String, pendingFile: File? = null) {
        val endpoint = BuildConfig.CRASH_ENDPOINT
        if (endpoint.isBlank()) return
        val token = BuildConfig.CRASH_TOKEN
        Thread {
            if (post(endpoint, token, report)) pendingFile?.delete()
        }.apply { isDaemon = false }.start()
    }

    fun flushPending(context: Context) {
        val endpoint = BuildConfig.CRASH_ENDPOINT
        if (endpoint.isBlank()) return
        val token = BuildConfig.CRASH_TOKEN
        val dir = File(context.applicationContext.filesDir, PENDING_DIR)
        if (!dir.isDirectory) return
        Thread {
            val files = dir.listFiles()?.sortedBy { it.name } ?: return@Thread
            for (f in files) {
                if (!f.isFile) continue
                val body = runCatching { f.readText() }.getOrNull() ?: continue
                if (post(endpoint, token, body)) f.delete()
            }
        }.apply { isDaemon = false }.start()
    }

    private fun post(endpoint: String, token: String, report: String): Boolean {
        return try {
            val conn = URL(endpoint).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 8000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            conn.setRequestProperty("x-ytdl-token", token)
            conn.outputStream.use { it.write(report.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            runCatching {
                conn.inputStream?.use { it.readBytes() } ?: conn.errorStream?.use { it.readBytes() }
            }
            conn.disconnect()
            code in 200..299
        } catch (_: Throwable) {
            false
        }
    }
}
