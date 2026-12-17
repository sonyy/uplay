package com.example.uplay

import android.content.Context
import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.isTransientStreamFailure
import com.example.uplay.extractor.preferOriginalLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

object AudioPrefetcher {
    @Volatile var enabled: Boolean = !isRobolectricPresent()

    private const val PARALLEL_BACKGROUND = 4

    private val crashHandler = CoroutineExceptionHandler { _, t ->
        CrashLogger.log(null, t, "audio prefetch")
    }
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + crashHandler)
    private val backgroundGate = Semaphore(PARALLEL_BACKGROUND)
    private val lock = Any()

    private val jobs = ConcurrentHashMap<String, Deferred<File?>>()
    private val running: MutableSet<String> = Collections.synchronizedSet(HashSet<String>())
    @Volatile private var foregroundUrl: String? = null

    data class PrefetchProgress(val downloaded: Long, val total: Long)

    private val _progress = MutableStateFlow<Map<String, PrefetchProgress>>(emptyMap())
    val progress: StateFlow<Map<String, PrefetchProgress>> = _progress

    private fun setProgress(videoUrl: String, value: PrefetchProgress?) {
        synchronized(lock) {
            val current = _progress.value
            _progress.value = if (value == null) current - videoUrl else current + (videoUrl to value)
        }
    }

    fun isRunning(videoUrl: String): Boolean =
        running.contains(videoUrl) || jobs[videoUrl]?.isActive == true

    private fun isRobolectricPresent(): Boolean =
        runCatching { Class.forName("org.robolectric.Robolectric") }.isSuccess

    // Local files (SAF imports, converted downloads) must never be sent to the YouTube
    // extractor — a content:// or file path is not a resolvable page URL.
    private fun isLocalEntry(entry: PlaylistEntry): Boolean {
        val v = entry.videoUrl
        if (v.startsWith("content://") || v.startsWith("file://")) return true
        if (!entry.localUri.isNullOrBlank()) return true
        val p = entry.localPath
        return !p.isNullOrBlank() && java.io.File(p).let { it.exists() && it.canRead() }
    }

    fun prefetch(context: Context, entry: PlaylistEntry) {
        if (entry.videoUrl.isBlank()) return
        if (isLocalEntry(entry)) return
        // Folder-linked playlists download into their own folder via the add flow;
        // prefetching here would land a duplicate in the Settings folder.
        if (folderLinkedDestinationForEntry(context, entry) == AudioDownloadDestination.PLAYLIST_FOLDER) return
        val app = context.applicationContext
        if (!NetworkPolicy.shouldAutoDownload(enabled, NetworkPolicy.isUnmetered(app))) return
        if (AudioCache.isCached(app, entry)) return
        scope.launch { runCatching { ensureCached(app, entry, foreground = false) } }
    }

    fun prefetchAll(context: Context) {
        if (!enabled) return
        PlaylistStore.entries(context.applicationContext)
            .filter { it.videoUrl.isNotBlank() }
            .filter { folderLinkedDestinationForEntry(context, it) != AudioDownloadDestination.PLAYLIST_FOLDER }
            .forEach { prefetch(context, it) }
    }

    fun prioritize(context: Context, entry: PlaylistEntry) {
        if (entry.videoUrl.isBlank()) return
        val active = entry.videoUrl
        val toCancel = LinkedHashSet<String>()
        synchronized(lock) {
            jobs.entries
                .filter { (url, _) -> url != active }
                .forEach { (url, job) ->
                    if (!job.isCompleted) job.cancel()
                    jobs.remove(url, job)
                    running.remove(url)
                    toCancel.add(url)
                }
            val prevForeground = foregroundUrl
            if (prevForeground != null && prevForeground != active) {
                toCancel.add(prevForeground)
                foregroundUrl = null
            }
        }
        toCancel.forEach {
            AudioCache.cancel(it)
            setProgress(it, null)
        }
    }

    fun cancel(videoUrl: String) {
        if (videoUrl.isBlank()) return
        synchronized(lock) {
            jobs[videoUrl]?.let { job ->
                if (!job.isCompleted) job.cancel()
                jobs.remove(videoUrl, job)
            }
            running.remove(videoUrl)
            if (foregroundUrl == videoUrl) foregroundUrl = null
        }
        AudioCache.cancel(videoUrl)
        setProgress(videoUrl, null)
    }

    suspend fun ensureCached(context: Context, entry: PlaylistEntry, foreground: Boolean = false): File? {
        if (entry.videoUrl.isBlank()) return null
        val app = context.applicationContext
        if (isLocalEntry(entry)) return AudioCache.existing(app, entry)
        AudioCache.existing(app, entry)?.let { return it }
        if (!enabled) return null

        val url = entry.videoUrl
        val job = synchronized(lock) {
            if (foreground) {
                val prev = foregroundUrl
                if (prev != null && prev != url) {
                    AudioCache.cancel(prev)
                    jobs[prev]?.let { prevJob ->
                        if (!prevJob.isCompleted) prevJob.cancel()
                        jobs.remove(prev, prevJob)
                    }
                    running.remove(prev)
                }
                foregroundUrl = url
            }
            val existing = jobs[url]
            if (existing != null) {
                if (foreground && !running.contains(url) && !existing.isCompleted) {
                    existing.cancel()
                    jobs.remove(url, existing)
                    startJob(app, entry, foreground = true)
                } else {
                    existing
                }
            } else {
                startJob(app, entry, foreground)
            }
        }

        return try {
            job.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun startJob(app: Context, entry: PlaylistEntry, foreground: Boolean): Deferred<File?> {
        val url = entry.videoUrl
        val deferred = scope.async {
            if (foreground) {
                running.add(url)
                try {
                    downloadToCache(app, entry)
                } finally {
                    running.remove(url)
                }
            } else {
                backgroundGate.withPermit {
                    running.add(url)
                    try {
                        downloadToCache(app, entry)
                    } finally {
                        running.remove(url)
                    }
                }
            }
        }
        jobs[url] = deferred
        deferred.invokeOnCompletion {
            jobs.remove(url, deferred)
            setProgress(url, null)
        }
        return deferred
    }

    private fun resolvePreferred(videoUrl: String, app: Context? = null): AudioOption? {
        repeat(2) {
            val result = runCatching { Extractor.getStream(videoUrl).audios }
            val audios = result.getOrNull()
            if (audios != null) {
                val chosen = preferOriginalLanguage(audios)
                if (chosen != null) return chosen
            } else {
                val error = result.exceptionOrNull() ?: IllegalStateException("resolve: no audios")
                if (app != null) {
                    CrashLogger.log(app, error, "resolve audio")
                }
                if (!isTransientStreamFailure(error.message ?: error.toString())) return null
            }
        }
        return null
    }

    private fun latestEntry(app: Context, videoUrl: String): PlaylistEntry? =
        PlaylistStore.entries(app).firstOrNull { it.videoUrl == videoUrl }
            ?: PlaylistStore.playlists(app).asSequence()
                .flatMap { it.entries.asSequence() }
                .firstOrNull { it.videoUrl == videoUrl }

    // Resolve a playable stream URL for ExoPlayer progressive streaming.
    // Returns existing cached streamUrl if present and trusted, otherwise resolves fresh.
    fun resolveUrlForStreaming(app: Context, entry: PlaylistEntry, forceRefresh: Boolean = false): String? {
        var e = latestEntry(app, entry.videoUrl) ?: entry
        if (!e.videoUrl.startsWith("http")) return null
        val cachedUrl = e.streamUrl
        if (!forceRefresh && !cachedUrl.isNullOrBlank()) {
            val needsRefresh = e.trackType != null && e.trackType != "ORIGINAL"
            // Never reuse a signed googlevideo URL that is (nearly) expired: that is the
            // intermittent source of the HTTP 403 "Gagal memuat audio" errors.
            if (!needsRefresh && com.example.uplay.extractor.isCachedStreamPlayable(cachedUrl, System.currentTimeMillis() / 1000L)) {
                // Propagate first: the caller may be adding this video to a custom
                // playlist whose copy is still pointer-less (MAIN-only lookup above).
                PlaylistStore.updateStreamUrl(app, e.videoUrl, cachedUrl, e.locale, e.trackType, e.formatSuffix)
                return cachedUrl
            }
        }
        val chosen = resolvePreferred(e.videoUrl, app) ?: return null
        val url = chosen.url
        if (!isValidHttpUrl(url)) return null
        PlaylistStore.updateStreamUrl(app, e.videoUrl, url!!, chosen.locale, chosen.trackType, chosen.formatSuffix)
        return url
    }

    // A resolved stream URL that is blank or unparseable must never reach ExoPlayer/OkHttp
    // (that surfaced as "Malformed URL" source errors). Only http/https URLs are playable.
    private fun isValidHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val parsed = runCatching { java.net.URL(url) }.getOrNull() ?: return false
        return parsed.protocol == "http" || parsed.protocol == "https"
    }

    private suspend fun downloadToCache(app: Context, original: PlaylistEntry): File? {
        var entry = latestEntry(app, original.videoUrl) ?: original

        // Re-resolve only if we don't have a streamUrl yet (first play) OR if we know the
        // cached track is explicitly NOT original (dub/descriptive/secondary).
        // If trackType is null (unknown), don't re-resolve - trust the existing streamUrl.
        val shouldReResolve = entry.streamUrl.isNullOrBlank() ||
            (entry.trackType != null && entry.trackType != "ORIGINAL") ||
            (entry.streamUrl != null && com.example.uplay.extractor.isSignedStreamExpired(entry.streamUrl!!, System.currentTimeMillis() / 1000L)) ||
            !isValidHttpUrl(entry.streamUrl)
        if (shouldReResolve) {
            val chosen = resolvePreferred(entry.videoUrl, app)
            val chosenUrl = chosen?.url
            if (!chosenUrl.isNullOrBlank() && isValidHttpUrl(chosenUrl) &&
                (entry.streamUrl.isNullOrBlank() || chosen?.trackType == "ORIGINAL" ||
                    com.example.uplay.extractor.isSignedStreamExpired(entry.streamUrl ?: "", System.currentTimeMillis() / 1000L) ||
                    !isValidHttpUrl(entry.streamUrl))
            ) {
                PlaylistStore.updateStreamUrl(app, entry.videoUrl, chosenUrl, chosen?.locale, chosen?.trackType, chosen?.formatSuffix)
                entry = latestEntry(app, entry.videoUrl) ?: entry
            }
        }
        val url = entry.streamUrl
        if (url.isNullOrBlank()) return null

        var file = AudioCache.download(app, entry.videoUrl, url, entry.formatSuffix) { done, total ->
            setProgress(entry.videoUrl, PrefetchProgress(done, total))
        }
        if (!coroutineContext.isActive) return null
        if (file == null) {
            file = runCatching {
                val chosen = resolvePreferred(entry.videoUrl, app) ?: return@runCatching null
                val fresh = chosen.url ?: return@runCatching null
                PlaylistStore.updateStreamUrl(app, entry.videoUrl, fresh, chosen.locale, chosen.trackType, chosen.formatSuffix)
                val refreshed = latestEntry(app, entry.videoUrl) ?: entry
                AudioCache.download(app, refreshed.videoUrl, fresh, refreshed.formatSuffix) { done, total ->
                    setProgress(refreshed.videoUrl, PrefetchProgress(done, total))
                }
            }.getOrNull()
        }
        val cached: File? = file
        if (cached != null) {
            val folderPl = if (folderLinkedDestinationForEntry(app, entry) == AudioDownloadDestination.PLAYLIST_FOLDER) {
                PlaylistStore.playlists(app).firstOrNull { p ->
                    audioDownloadDestination(p) == AudioDownloadDestination.PLAYLIST_FOLDER &&
                        p.entries.any { it.videoUrl == entry.videoUrl }
                }
            } else null
            val saved = if (folderPl != null) {
                runCatching {
                    val ext = cached.extension.lowercase().ifBlank { "m4a" }
                    val mime = when (ext) {
                        "mp3" -> "audio/mpeg"
                        "webm" -> "audio/webm"
                        "ogg" -> "audio/ogg"
                        "opus" -> "audio/opus"
                        else -> "audio/mp4"
                    }
                    val base = entry.title.ifBlank { entry.videoUrl }
                        .replace(Regex("[\\/:*?\"<>|]"), "_").trim().take(80)
                    val treePath = folderPl.sourceUri?.takeIf { it.isNotBlank() }?.let { src ->
                        runCatching {
                            com.example.uplay.download.SaveFolder.writeToTree(
                                app, android.net.Uri.parse(src), cached, "$base.$ext", mime, folderPl.sourceDocId
                            )
                        }.getOrNull()
                    }
                    if (!treePath.isNullOrBlank()) File(treePath) else null
                }.getOrNull()
            } else {
                null
            }
            val resolved = saved ?: cached
            PlaylistStore.updateLocalPath(app, entry.videoUrl, resolved.absolutePath)
        }
        setProgress(entry.videoUrl, null)
        return cached
    }
}
