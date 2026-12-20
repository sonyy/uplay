package com.example.uplay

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
    // Shared with ExoPlaybackService so streaming and download requests present the same
    // browser-style User-Agent (googlevideo 403s the default OkHttp UA).
    internal const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun httpClient(): OkHttpClient = client

    private val calls = ConcurrentHashMap<String, Call>()
    private val downloadLocks = ConcurrentHashMap<String, Any>()

    private fun lockFor(videoUrl: String): Any = downloadLocks.getOrPut(videoUrl) { Any() }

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

    private fun isUsable(f: File): Boolean =
        f.exists() && f.length() > 0 && f.canRead()

    internal fun findCachedInDir(dir: File, videoUrl: String, formatSuffix: String?): File? {
        val exact = File(dir, fileName(videoUrl, formatSuffix))
        if (isUsable(exact)) return exact
        val prefix = sha1(videoUrl) + "."
        return dir.listFiles()
            ?.filter { it.name.startsWith(prefix) && !it.name.contains(".part.") && isUsable(it) }
            ?.maxByOrNull { it.lastModified() }
    }

    fun existing(context: Context, entry: PlaylistEntry): File? {
        entry.localPath?.takeIf { it.isNotBlank() }?.let { p ->
            val f = File(p)
            if (isUsable(f)) return f
        }
        return findCachedInDir(dir(context), entry.videoUrl, entry.formatSuffix)
    }

    fun isCached(context: Context, entry: PlaylistEntry): Boolean = existing(context, entry) != null

    // Delete this entry's cached audio file (and any in-flight partial writes) so removing it
    // from the playlist actually frees phone storage.
    fun delete(context: Context, entry: PlaylistEntry) {
        val targets = LinkedHashSet<File>()
        entry.localPath?.takeIf { it.isNotBlank() }?.let { targets.add(File(it)) }
        val prefix = sha1(entry.videoUrl) + "."
        dir(context).listFiles()?.forEach { f ->
            if (f.name.startsWith(prefix)) targets.add(f)
        }
        for (f in targets) {
            runCatching { if (f.exists()) f.delete() }
            runCatching {
                f.parentFile?.listFiles()?.forEach { sibling ->
                    if (sibling.name.startsWith(f.name + ".part")) sibling.delete()
                }
            }
        }
    }

    fun cancel(videoUrl: String) {
        calls.remove(videoUrl)?.cancel()
    }

    fun isDownloading(videoUrl: String): Boolean = calls.containsKey(videoUrl)

    fun download(
        context: Context,
        videoUrl: String,
        streamUrl: String,
        formatSuffix: String?,
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null
    ): File? {
        val dir = dir(context)
        val target = File(dir, fileName(videoUrl, formatSuffix))
        findCachedInDir(dir, videoUrl, formatSuffix)?.let { return it }
        synchronized(lockFor(videoUrl)) {
            findCachedInDir(dir, videoUrl, formatSuffix)?.let { return it }
            val tmp = File(target.parentFile, target.name + ".part." + System.nanoTime())
            val req = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://www.youtube.com/")
                .header("Origin", "https://www.youtube.com")
                .header("Accept", "*/*")
                .build()
            val call = client.newCall(req)
            calls[videoUrl] = call
            var total = -1L
            var written = 0L
            return try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        tmp.delete()
                        return null
                    }
                    val body = resp.body ?: run {
                        tmp.delete()
                        return null
                    }
                    total = body.contentLength()
                    body.byteStream().use { input ->
                        tmp.outputStream().use { out ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var done = 0L
                            var lastNotify = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                                done += read
                                written += read
                                val now = System.nanoTime()
                                if (onProgress != null && (now - lastNotify > PROGRESS_INTERVAL_NS || read < buffer.size)) {
                                    lastNotify = now
                                    onProgress(done, total)
                                }
                            }
                        }
                    }
                }
                if (tmp.length() <= 0 || (total > 0 && written != total)) {
                    tmp.delete()
                    return null
                }
                if (target.exists()) target.delete()
                if (tmp.renameTo(target)) target else { tmp.delete(); null }
            } catch (_: Exception) {
                tmp.delete()
                null
            } finally {
                calls.remove(videoUrl, call)
            }
        }
    }

    private const val PROGRESS_INTERVAL_NS = 200_000_000L

    private fun sha1(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString()
    }
}
