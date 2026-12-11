package com.example.ytdl

import java.net.HttpURLConnection
import java.net.URL

object CrashReporter {
    fun send(report: String) {
        val endpoint = BuildConfig.CRASH_ENDPOINT
        if (endpoint.isBlank()) return
        val token = BuildConfig.CRASH_TOKEN
        Thread {
            runCatching {
                val conn = URL(endpoint).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 5000
                conn.readTimeout = 8000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                conn.setRequestProperty("x-ytdl-token", token)
                conn.outputStream.use { it.write(report.toByteArray(Charsets.UTF_8)) }
                conn.responseCode
                conn.inputStream?.use { it.readBytes() }
                conn.disconnect()
            }
        }.apply { isDaemon = true }.start()
    }
}
