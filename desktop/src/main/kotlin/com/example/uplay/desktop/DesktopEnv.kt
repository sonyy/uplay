package com.example.uplay.desktop

import com.example.uplay.env.AppPaths
import com.example.uplay.env.ContentOpener
import com.example.uplay.env.Env
import com.example.uplay.env.FileSaver
import com.example.uplay.env.KeyValueStore
import com.example.uplay.env.NetworkMonitor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.prefs.Preferences

object DesktopEnv {
    fun create(): Env = DesktopEnvImpl()

    private class DesktopEnvImpl : Env {

        private val userHome: File = File(System.getProperty("user.home"))

        override fun prefs(name: String): KeyValueStore {
            val p = Preferences.userRoot().node("com/example/uplay/$name")
            return object : KeyValueStore {
                override fun getString(key: String, default: String?): String? = p.get(key, default)
                override fun putString(key: String, value: String?) {
                    if (value == null) p.remove(key) else p.put(key, value)
                }
                override fun getBoolean(key: String, default: Boolean): Boolean = p.getBoolean(key, default)
                override fun putBoolean(key: String, value: Boolean) = p.putBoolean(key, value)
                override fun getInt(key: String, default: Int): Int = p.getInt(key, default)
                override fun putInt(key: String, value: Int) = p.putInt(key, value)
            }
        }

        override val paths: AppPaths = object : AppPaths {
            override val filesDir: File = File(userHome, ".uplay/files").apply { mkdirs() }
            override val cacheDir: File = File(userHome, ".uplay/cache").apply { mkdirs() }
        }

        // Desktop has no cellular radios; assume an unmetered connection.
        override val network: NetworkMonitor = object : NetworkMonitor {
            override val isCellular: Boolean = false
            override val isUnmetered: Boolean = true
        }

        override val saver: FileSaver = object : FileSaver {
            override fun write(src: File, displayName: String, mimeType: String): File {
                val dir = paths.filesDir
                val dest = uniqueFile(dir, displayName)
                src.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }
                return dest
            }

            override fun writeToTree(
                treeUri: String,
                src: File,
                displayName: String,
                mimeType: String,
                docId: String?
            ): String? {
                return try {
                    val dir = File(stripFilePrefix(treeUri))
                    dir.mkdirs()
                    val targetDir = if (docId.isNullOrBlank()) dir else File(dir, docId).apply { mkdirs() }
                    val dest = uniqueFile(targetDir, displayName)
                    src.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }
                    dest.absolutePath
                } catch (_: IOException) {
                    null
                }
            }
        }

        override val opener: ContentOpener = object : ContentOpener {
            override fun open(uri: String): InputStream? {
                return try {
                    val f = File(stripFilePrefix(uri))
                    if (f.exists() && f.length() > 0L) f.inputStream() else null
                } catch (_: Exception) {
                    null
                }
            }
        }

        override fun crashLog(t: Throwable, where: String) {
            System.err.println("[desktop-crash:$where] ${t.stackTraceToString()}")
        }
    }

    private fun stripFilePrefix(uri: String): String =
        if (uri.startsWith("file://")) uri.removePrefix("file://") else uri

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists() && i < 5000) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }
}
