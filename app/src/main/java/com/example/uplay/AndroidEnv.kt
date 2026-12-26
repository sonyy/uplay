package com.example.uplay

import android.content.Context
import android.net.Uri
import com.example.uplay.download.DownloadTask
import com.example.uplay.download.HistoryStore
import com.example.uplay.download.SaveFolder
import com.example.uplay.env.AppPaths
import com.example.uplay.env.ContentOpener
import com.example.uplay.env.Env
import com.example.uplay.env.FileSaver
import com.example.uplay.env.KeyValueStore
import com.example.uplay.env.NetworkMonitor
import java.io.File
import java.io.InputStream

// Top-level extension — single seam entry point for the :shared Env.
// This lets every adapter function resolve context.env unambiguously.
val Context.env: Env
    get() = AndroidEnv.forContext(this)

// ---------------------------------------------------------------------
// PlaylistStore overloads (parameter → delegated to shared .env param)
// ---------------------------------------------------------------------

fun PlaylistStore.load(context: Context) = load(context.env)
fun PlaylistStore.prime(context: Context) = prime(context.env)
fun PlaylistStore.entries(context: Context): List<PlaylistEntry> = entries(context.env)
fun PlaylistStore.currentIndex(context: Context): Int = currentIndex(context.env)
fun PlaylistStore.activePlaylistId(context: Context): String = activePlaylistId(context.env)
fun PlaylistStore.setActivePlaylistId(context: Context, playlistId: String) = setActivePlaylistId(context.env, playlistId)
fun PlaylistStore.findPlaylist(context: Context, playlistId: String): NamedPlaylist? = findPlaylist(context.env, playlistId)
fun PlaylistStore.startPlayAll(context: Context): Int = startPlayAll(context.env)
fun PlaylistStore.setShuffle(context: Context, enabled: Boolean) = setShuffle(context.env, enabled)
fun PlaylistStore.queueNextShuffled(context: Context): Int = queueNextShuffled(context.env)
fun PlaylistStore.queuePrevShuffled(context: Context): Int = queuePrevShuffled(context.env)
fun PlaylistStore.queueNext(context: Context): Int = queueNext(context.env)
fun PlaylistStore.queuePrev(context: Context): Int = queuePrev(context.env)
fun PlaylistStore.queueSetCurrent(context: Context, index: Int) = queueSetCurrent(context.env, index)
fun PlaylistStore.queueEntries(context: Context): List<PlaylistEntry> = queueEntries(context.env)
fun PlaylistStore.queueIndex(context: Context): Int = queueIndex(context.env)
fun PlaylistStore.queueCurrent(context: Context): PlaylistEntry? = queueCurrent(context.env)
fun PlaylistStore.queueIndexOfUrl(context: Context, videoUrl: String): Int = queueIndexOfUrl(context.env, videoUrl)
fun PlaylistStore.playlists(context: Context): List<NamedPlaylist> = playlists(context.env)
fun PlaylistStore.mainPlaylist(context: Context): NamedPlaylist = mainPlaylist(context.env)
fun PlaylistStore.playFromPlaylist(context: Context, playlistId: String, index: Int): PlaylistEntry? = playFromPlaylist(context.env, playlistId, index)
fun PlaylistStore.playUrlFromPlaylist(context: Context, playlistId: String, videoUrl: String): PlaylistEntry? = playUrlFromPlaylist(context.env, playlistId, videoUrl)
fun PlaylistStore.add(context: Context, entry: PlaylistEntry): Int = add(context.env, entry)
fun PlaylistStore.addOrReplace(context: Context, entry: PlaylistEntry): Int = addOrReplace(context.env, entry)
fun PlaylistStore.removeAt(context: Context, index: Int): Boolean = removeAt(context.env, index)
fun PlaylistStore.clear(context: Context) = clear(context.env)
fun PlaylistStore.move(context: Context, from: Int, to: Int) = move(context.env, from, to)
fun PlaylistStore.setCurrent(context: Context, index: Int) = setCurrent(context.env, index)
fun PlaylistStore.updateStreamUrl(context: Context, videoUrl: String, streamUrl: String, locale: String?, trackType: String?, formatSuffix: String? = null) = updateStreamUrl(context.env, videoUrl, streamUrl, locale, trackType, formatSuffix)
fun PlaylistStore.updateLocalPath(context: Context, videoUrl: String, localPath: String) = updateLocalPath(context.env, videoUrl, localPath)
fun PlaylistStore.nextIndex(context: Context): Int = nextIndex(context.env)
fun PlaylistStore.prevIndex(context: Context): Int = prevIndex(context.env)
fun PlaylistStore.createPlaylist(context: Context, name: String): NamedPlaylist = createPlaylist(context.env, name)
fun PlaylistStore.createLinkedPlaylists(context: Context, name: String, sourceUri: String, sourceDocId: String? = null) = createLinkedPlaylist(context.env, name, sourceUri, sourceDocId)
fun PlaylistStore.deletePlaylist(context: Context, playlistId: String): Boolean = deletePlaylist(context.env, playlistId)
fun PlaylistStore.addToPlaylist(context: Context, playlistId: String, entry: PlaylistEntry): Int = addToPlaylist(context.env, playlistId, entry)
fun PlaylistStore.addManyToPlaylist(context: Context, playlistId: String, entries: List<PlaylistEntry>): Int = addManyToPlaylist(context.env, playlistId, entries)
fun PlaylistStore.upsertLocalDownload(context: Context, entry: PlaylistEntry) = upsertLocalDownload(context.env, entry)
fun PlaylistStore.removeFromPlaylist(context: Context, playlistId: String, index: Int): Pair<Boolean, PlaylistEntry?> = removeFromPlaylist(context.env, playlistId, index)
fun PlaylistStore.moveInPlaylist(context: Context, playlistId: String, from: Int, to: Int) = moveInPlaylist(context.env, playlistId, from, to)
fun PlaylistStore.snapshotPlaylist(context: Context, playlistId: String): NamedPlaylist? = snapshotPlaylist(context.env, playlistId)
fun PlaylistStore.containsUrl(context: Context, videoUrl: String): Boolean = containsUrl(context.env, videoUrl)
fun PlaylistStore.replaceEntries(context: Context, playlistId: String, entries: List<PlaylistEntry>): Boolean = replaceEntries(context.env, playlistId, entries)
fun PlaylistStore.replaceEntriesIncludingMain(context: Context, playlistId: String, entries: List<PlaylistEntry>): Boolean = replaceEntriesIncludingMain(context.env, playlistId, entries)
fun PlaylistStore.relinkSource(context: Context, playlistId: String, sourceUri: String, sourceDocId: String?): Boolean = relinkSource(context.env, playlistId, sourceUri, sourceDocId)
fun PlaylistStore.renamePlaylist(context: Context, playlistId: String, newName: String): Boolean = renamePlaylist(context.env, playlistId, newName)

// ---------------------------------------------------------------------
// AudioCache overloads
// ---------------------------------------------------------------------

fun AudioCache.dir(context: Context): File = dir(context.env)
fun AudioCache.fileFor(context: Context, videoUrl: String, formatSuffix: String?): File = fileFor(context.env, videoUrl, formatSuffix)
fun AudioCache.existing(context: Context, entry: PlaylistEntry): File? = existing(context.env, entry)
fun AudioCache.isCached(context: Context, entry: PlaylistEntry): Boolean = isCached(context.env, entry)
fun AudioCache.delete(context: Context, entry: PlaylistEntry) = delete(context.env, entry)
fun AudioCache.download(context: Context, videoUrl: String, streamUrl: String, formatSuffix: String?, onProgress: ((downloaded: Long, total: Long) -> Unit)? = null): File? = download(context.env, videoUrl, streamUrl, formatSuffix, onProgress)

fun AudioPrefetcher.prefetch(context: Context, entry: PlaylistEntry) = prefetch(context.env, entry)
fun AudioPrefetcher.prefetchAll(context: Context) = prefetchAll(context.env)
fun AudioPrefetcher.prioritize(context: Context, entry: PlaylistEntry) = prioritize(context.env, entry)
suspend fun AudioPrefetcher.ensureCached(context: Context, entry: PlaylistEntry, foreground: Boolean = false): File? = ensureCached(context.env, entry, foreground)
fun AudioPrefetcher.resolveUrlForStreaming(context: Context, entry: PlaylistEntry, forceRefresh: Boolean = false): String? =
    resolveUrlForStreaming(context.env, entry, forceRefresh)

// ---------------------------------------------------------------------
// NetworkPolicy overloads
// ---------------------------------------------------------------------

fun NetworkPolicy.allowMobileData(context: Context): Boolean = allowMobileData(context.env)
fun NetworkPolicy.autoSavePrefetch(context: Context): Boolean = autoSavePrefetch(context.env)
fun NetworkPolicy.isCellular(context: Context): Boolean = isCellular(context.env)
fun NetworkPolicy.isUnmetered(context: Context): Boolean = isUnmetered(context.env)
fun NetworkPolicy.canUseNetwork(context: Context): Boolean = canUseNetwork(context.env)

// ---------------------------------------------------------------------
// HistoryStore overloads
// ---------------------------------------------------------------------

fun HistoryStore.getSearchHistory(context: Context): List<String> = getSearchHistory(context.env)
fun HistoryStore.addSearch(context: Context, query: String) = addSearch(context.env, query)
fun HistoryStore.removeSearch(context: Context, query: String) = removeSearch(context.env, query)
fun HistoryStore.clearSearch(context: Context) = clearSearch(context.env)
fun HistoryStore.getDownloads(context: Context): List<DownloadTask> = getDownloads(context.env)
fun HistoryStore.primeDownloadsFlow(context: Context) = primeDownloadsFlow(context.env)
fun HistoryStore.emitDownloads(context: Context) = emitDownloads(context.env)
fun HistoryStore.upsertDownload(context: Context, task: DownloadTask) = upsertDownload(context.env, task)
fun HistoryStore.removeDownload(context: Context, id: String) = removeDownload(context.env, id)
fun HistoryStore.clearDownloads(context: Context) = clearDownloads(context.env)

// ---------------------------------------------------------------------
// Top‑level functions with Context overloads (kept for binary compatibility)
// ---------------------------------------------------------------------

// Delegates to the Env‑based shared implementation
suspend fun downloadAudioIntoPlaylistFolder(context: Context, playlistId: String, entry: PlaylistEntry): String? =
    downloadAudioIntoPlaylistFolder(context.env, playlistId, entry)

fun folderLinkedDestinationForEntry(context: Context, entry: PlaylistEntry): AudioDownloadDestination =
    folderLinkedDestinationForEntry(context.env, entry)

// createLinkedPlaylists extension on PlaylistStore (ImportPlaylistPlan lives in app pkg)
fun PlaylistStore.createLinkedPlaylists(context: Context, plans: List<ImportPlaylistPlan>, sourceUri: String): Int {
    if (plans.isEmpty()) return 0
    val env = context.env
    var count = 0
    for (plan in plans) {
        val created = PlaylistStore.createLinkedPlaylist(env, plan.name.ifBlank { "Playlist" }, sourceUri, plan.folderId?.takeIf { it.isNotBlank() })
        for (e in plan.entries) {
            PlaylistStore.addToPlaylist(env, created.id, e)
        }
        count += plan.entries.size
    }
    return count
}

// rowPlaybackFor uses PlaybackUiState / RowPlayback / RowTapAction which live in
// the app package (AudioStreamPlayer.kt / shared PlaylistStore.kt) – no import needed.
fun rowPlaybackFor(entryVideoUrl: String, st: PlaybackUiState): RowPlayback {
    if (st.videoUrl == null || entryVideoUrl != st.videoUrl) return RowPlayback.IDLE
    return when {
        st.isLoading -> RowPlayback.LOADING
        st.isPlaying -> RowPlayback.PLAYING
        st.isPaused || st.error != null -> RowPlayback.PAUSED
        else -> RowPlayback.IDLE
    }
}

// ---------------------------------------------------------------------
// AndroidEnv object – factory for Env, cached by applicationContext
// ---------------------------------------------------------------------

object AndroidEnv {
    // Cache one Env per Application instance; avoids leaks and guarantees
    // that SharedPreferences / file paths stay rooted in the right context.
    private val cache = java.util.IdentityHashMap<android.content.Context, Env>()

    fun forContext(context: Context): Env {
        val app = context.applicationContext ?: context
        synchronized(cache) {
            cache[app]?.let { return it }
            val impl = AndroidEnvImpl(app)
            cache[app] = impl
            return impl
        }
    }
}

// Private implementation of the Env interface, backed by Android APIs.
private class AndroidEnvImpl(val context: Context) : Env {
    // ── KeyValueStore ──────────────────────────────────────────────
    override fun prefs(name: String): KeyValueStore =
        AndroidKeyValueStore(context.getSharedPreferences(name, Context.MODE_PRIVATE))

    // ── AppPaths ───────────────────────────────────────────────────
    override val paths: AppPaths
        get() = object : AppPaths {
            override val filesDir: File = context.filesDir
            override val cacheDir: File = context.cacheDir
        }

    // ── NetworkMonitor ─────────────────────────────────────────────
    override val network: NetworkMonitor
        get() = object : NetworkMonitor {
            private fun isCellularImpl(): Boolean {
                return try {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                    val caps = cm?.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
                    caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
                } catch (_: Exception) {
                    false
                }
            }

            private fun isUnmeteredImpl(): Boolean {
                return try {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                    val caps = cm?.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
                    caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ||
                        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                } catch (_: Exception) {
                    false
                }
            }

            override val isCellular: Boolean
                get() = isCellularImpl()

            override val isUnmetered: Boolean
                get() = isUnmeteredImpl()
        }

    // ── FileSaver ──────────────────────────────────────────────────
    override val saver: FileSaver
        get() = object : FileSaver {
            override fun write(src: File, displayName: String, mimeType: String): File =
                SaveFolder.write(context, src, displayName, mimeType)

            override fun writeToTree(treeUri: String, src: File, displayName: String,
                                    mimeType: String, docId: String?): String? =
                SaveFolder.writeToTree(context, Uri.parse(treeUri), src, displayName, mimeType, docId)
        }

    // ── ContentOpener ──────────────────────────────────────────────
    override val opener: ContentOpener
        get() = object : ContentOpener {
            override fun open(uri: String): InputStream? {
                return try {
                    if (uri.startsWith("file://")) {
                        val f = java.io.File(uri.removePrefix("file://"))
                        // Down‑stream shared resolveLocalSourceFile already handles
                        // file:// paths; this fallback returns an input stream when
                        // the file exists and has content.
                        if (f.exists() && f.length() > 0L) f.inputStream() else null
                    } else {
                        context.contentResolver.openInputStream(Uri.parse(uri))
                    }
                } catch (_: Exception) { null }
            }
        }

    // ── crashLog ───────────────────────────────────────────────────
    override fun crashLog(t: Throwable, where: String) {
        CrashLogger.log(context, t, where)
    }
}

// ---------------------------------------------------------------------
// AndroidKeyValueStore – delegates to SharedPreferences
// ---------------------------------------------------------------------

private class AndroidKeyValueStore(private val prefs: android.content.SharedPreferences) : KeyValueStore {
    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)
    override fun putString(key: String, value: String?) = prefs.edit().putString(key, value).apply()
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()
}