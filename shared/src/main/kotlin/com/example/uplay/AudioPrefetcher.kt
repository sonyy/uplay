package com.example.uplay

import com.example.uplay.env.Env
import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.isTransientStreamFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

object AudioPrefetcher {
    @Volatile var enabled: Boolean = !isRobolectricPresent()

    private const val PARALLEL_BACKGROUND = 4

    fun shouldCopyPrefetchToDownloads(
        autoSavePrefetch: Boolean,
        destination: AudioDownloadDestination
    ): Boolean = autoSavePrefetch && destination == AudioDownloadDestination.SETTINGS_LOCATION

    /** Platform hook installed by AndroidEnv so scope-level crashes reach the app CrashLogger. */
    @Volatile var crashLog: ((Throwable, String) -> Unit)? = null

    private val crashHandler = CoroutineExceptionHandler { _, t ->
        crashLog?.invoke(t, "audio prefetch")
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + crashHandler)
    private val backgroundGate = Semaphore(PARALLEL_BACKGROUND)
    private val lock = Any()

    private val jobs = ConcurrentHashMap<String, Deferred<File?>>()
    private val running: MutableSet<String> = Collections.synchronizedSet(HashSet<String>())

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
        return !p.isNullOrBlank() && AudioCache.isCompleteAudioFile(java.io.File(p))
    }

    fun prefetch(env: Env, entry: PlaylistEntry) {
        if (entry.videoUrl.isBlank()) return
        if (isLocalEntry(entry)) return
        // Folder-linked playlists download into their own folder via the add flow;
        // prefetching here would land a duplicate in the Settings folder.
        if (folderLinkedDestinationForEntry(env, entry) == AudioDownloadDestination.PLAYLIST_FOLDER) return
        if (!NetworkPolicy.shouldAutoDownload(enabled, env.network.isUnmetered)) return
        if (AudioCache.isCached(env, entry)) return
        scope.launch { runCatching { ensureCached(env, entry, foreground = false) } }
    }

    fun prefetchAll(env: Env) {
        if (!enabled) return
        PlaylistStore.entries(env)
            .filter { it.videoUrl.isNotBlank() }
            .filter { folderLinkedDestinationForEntry(env, it) != AudioDownloadDestination.PLAYLIST_FOLDER }
            .forEach { prefetch(env, it) }
    }

    fun cancel(videoUrl: String) {
        if (videoUrl.isBlank()) return
        synchronized(lock) {
            jobs[videoUrl]?.let { job ->
                if (!job.isCompleted) job.cancel()
                jobs.remove(videoUrl, job)
            }
            running.remove(videoUrl)
        }
        AudioCache.cancel(videoUrl)
        setProgress(videoUrl, null)
    }

    suspend fun ensureCached(env: Env, entry: PlaylistEntry, foreground: Boolean = false): File? {
        if (entry.videoUrl.isBlank()) return null
        if (isLocalEntry(entry)) return AudioCache.existing(env, entry)
        AudioCache.existing(env, entry)?.let { return it }
        if (!enabled) return null

        val url = entry.videoUrl
        val job = synchronized(lock) {
            jobs[url] ?: startJob(env, entry, foreground)
        }

        return try {
            job.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun startJob(env: Env, entry: PlaylistEntry, foreground: Boolean): Deferred<File?> {
        val url = entry.videoUrl
        running.add(url)
        val deferred = scope.async {
            if (foreground) {
                downloadToCache(env, entry)
            } else {
                backgroundGate.withPermit {
                    downloadToCache(env, entry)
                }
            }
        }
        jobs[url] = deferred
        deferred.invokeOnCompletion {
            synchronized(lock) {
                running.remove(url)
                jobs.remove(url, deferred)
            }
            setProgress(url, null)
        }
        return deferred
    }

    private fun resolvePreferred(videoUrl: String, excludeUrls: Set<String> = emptySet()): AudioOption? {
        val nowSec = System.currentTimeMillis() / 1000L
        repeat(2) {
            val result = runCatching { Extractor.getAudioStream(videoUrl).audios }
            val audios = result.getOrNull()
            if (audios != null) {
                val chosen = pickAudioOptionExcluding(audios, excludeUrls, nowSec)
                if (chosen != null) return chosen
                if (audios.isNotEmpty()) return null
            } else {
                val error = result.exceptionOrNull() ?: IllegalStateException("resolve: no audios")
                if (!isTransientStreamFailure(error.message ?: error.toString())) return null
            }
        }
        return null
    }

    private fun latestEntry(env: Env, videoUrl: String): PlaylistEntry? =
        PlaylistStore.entries(env).firstOrNull { it.videoUrl == videoUrl }
            ?: PlaylistStore.playlists(env).asSequence()
                .flatMap { it.entries.asSequence() }
                .firstOrNull { it.videoUrl == videoUrl }

    // Resolve a playable stream URL for ExoPlayer progressive streaming.
    // Returns existing cached streamUrl if present and trusted, otherwise resolves fresh.
    suspend fun resolveUrlForStreaming(
        env: Env,
        entry: PlaylistEntry,
        forceRefresh: Boolean = false,
        excludeUrls: Set<String> = emptySet()
    ): String? = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val e = latestEntry(env, entry.videoUrl) ?: entry
        if (!e.videoUrl.startsWith("http")) return@withContext null
        val cachedUrl = e.streamUrl
        if (!forceRefresh && !cachedUrl.isNullOrBlank() && cachedUrl !in excludeUrls) {
            val needsRefresh = e.trackType != null && e.trackType != "ORIGINAL"
            if (!needsRefresh && com.example.uplay.extractor.isCachedStreamPlayable(cachedUrl, System.currentTimeMillis() / 1000L)) {
                PlaylistStore.updateStreamUrl(env, e.videoUrl, cachedUrl, e.locale, e.trackType, e.formatSuffix)
                return@withContext cachedUrl
            }
        }
        val chosen = resolvePreferred(e.videoUrl, excludeUrls) ?: return@withContext null
        coroutineContext.ensureActive()
        val url = chosen.url
        if (!isValidHttpUrl(url) || !isFreshStreamUrlUsable(url, excludeUrls, System.currentTimeMillis() / 1000L)) {
            return@withContext null
        }
        PlaylistStore.updateStreamUrl(env, e.videoUrl, url!!, chosen.locale, chosen.trackType, chosen.formatSuffix)
        url
    }

    // A resolved stream URL that is blank or unparseable must never reach ExoPlayer/OkHttp
    // (that surfaced as "Malformed URL" source errors). Only http/https URLs are playable.
    private fun isValidHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val parsed = runCatching { java.net.URL(url) }.getOrNull() ?: return false
        return parsed.protocol == "http" || parsed.protocol == "https"
    }

    private suspend fun downloadToCache(env: Env, original: PlaylistEntry): File? {
        val scopeJob = currentCoroutineContext()[Job]
        val isCancelledNow: () -> Boolean = { scopeJob?.isActive == false }
        var entry = latestEntry(env, original.videoUrl) ?: original

        // Re-resolve only if we don't have a streamUrl yet (first play) OR if we know the
        // cached track is explicitly NOT original (dub/descriptive/secondary).
        // If trackType is null (unknown), don't re-resolve - trust the existing streamUrl.
        val shouldReResolve = entry.streamUrl.isNullOrBlank() ||
            (entry.trackType != null && entry.trackType != "ORIGINAL") ||
            (entry.streamUrl != null && com.example.uplay.extractor.isSignedStreamExpired(entry.streamUrl!!, System.currentTimeMillis() / 1000L)) ||
            !isValidHttpUrl(entry.streamUrl)
        if (shouldReResolve) {
            val chosen = resolvePreferred(entry.videoUrl)
            coroutineContext.ensureActive()
            val chosenUrl = chosen?.url
            if (!chosenUrl.isNullOrBlank() && isValidHttpUrl(chosenUrl) &&
                (entry.streamUrl.isNullOrBlank() || chosen?.trackType == "ORIGINAL" ||
                    com.example.uplay.extractor.isSignedStreamExpired(entry.streamUrl ?: "", System.currentTimeMillis() / 1000L) ||
                    !isValidHttpUrl(entry.streamUrl))
            ) {
                PlaylistStore.updateStreamUrl(env, entry.videoUrl, chosenUrl, chosen?.locale, chosen?.trackType, chosen?.formatSuffix)
                entry = latestEntry(env, entry.videoUrl) ?: entry
            }
        }
        val url = entry.streamUrl
        if (url.isNullOrBlank()) return null

        var file = AudioCache.download(env, entry.videoUrl, url, entry.formatSuffix, isCancelled = isCancelledNow) { done, total ->
            setProgress(entry.videoUrl, PrefetchProgress(done, total))
        }
        coroutineContext.ensureActive()
        if (file == null && coroutineContext.isActive) {
            val failedUrl = url
            file = runCatching {
                val chosen = resolvePreferred(entry.videoUrl, excludeUrls = setOf(failedUrl)) ?: return@runCatching null
                coroutineContext.ensureActive()
                val fresh = chosen.url ?: return@runCatching null
                if (fresh == failedUrl) return@runCatching null
                PlaylistStore.updateStreamUrl(env, entry.videoUrl, fresh, chosen.locale, chosen.trackType, chosen.formatSuffix)
                val refreshed = latestEntry(env, entry.videoUrl) ?: entry
                AudioCache.download(env, refreshed.videoUrl, fresh, refreshed.formatSuffix, isCancelled = isCancelledNow) { done, total ->
                    setProgress(refreshed.videoUrl, PrefetchProgress(done, total))
                }
            }.getOrNull()
            coroutineContext.ensureActive()
        }
        val cached: File? = file?.takeIf { AudioCache.isCompleteAudioFile(it) }
        if (cached != null && coroutineContext.isActive) {
            val destination = folderLinkedDestinationForEntry(env, entry)
            val folderPl = if (destination == AudioDownloadDestination.PLAYLIST_FOLDER) {
                PlaylistStore.playlists(env).firstOrNull { p ->
                    audioDownloadDestination(p) == AudioDownloadDestination.PLAYLIST_FOLDER &&
                        p.entries.any { it.videoUrl == entry.videoUrl }
                }
            } else null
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
            val saved = when {
                folderPl != null -> runCatching {
                    val treePath = folderPl.sourceUri?.takeIf { it.isNotBlank() }?.let { src ->
                        runCatching {
                            env.saver.writeToTree(src, cached, "$base.$ext", mime, folderPl.sourceDocId)
                        }.getOrNull()
                    }
                    if (!treePath.isNullOrBlank()) File(treePath) else null
                }.getOrNull()
                shouldCopyPrefetchToDownloads(NetworkPolicy.autoSavePrefetch(env), destination) ->
                    runCatching { env.saver.write(cached, "$base.$ext", mime) }.getOrNull()
                else -> null
            }
            coroutineContext.ensureActive()
            val resolved = saved ?: cached
            PlaylistStore.updateLocalPath(env, entry.videoUrl, resolved.absolutePath)
        }
        setProgress(entry.videoUrl, null)
        return cached
    }
}