package com.example.uplay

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
        }.apply { isDaemon = true }.start()
    }

    fun sendBlocking(report: String): Boolean {
        if (endpoints().isEmpty()) return false
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = Thread { ok.set(postAny(report, 2500, 3000)) }
        worker.isDaemon = true
        worker.start()
        worker.join(6000)
        return ok.get()
    }

    fun flushPending(context: Context) {
        if (endpoints().isEmpty()) return
        val dir = File(context.applicationContext.filesDir, PENDING_DIR)
        if (!dir.isDirectory) return
        Thread {
            val files = dir.listFiles()?.sortedBy { it.name } ?: return@Thread
            for (f in files.take(10)) {
                if (!f.isFile) continue
                val body = runCatching { f.readText() }.getOrNull() ?: continue
                if (postAny(body, 5000, 8000)) f.delete()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun endpoints(): List<String> {
        val primary = BuildConfig.CRASH_ENDPOINT
        if (primary.isBlank()) return emptyList()
        val list = mutableListOf(primary)
        runCatching {
            val u = URI(primary)
            val isHttps = "https".equals(u.scheme, ignoreCase = true)
            val fallbackPort = if (isHttps) 443 else 80
            val explicit = u.port
            val effective = if (explicit == -1) fallbackPort else explicit
            if (effective != fallbackPort && !u.host.isNullOrBlank()) {
                val fallback = URI(u.scheme, u.userInfo, u.host, fallbackPort, u.path, u.query, u.fragment).toString()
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
            conn.setRequestProperty("x-uplay-token", token)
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
