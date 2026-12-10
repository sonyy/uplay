package com.example.ytdl

import android.content.Context
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object AudioCache {
    private const val DIR = "audio_cache"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val calls = ConcurrentHashMap<String, Call>()

    fun dir(context: Context): File {
        val d = File(context.filesDir, DIR)
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun fileName(videoUrl: String, formatSuffix: String?): String {
        val ext = formatSuffix?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "m4a"
        return "${sha1(videoUrl)}.$ext"
    }

    fun fileFor(context: Context, videoUrl: String, formatSuffix: String?): File =
        File(dir(context), fileName(videoUrl, formatSuffix))

    fun existing(context: Context, entry: PlaylistEntry): File? {
        entry.localPath?.takeIf { it.isNotBlank() }?.let { p ->
            val f = File(p)
            if (f.exists() && f.length() > 0) return f
        }
        val f = fileFor(context, entry.videoUrl, entry.formatSuffix)
        return if (f.exists() && f.length() > 0) f else null
    }

    fun isCached(context: Context, entry: PlaylistEntry): Boolean = existing(context, entry) != null

    fun cancel(videoUrl: String) {
        calls.remove(videoUrl)?.cancel()
    }

    fun download(context: Context, videoUrl: String, streamUrl: String, formatSuffix: String?): File? {
        val target = fileFor(context, videoUrl, formatSuffix)
        if (target.exists() && target.length() > 0) return target
        val tmp = File(target.parentFile, target.name + ".part")
        tmp.delete()
        val req = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .build()
        val call = client.newCall(req)
        calls[videoUrl] = call
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    tmp.delete()
                    return null
                }
                val body = resp.body
                if (body == null) {
                    tmp.delete()
                    return null
                }
                body.byteStream().use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out, DEFAULT_BUFFER_SIZE) }
                }
            }
            if (tmp.length() <= 0) {
                tmp.delete()
                return null
            }
            if (target.exists()) target.delete()
            if (tmp.renameTo(target)) target else { tmp.delete(); null }
        } catch (e: Exception) {
            tmp.delete()
            null
        } finally {
            calls.remove(videoUrl, call)
        }
    }

    private fun sha1(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString()
    }
}
