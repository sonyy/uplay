package com.example.ytdl

import android.content.Context
import com.example.ytdl.extractor.Extractor
import com.example.ytdl.extractor.preferOriginalLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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

    private const val PARALLEL_BACKGROUND = 1

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backgroundGate = Semaphore(PARALLEL_BACKGROUND)
    private val lock = Any()

    private val jobs = ConcurrentHashMap<String, Deferred<File?>>()
    private val running: MutableSet<String> = Collections.synchronizedSet(HashSet<String>())
    @Volatile private var foregroundUrl: String? = null

    private fun isRobolectricPresent(): Boolean =
        runCatching { Class.forName("org.robolectric.Robolectric") }.isSuccess

    fun prefetch(context: Context, entry: PlaylistEntry) {
        if (entry.videoUrl.isBlank()) return
        val app = context.applicationContext
        if (!NetworkPolicy.shouldAutoDownload(enabled, NetworkPolicy.isUnmetered(app))) return
        if (AudioCache.isCached(app, entry)) return
        scope.launch { runCatching { ensureCached(app, entry, foreground = false) } }
    }

    fun prefetchAll(context: Context) {
        if (!enabled) return
        PlaylistStore.entries(context.applicationContext)
            .filter { it.videoUrl.isNotBlank() }
            .forEach { prefetch(context, it) }
    }

    fun prioritize(context: Context, entry: PlaylistEntry) {
        if (entry.videoUrl.isBlank()) return
        val active = entry.videoUrl
        synchronized(lock) {
            val pending = jobs.entries
                .filter { (url, job) -> url != active && !running.contains(url) && !job.isCompleted }
            pending.forEach { (url, job) ->
                job.cancel()
                jobs.remove(url, job)
            }
        }
    }

    suspend fun ensureCached(context: Context, entry: PlaylistEntry, foreground: Boolean = false): File? {
        if (entry.videoUrl.isBlank()) return null
        val app = context.applicationContext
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
        deferred.invokeOnCompletion { jobs.remove(url, deferred) }
        return deferred
    }

    private suspend fun downloadToCache(app: Context, original: PlaylistEntry): File? {
        var entry = PlaylistStore.entries(app).firstOrNull { it.videoUrl == original.videoUrl } ?: original
        var url = entry.streamUrl
        if (url.isNullOrBlank()) {
            val chosen = preferOriginalLanguage(Extractor.getStream(entry.videoUrl).audios)
            if (chosen != null && !chosen.url.isNullOrBlank()) {
                val chosenUrl = chosen.url
                PlaylistStore.updateStreamUrl(app, entry.videoUrl, chosenUrl, chosen.locale, chosen.trackType, chosen.formatSuffix)
                entry = PlaylistStore.entries(app).firstOrNull { it.videoUrl == entry.videoUrl } ?: entry
                url = chosenUrl
            }
        }
        if (url.isNullOrBlank()) return null

        var file = AudioCache.download(app, entry.videoUrl, url, entry.formatSuffix)
        if (!coroutineContext.isActive) return null
        if (file == null) {
            file = runCatching {
                val chosen = preferOriginalLanguage(Extractor.getStream(entry.videoUrl).audios)
                if (chosen == null || chosen.url.isNullOrBlank()) return@runCatching null
                val fresh = chosen.url
                PlaylistStore.updateStreamUrl(app, entry.videoUrl, fresh, chosen.locale, chosen.trackType, chosen.formatSuffix)
                val refreshed = PlaylistStore.entries(app).firstOrNull { it.videoUrl == entry.videoUrl } ?: entry
                AudioCache.download(app, refreshed.videoUrl, fresh, refreshed.formatSuffix)
            }.getOrNull()
        }
        val cached: File? = file
        if (cached != null) PlaylistStore.updateLocalPath(app, entry.videoUrl, cached.absolutePath)
        return cached
    }
}
