package com.example.uplay

import android.content.Context
import android.content.SharedPreferences
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Crash reporting endpoint + token are NOT baked into the build. They live in the
 * user-editable Settings screen (uplay_settings prefs) and are read at runtime, so the
 * APK never contains infra secrets.
 */
object CrashReporter {

    private const val PREFS_NAME = "uplay_settings"
    private const val KEY_ENDPOINT = "crash_endpoint"
    private const val KEY_TOKEN = "crash_token"

    // Application context, set once from App.onCreate so send() can read user settings.
    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun endpoint(context: Context): String =
        prefs(context).getString(KEY_ENDPOINT, "").orEmpty().trim()

    fun token(context: Context): String =
        prefs(context).getString(KEY_TOKEN, "").orEmpty().trim()

    fun setConfig(context: Context, endpoint: String, token: String) {
        prefs(context).edit()
            .putString(KEY_ENDPOINT, endpoint.trim())
            .putString(KEY_TOKEN, token.trim())
            .apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun configuredEndpoint(): String = appContext?.let { endpoint(it) }.orEmpty()
    private fun configuredToken(): String = appContext?.let { token(it) }.orEmpty()

    fun send(report: String) {
        if (endpoints().isEmpty()) return
        Thread {
            postAny(report, 5000, 8000)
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

    private fun endpoints(): List<String> = buildEndpoints(configuredEndpoint())

    /** Pure helper: primary endpoint plus a default-port fallback. Unit-tested. */
    fun buildEndpoints(primary: String): List<String> {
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
        val token = configuredToken()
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
