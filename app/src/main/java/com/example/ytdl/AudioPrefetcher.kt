package com.example.ytdl

import android.content.Context
import com.example.ytdl.extractor.Extractor
import com.example.ytdl.extractor.preferOriginalLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object AudioPrefetcher {
    @Volatile var enabled: Boolean = !isRobolectricPresent()

    private const val PARALLEL_DOWNLOADS = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(PARALLEL_DOWNLOADS)
    private val jobs = ConcurrentHashMap<String, Deferred<File?>>()

    private fun isRobolectricPresent(): Boolean =
        runCatching { Class.forName("org.robolectric.Robolectric") }.isSuccess

    fun prefetch(context: Context, entry: PlaylistEntry) {
        if (entry.videoUrl.isBlank()) return
        val app = context.applicationContext
        if (!NetworkPolicy.shouldAutoDownload(enabled, NetworkPolicy.isUnmetered(app))) return
        if (AudioCache.isCached(app, entry)) return
        scope.launch { runCatching { ensureCached(context, entry) } }
    }

    fun prefetchAll(context: Context) {
        if (!enabled) return
        PlaylistStore.entries(context.applicationContext)
            .filter { it.videoUrl.isNotBlank() }
            .forEach { prefetch(context, it) }
    }

    suspend fun ensureCached(context: Context, entry: PlaylistEntry): File? {
        if (entry.videoUrl.isBlank()) return null
        val app = context.applicationContext
        AudioCache.existing(app, entry)?.let { return it }
        if (!enabled) return null
        val deferred = jobs.computeIfAbsent(entry.videoUrl) {
            scope.async { gate.withPermit { downloadToCache(app, entry) } }
        }
        return try {
            deferred.await()
        } catch (e: Exception) {
            null
        } finally {
            jobs.remove(entry.videoUrl, deferred)
        }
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
