package com.example.ytdl

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

object CrashReporter {
    private const val PENDING_DIR = "pending-crashes"

    fun send(report: String, pendingFile: File? = null) {
        if (endpoints().isEmpty()) return
        Thread {
            if (postAny(report, 5000, 8000)) pendingFile?.delete()
        }.apply { isDaemon = false }.start()
    }

    fun sendBlocking(report: String): Boolean {
        if (endpoints().isEmpty()) return false
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = Thread { ok.set(postAny(report, 2500, 3000)) }
        worker.isDaemon = false
        worker.start()
        worker.join(9000)
        return ok.get()
    }

    fun flushPending(context: Context) {
        if (endpoints().isEmpty()) return
        val dir = File(context.applicationContext.filesDir, PENDING_DIR)
        if (!dir.isDirectory) return
        Thread {
            val files = dir.listFiles()?.sortedBy { it.name } ?: return@Thread
            for (f in files) {
                if (!f.isFile) continue
                val body = runCatching { f.readText() }.getOrNull() ?: continue
                if (postAny(body, 5000, 8000)) f.delete()
            }
        }.apply { isDaemon = false }.start()
    }

    private fun endpoints(): List<String> {
        val primary = BuildConfig.CRASH_ENDPOINT
        if (primary.isBlank()) return emptyList()
        val list = mutableListOf(primary)
        runCatching {
            val u = URI(primary)
            if (u.port != 80 && !u.host.isNullOrBlank()) {
                val fallback = URI(u.scheme, u.userInfo, u.host, 80, u.path, u.query, u.fragment).toString()
                if (fallback != primary && !list.contains(fallback)) list.add(fallback)
            }
        }
        return list
    }

    private fun postAny(report: String, connectMs: Int, readMs: Int): Boolean {
        val token = BuildConfig.CRASH_TOKEN
        for (endpoint in endpoints()) {
            if (post(endpoint, token, report, connectMs, readMs)) return true
        }
        return false
    }

    private fun post(
        endpoint: String,
        token: String,
        report: String,
        connectMs: Int,
        readMs: Int
    ): Boolean {
        return try {
            val conn = URL(endpoint).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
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
