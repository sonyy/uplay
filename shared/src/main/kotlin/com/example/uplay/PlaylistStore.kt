package com.example.uplay

import com.example.uplay.env.Env
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class PlaylistEntry(
    val videoUrl: String,
    val title: String,
    val uploader: String,
    // Resolved audio stream URL cache (filled lazily on first play; may be null until resolved).
    val streamUrl: String? = null,
    val locale: String? = null,
    val trackType: String? = null,
    // Container/extension of the resolved audio (e.g. m4a, webm) — used for the local cache file name.
    val formatSuffix: String? = null,
    // Absolute path of the locally cached audio file, when available. Playback prefers this.
    val localPath: String? = null,
    // Content URI of an imported/downloaded local file (SAF pointer — no copy, no convert).
    // Playback prefers this over streamUrl/cache when the permission is still valid.
    val localUri: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("videoUrl", videoUrl)
        put("title", title)
        put("uploader", uploader)
        put("streamUrl", streamUrl)
        put("locale", locale)
        put("trackType", trackType)
        put("formatSuffix", formatSuffix)
        put("localPath", localPath)
        put("localUri", localUri)
    }

    companion object {
        fun fromJson(o: JSONObject): PlaylistEntry = PlaylistEntry(
            videoUrl = o.optString("videoUrl"),
            title = o.optString("title"),
            uploader = o.optString("uploader"),
            streamUrl = o.optString("streamUrl").takeIf { it.isNotBlank() && it != "null" },
            locale = o.optString("locale").takeIf { it.isNotBlank() && it != "null" },
            trackType = o.optString("trackType").takeIf { it.isNotBlank() && it != "null" },
            formatSuffix = o.optString("formatSuffix").takeIf { it.isNotBlank() && it != "null" },
            localPath = o.optString("localPath").takeIf { it.isNotBlank() && it != "null" },
            localUri = o.optString("localUri").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}

data class NamedPlaylist(
    val id: String,
    val name: String,
    val entries: List<PlaylistEntry>,
    val currentIndex: Int = -1,
    val sourceUri: String? = null,
    val sourceDocId: String? = null,
    val sortMode: String = "auto"
) {
    // Kept here so merge math is unit-testable without Android/SAF.
    fun syncedEntries(fresh: List<PlaylistEntry>): List<PlaylistEntry> {
        val byUrl = fresh.associateBy { it.videoUrl }
        val oldUrls = entries.map { it.videoUrl }.toSet()
        // Network entries (added manually from search) are not files in this folder,
        // so a folder rescan must never drop them. Only local file entries follow
        // the folder: kept in place while still present, dropped when deleted.
        val localKept = entries.mapNotNull { e ->
            if (e.videoUrl.startsWith("http://") || e.videoUrl.startsWith("https://")) null
            else byUrl[e.videoUrl]
        }
        val remoteKept = entries.filter {
            it.videoUrl.startsWith("http://") || it.videoUrl.startsWith("https://")
        }
        val added = fresh.filter { it.videoUrl !in oldUrls }
        return localKept + remoteKept + added.sortedBy { it.title.lowercase() }
    }
}

/**
 * Download this entry's audio. Folder-linked playlists write into the playlist's own folder
 * (sourceUri) so folder sync keeps it as a real file; plain playlists fall back to the
 * Settings save location. Runs on the caller's IO scope; returns the written path, or
 * null when there is nothing to download (already local or the network is gated off).
 */
suspend fun downloadAudioIntoPlaylistFolder(
    env: Env,
    playlistId: String,
    entry: PlaylistEntry
): String? {
    if (entry.videoUrl.isBlank()) return null
    val playlist = PlaylistStore.playlists(env).firstOrNull { it.id == playlistId } ?: return null
    val isLocal = !entry.localPath.isNullOrBlank() ||
        !entry.localUri.isNullOrBlank() ||
        entry.videoUrl.startsWith("content://") ||
        entry.videoUrl.startsWith("file://")
    if (!isLocal && !com.example.uplay.NetworkPolicy.canUseNetwork(env)) return null
    val srcFile: java.io.File? = if (isLocal) {
        resolveLocalSourceFile(env, entry)
    } else {
        val url = com.example.uplay.AudioPrefetcher.resolveUrlForStreaming(env, entry) ?: return null
        com.example.uplay.AudioPrefetcher.ensureCached(env, entry.copy(streamUrl = url))
    }
    if (srcFile == null || !srcFile.exists() || srcFile.length() <= 0L) return null
    val ext = (entry.formatSuffix?.takeIf { it.isNotBlank() }
        ?: srcFile.extension.ifBlank { "m4a" }).lowercase()
    val mime = when (ext) {
        "mp3" -> "audio/mpeg"
        "webm" -> "audio/webm"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        else -> "audio/mp4"
    }
    val base = entry.title.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").trim().take(80).ifBlank { "audio" }
    return when (audioDownloadDestination(playlist)) {
        AudioDownloadDestination.PLAYLIST_FOLDER -> {
            val treeUri = playlist.sourceUri?.takeIf { it.isNotBlank() } ?: return null
            env.saver.writeToTree(treeUri, srcFile, "$base.$ext", mime, playlist.sourceDocId) ?: return null
        }
        AudioDownloadDestination.SETTINGS_LOCATION ->
            env.saver.write(srcFile, "$base.$ext", mime).absolutePath
    }
}

private fun resolveLocalSourceFile(env: Env, entry: PlaylistEntry): java.io.File? {
    if (!entry.localPath.isNullOrBlank()) {
        val f = java.io.File(entry.localPath)
        if (f.exists() && f.length() > 0L) return f
    }
    val uriStr = entry.localUri?.takeIf { it.isNotBlank() }
        ?: entry.videoUrl.takeIf { it.startsWith("content://") || it.startsWith("file://") }
    if (uriStr.isNullOrBlank()) return null
    return try {
        if (uriStr.startsWith("file://")) {
            val f = java.io.File(uriStr.removePrefix("file://"))
            if (f.exists() && f.length() > 0L) f else null
        } else {
            val tmp = java.io.File(env.paths.cacheDir, "add_${kotlin.math.abs(entry.videoUrl.hashCode())}.tmp")
            env.opener.open(uriStr)?.use { inp ->
                tmp.outputStream().use { out -> inp.copyTo(out) }
            } ?: return null
            if (tmp.length() <= 0L) null else tmp
        }
    } catch (_: Exception) {
        null
    }
}

// Playback queue = one active playlist (main by default). Custom lists are playable
// in place: next/prev walk the active list, and playing a custom item never copies
// it into main.
fun queueNextIndex(current: Int, size: Int): Int {
    if (size <= 0) return -1
    return if (current < 0) 0 else (current + 1) % size
}

fun queuePrevIndex(current: Int, size: Int): Int {
    if (size <= 0) return -1
    return if (current <= 0) size - 1 else current - 1
}

fun shuffleOtherIndex(current: Int, size: Int, random: java.util.Random): Int {
    if (size <= 0) return -1
    if (size == 1) return 0
    var next = random.nextInt(size)
    if (next == current) next = (next + 1 + random.nextInt(size - 1)) % size
    return next
}

// Permutation of 0 until size; when avoidFirst/avoidLast is set and size > 1 that
// index is swapped off the matching end so a new cycle does not start/end by
// repeating the item being left/joined.
fun buildShuffleCycle(
    size: Int,
    avoidFirst: Int? = null,
    avoidLast: Int? = null,
    random: java.util.Random
): List<Int> {
    if (size <= 0) return emptyList()
    val indices = MutableList(size) { it }
    indices.shuffle(random)
    if (size > 1) {
        if (avoidFirst != null && indices.first() == avoidFirst) {
            val j = 1 + random.nextInt(size - 1)
            val tmp = indices[0]; indices[0] = indices[j]; indices[j] = tmp
        }
        if (avoidLast != null && indices.last() == avoidLast) {
            val j = random.nextInt(size - 1)
            val tmp = indices[size - 1]; indices[size - 1] = indices[j]; indices[j] = tmp
        }
    }
    return indices
}

data class ShuffleStep(val order: List<Int>, val pos: Int, val count: Int, val next: Int)

fun shuffleStep(
    order: List<Int>,
    pos: Int,
    current: Int,
    size: Int,
    count: Int,
    random: java.util.Random,
    forward: Boolean
): ShuffleStep {
    if (size <= 0) return ShuffleStep(emptyList(), -1, 0, -1)
    if (size == 1) return ShuffleStep(listOf(0), 0, 0, 0)
    val consistent = order.size == size && pos in order.indices && order[pos] == current
    val (cycle, basePos, baseCount) = if (!consistent || count >= size) {
        val cyc = buildShuffleCycle(
            size,
            avoidFirst = if (forward) current else null,
            avoidLast = if (forward) null else current,
            random = random
        )
        Triple(cyc, cyc.indexOf(current).coerceAtLeast(0), 0)
    } else {
        Triple(order, pos, count)
    }
    val nextPos = if (forward) (basePos + 1) % size else (basePos - 1 + size) % size
    return ShuffleStep(cycle, nextPos, baseCount + 1, cycle[nextPos])
}

enum class RowPlayback { PLAYING, PAUSED, LOADING, IDLE }

enum class RowTapAction { RESUME_CURRENT, PAUSE_CURRENT, RESTART_TRACK }

fun rowTapAction(play: RowPlayback): RowTapAction = when (play) {
    RowPlayback.PLAYING, RowPlayback.LOADING -> RowTapAction.PAUSE_CURRENT
    RowPlayback.PAUSED -> RowTapAction.RESUME_CURRENT
    RowPlayback.IDLE -> RowTapAction.RESTART_TRACK
}

enum class AudioDownloadDestination { PLAYLIST_FOLDER, SETTINGS_LOCATION }

fun audioDownloadDestination(playlist: NamedPlaylist): AudioDownloadDestination =
    if (playlist.sourceUri?.trim().isNullOrBlank()) AudioDownloadDestination.SETTINGS_LOCATION
    else AudioDownloadDestination.PLAYLIST_FOLDER

// Which destination an entry's cached file should land in: its first folder-linked
// playlist if it belongs to one, otherwise the Settings save location.
fun folderLinkedDestinationForEntry(env: Env, entry: PlaylistEntry): AudioDownloadDestination {
    val linked = PlaylistStore.playlists(env)
        .firstOrNull { pl -> audioDownloadDestination(pl) == AudioDownloadDestination.PLAYLIST_FOLDER && pl.entries.any { it.videoUrl == entry.videoUrl } }
    return if (linked != null) AudioDownloadDestination.PLAYLIST_FOLDER else AudioDownloadDestination.SETTINGS_LOCATION
}
// displayed order and playback order agree. Remaps currentIndex to the same entry.
fun sortedEntriesWithRemappedIndex(
    entries: List<PlaylistEntry>,
    currentIndex: Int
): Pair<List<PlaylistEntry>, Int> {
    if (entries.size <= 1) return entries to currentIndex
    val currentUrl = entries.getOrNull(currentIndex)?.videoUrl
    val sorted = entries.sortedWith(compareBy<PlaylistEntry> { it.title.lowercase() }.thenBy { it.videoUrl })
    val newIndex = if (currentUrl == null) -1 else sorted.indexOfFirst { it.videoUrl == currentUrl }
    return sorted to newIndex
}

// Persisted playlists. "main" always exists and is the playback queue.
// Every mutation is serialized under [lock].
object PlaylistStore {
    private const val PREF = "uplay_playlist"
    private const val KEY = "entries"
    private const val KEY_CURRENT = "current_index"
    private const val KEY_STATE = "state_v2"

    const val MAIN_ID = "main"
    const val ALL_ID = "__all__"
    const val MAIN_DEFAULT_NAME = "-main playlist-"

    private val lock = Any()

    private val _flow = MutableStateFlow<List<PlaylistEntry>>(emptyList())
    val flow: StateFlow<List<PlaylistEntry>> = _flow

    private val _currentFlow = MutableStateFlow(-1)
    val currentIndexFlow: StateFlow<Int> = _currentFlow

    private val _playlistsFlow = MutableStateFlow<List<NamedPlaylist>>(emptyList())
    val playlistsFlow: StateFlow<List<NamedPlaylist>> = _playlistsFlow

    private val _activeFlow = MutableStateFlow(MAIN_ID)
    val activePlaylistIdFlow: StateFlow<String> = _activeFlow

    private val _playAllItems = MutableStateFlow<List<PlaylistEntry>>(emptyList())
    val playAllItemsFlow: StateFlow<List<PlaylistEntry>> = _playAllItems
    private val _playAllIndex = MutableStateFlow(-1)
    val playAllIndexFlow: StateFlow<Int> = _playAllIndex
    private val _shuffleFlow = MutableStateFlow(false)
    val shuffleFlow: StateFlow<Boolean> = _shuffleFlow
    private var shuffleOrder: List<Int> = emptyList()
    private var shufflePos = -1
    private var shuffleCount = 0
    private var shuffleQueueKey: String = ""

    private var loaded = false

    private fun defaultMain(entries: List<PlaylistEntry> = emptyList(), current: Int = -1): JSONObject {
        return JSONObject().apply {
            put("id", MAIN_ID)
            put("name", MAIN_DEFAULT_NAME)
            put("entries", JSONArray().also { arr -> entries.forEach { arr.put(it.toJson()) } })
            put("currentIndex", current)
        }
    }

    private fun readState(env: Env): JSONObject {
        val prefs = env.prefs(PREF)
        val raw = prefs.getString(KEY_STATE, null)
        if (raw != null) {
            return runCatching { JSONObject(raw) }.getOrElse { migrateLegacy(prefs) }
        }
        return migrateLegacy(prefs)
    }

    private fun migrateLegacy(prefs: com.example.uplay.env.KeyValueStore): JSONObject {
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        val entries = ArrayList<PlaylistEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            entries.add(PlaylistEntry.fromJson(o))
        }
        val current = prefs.getInt(KEY_CURRENT, -1).coerceIn(-1, (entries.size - 1).coerceAtLeast(-1))
        return JSONObject().apply {
            put("main", defaultMain(entries, current))
            put("playlists", JSONArray())
        }
    }

    private fun parseEntries(arr: JSONArray?): List<PlaylistEntry> {
        if (arr == null) return emptyList()
        val out = ArrayList<PlaylistEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(PlaylistEntry.fromJson(o))
        }
        return out
    }

    private fun parseNamed(obj: JSONObject): NamedPlaylist {
        return NamedPlaylist(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            name = obj.optString("name").ifBlank { MAIN_DEFAULT_NAME },
            entries = parseEntries(obj.optJSONArray("entries")),
            currentIndex = obj.optInt("currentIndex", -1),
            sourceUri = obj.optString("sourceUri").takeIf { it.isNotBlank() && it != "null" },
            sourceDocId = obj.optString("sourceDocId").takeIf { it.isNotBlank() && it != "null" },
            sortMode = obj.optString("sortMode", "auto")
        )
    }

    private fun mainFromState(state: JSONObject): Pair<NamedPlaylist, Int> {
        val mainObj = state.optJSONObject("main") ?: defaultMain()
        val main = parseNamed(mainObj).copy(id = MAIN_ID)
        val current = mainObj.optInt("currentIndex", -1).coerceIn(-1, main.entries.lastIndex)
        return main.copy(name = mainObj.optString("name").ifBlank { MAIN_DEFAULT_NAME }) to current
    }

    private fun othersFromState(state: JSONObject): MutableList<NamedPlaylist> {
        val arr = state.optJSONArray("playlists") ?: JSONArray()
        val out = ArrayList<NamedPlaylist>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val p = parseNamed(o)
            if (p.id != MAIN_ID) out.add(p)
        }
        return out
    }

    private fun activeQueueId(state: JSONObject, main: NamedPlaylist, others: List<NamedPlaylist>): String {
        val id = state.optString("activePlaylistId", MAIN_ID)
        if (id == MAIN_ID) return MAIN_ID
        return if (others.any { it.id == id }) id else MAIN_ID
    }

    // ponytail: queue index lives on each playlist's currentIndex (main's synced to
    // _currentFlow for legacy display). One active id is enough — no playback session object.
    private fun persist(env: Env, main: NamedPlaylist, current: Int, others: List<NamedPlaylist>, activeId: String = _activeFlow.value) {
        // #152/#155: A-Z by title only when sortMode == "auto". Manual drag
        // sets sortMode = "manual" and preserves the user's order.
        val (sortedMainEntries, remappedMainIndex) = if (main.sortMode == "auto")
            sortedEntriesWithRemappedIndex(main.entries, current) else main.entries to current
        val sortedMain = main.copy(entries = sortedMainEntries)
        val sortedOthers = others.map { p ->
            if (p.sortMode == "auto") {
                val (se, si) = sortedEntriesWithRemappedIndex(p.entries, p.currentIndex)
                p.copy(entries = se, currentIndex = si)
            } else p
        }
        val safeMainIndex = remappedMainIndex.coerceIn(-1, sortedMain.entries.lastIndex)
        val mainObj = JSONObject().apply {
            put("id", MAIN_ID)
            put("name", sortedMain.name.ifBlank { MAIN_DEFAULT_NAME })
            put("entries", JSONArray().also { arr -> sortedMain.entries.forEach { arr.put(it.toJson()) } })
            put("currentIndex", safeMainIndex)
            put("sortMode", sortedMain.sortMode)
        }
        val othersArr = JSONArray()
        sortedOthers.filter { it.id != MAIN_ID }.forEach { p ->
            othersArr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("entries", JSONArray().also { arr -> p.entries.forEach { arr.put(it.toJson()) } })
                put("currentIndex", p.currentIndex.coerceIn(-1, p.entries.lastIndex))
                p.sourceUri?.let { put("sourceUri", it) }
                p.sourceDocId?.let { put("sourceDocId", it) }
                put("sortMode", p.sortMode)
            })
        }
        val safeActive = when {
            activeId == MAIN_ID -> MAIN_ID
            sortedOthers.any { it.id == activeId } -> activeId
            else -> MAIN_ID
        }
        val state = JSONObject().apply {
            put("main", mainObj)
            put("playlists", othersArr)
            put("activePlaylistId", safeActive)
        }
        env.prefs(PREF).putString(KEY_STATE, state.toString())
        _flow.value = sortedMain.entries
        _currentFlow.value = safeMainIndex
        _activeFlow.value = safeActive
        val all = ArrayList<NamedPlaylist>(others.size + 1)
        all.add(main.copy(currentIndex = safeMainIndex))
        sortedOthers.filter { it.id != MAIN_ID }.forEach { p ->
            all.add(p.copy(currentIndex = p.currentIndex.coerceIn(-1, p.entries.lastIndex)))
        }
        _playlistsFlow.value = all
        loaded = true
    }

    private fun loadLocked(env: Env): Triple<NamedPlaylist, Int, MutableList<NamedPlaylist>> {
        if (loaded && _playlistsFlow.value.isNotEmpty()) {
            val all = _playlistsFlow.value
            val main = all.firstOrNull { it.id == MAIN_ID } ?: NamedPlaylist(MAIN_ID, MAIN_DEFAULT_NAME, emptyList())
            val others = all.filter { it.id != MAIN_ID }.toMutableList()
            return Triple(main, main.currentIndex, others)
        }
        val state = readState(env)
        val (main, current) = mainFromState(state)
        val others = othersFromState(state)
        _activeFlow.value = activeQueueId(state, main, others)
        return Triple(main, current, others)
    }

    fun load(env: Env) {
        synchronized(lock) {
            val (main, current, others) = loadLocked(env)
            persist(env, main, current, others)
        }
    }

    fun prime(env: Env) {
        if (_playlistsFlow.value.isEmpty()) load(env)
    }

    fun entries(env: Env): List<PlaylistEntry> = synchronized(lock) {
        if (!loaded) load(env)
        _flow.value
    }

    fun currentIndex(env: Env): Int = synchronized(lock) {
        if (!loaded) load(env)
        _currentFlow.value
    }

    fun activePlaylistId(env: Env): String = synchronized(lock) {
        if (!loaded) load(env)
        _activeFlow.value
    }

    /** Remember which playlist the user is browsing so reopening the screen lands there. */
    fun setActivePlaylistId(env: Env, playlistId: String) = synchronized(lock) {
        if (!loaded) load(env)
        if (_activeFlow.value == playlistId) return@synchronized
        val (main, current, others) = loadLocked(env)
        if (playlistId != MAIN_ID && others.none { it.id == playlistId }) return@synchronized
        persist(env, main, current, others, playlistId)
        _activeFlow.value = playlistId
    }

    fun findPlaylist(env: Env, playlistId: String): NamedPlaylist? = synchronized(lock) {
        if (!loaded) load(env)
        _playlistsFlow.value.firstOrNull { it.id == playlistId }
    }

    fun isPlayAllActive(): Boolean = synchronized(lock) { _playAllItems.value.isNotEmpty() }

    fun shuffleEnabled(): Boolean = _shuffleFlow.value

    fun startPlayAll(env: Env): Int = synchronized(lock) {
        if (!loaded) load(env)
        val combined = LinkedHashMap<String, PlaylistEntry>()
        _playlistsFlow.value.sortedBy { it.id != MAIN_ID }.forEach { pl ->
            pl.entries.forEach { entry ->
                if (entry.videoUrl.isNotBlank() && !combined.containsKey(entry.videoUrl)) {
                    combined[entry.videoUrl] = entry
                }
            }
        }
        val items = combined.values.toList()
        _playAllItems.value = items
        clearShuffleCycleLocked()
        val start = if (items.isEmpty()) {
            -1
        } else if (_shuffleFlow.value) {
            ensurePlayAllShuffleCycleLocked(env, items.size, forceNew = true)
            shufflePos = 0
            shuffleOrder.firstOrNull() ?: 0
        } else {
            0
        }
        _playAllIndex.value = start
        start
    }

    fun exitPlayAll() = synchronized(lock) {
        _playAllItems.value = emptyList()
        _playAllIndex.value = -1
        clearShuffleCycleLocked()
    }

    fun setShuffle(env: Env, enabled: Boolean) = synchronized(lock) {
        if (!loaded) load(env)
        _shuffleFlow.value = enabled
        if (enabled) {
            val items = _playAllItems.value
            if (items.isNotEmpty()) {
                ensurePlayAllShuffleCycleLocked(env, items.size, forceNew = true)
            } else {
                ensureShuffleCycleLocked(env, forceNew = true)
            }
        } else {
            clearShuffleCycleLocked()
        }
    }

    fun queueNextShuffled(env: Env): Int = synchronized(lock) {
        if (!loaded) load(env)
        val playAll = _playAllItems.value
        if (playAll.isNotEmpty()) {
            val size = playAll.size
            ensurePlayAllShuffleCycleLocked(env, size, forceNew = false)
            if (shuffleOrder.isEmpty()) return@synchronized -1
            val current = _playAllIndex.value
            val step = shuffleStep(shuffleOrder, shufflePos, current, size, shuffleCount, java.util.Random(), forward = true)
            shuffleOrder = step.order; shufflePos = step.pos; shuffleCount = step.count
            if (step.next < 0) return@synchronized -1
            _playAllIndex.value = step.next
            return@synchronized step.next
        }
        val q = queueLocked(env)
        val size = q.entries.size
        if (size <= 0) return@synchronized -1
        ensureShuffleCycleLocked(env, forceNew = false)
        if (shuffleOrder.isEmpty()) return@synchronized -1
        val current = queueCurrentLocked(env)
        val step = shuffleStep(shuffleOrder, shufflePos, current, size, shuffleCount, java.util.Random(), forward = true)
        shuffleOrder = step.order; shufflePos = step.pos; shuffleCount = step.count
        if (step.next < 0) return@synchronized -1
        setCurrentActiveLocked(env, step.next)
        step.next
    }

    fun queuePrevShuffled(env: Env): Int = synchronized(lock) {
        if (!loaded) load(env)
        val playAll = _playAllItems.value
        if (playAll.isNotEmpty()) {
            val size = playAll.size
            ensurePlayAllShuffleCycleLocked(env, size, forceNew = false)
            if (shuffleOrder.isEmpty()) return@synchronized -1
            val current = _playAllIndex.value
            val step = shuffleStep(shuffleOrder, shufflePos, current, size, shuffleCount, java.util.Random(), forward = false)
            shuffleOrder = step.order; shufflePos = step.pos; shuffleCount = step.count
            if (step.next < 0) return@synchronized -1
            _playAllIndex.value = step.next
            return@synchronized step.next
        }
        val q = queueLocked(env)
        val size = q.entries.size
        if (size <= 0) return@synchronized -1
        ensureShuffleCycleLocked(env, forceNew = false)
        if (shuffleOrder.isEmpty()) return@synchronized -1
        val current = queueCurrentLocked(env)
        val step = shuffleStep(shuffleOrder, shufflePos, current, size, shuffleCount, java.util.Random(), forward = false)
        shuffleOrder = step.order; shufflePos = step.pos; shuffleCount = step.count
        if (step.next < 0) return@synchronized -1
        setCurrentActiveLocked(env, step.next)
        step.next
    }

    private fun ensureShuffleCycleLocked(env: Env, forceNew: Boolean) {
        val q = queueLocked(env)
        val size = q.entries.size
        val key = "${_activeFlow.value}|$size|${q.entries.joinToString("|") { it.videoUrl }}"
        if (size <= 0) {
            clearShuffleCycleLocked()
            return
        }
        val needsNew = forceNew || shuffleOrder.size != size || shuffleQueueKey != key
        if (!needsNew) return
        shuffleOrder = buildShuffleCycle(size, random = java.util.Random())
        shuffleQueueKey = key
        shuffleCount = 0
        val current = queueCurrentLocked(env)
        shufflePos = shuffleOrder.indexOf(current).takeIf { it >= 0 } ?: -1
    }

    private fun ensurePlayAllShuffleCycleLocked(env: Env, size: Int, forceNew: Boolean) {
        val items = _playAllItems.value
        val key = "PLAYALL|$size|${items.joinToString("|") { it.videoUrl }}"
        if (size <= 0) {
            clearShuffleCycleLocked()
            return
        }
        val needsNew = forceNew || shuffleOrder.size != size || shuffleQueueKey != key
        if (!needsNew) return
        shuffleOrder = buildShuffleCycle(size, random = java.util.Random())
        shuffleQueueKey = key
        shuffleCount = 0
        val current = _playAllIndex.value
        shufflePos = shuffleOrder.indexOf(current).takeIf { it >= 0 } ?: -1
    }

    private fun clearShuffleCycleLocked() {
        shuffleOrder = emptyList()
        shufflePos = -1
        shuffleCount = 0
        shuffleQueueKey = ""
    }

    private fun setCurrentActiveLocked(env: Env, index: Int) {
        val (main, current, others) = loadLocked(env)
        val activeId = _activeFlow.value
        if (activeId == MAIN_ID) {
            persist(env, main, index.coerceIn(-1, main.entries.lastIndex), others, activeId)
        } else {
            val pIdx = others.indexOfFirst { it.id == activeId }
            if (pIdx >= 0) {
                val p = others[pIdx]
                others[pIdx] = p.copy(currentIndex = index.coerceIn(-1, p.entries.lastIndex))
            }
            persist(env, main, current, others, activeId)
        }
    }

    fun queueEntries(env: Env): List<PlaylistEntry> = synchronized(lock) {
        if (!loaded) load(env)
        _playAllItems.value.ifEmpty { queueLocked(env).entries }
    }

    fun queueIndex(env: Env): Int = synchronized(lock) {
        if (!loaded) load(env)
        if (_playAllItems.value.isNotEmpty()) _playAllIndex.value else queueCurrentLocked(env)
    }

    fun queueCurrent(env: Env): PlaylistEntry? {
        val idx = queueIndex(env)
        val list = queueEntries(env)
        return if (idx in list.indices) list[idx] else null
    }

    fun queueIndexOfUrl(env: Env, videoUrl: String): Int =
        queueEntries(env).indexOfFirst { it.videoUrl == videoUrl }

    fun queueNext(env: Env): Int = synchronized(lock) {
        if (!loaded) load(env)
        val items = _playAllItems.value
        if (items.isNotEmpty()) {
            val cur = _playAllIndex.value
            val next = if (cur < 0) 0 else (cur + 1) % items.size
            _playAllIndex.value = next
            return@synchronized next
        }
        queueNextIndex(queueCurrentLocked(env), queueLocked(env).entries.size)
    }

    fun queuePrev(env: Env): Int = synchronized(lock) {
        if (!loaded) load(env)
        val items = _playAllItems.value
        if (items.isNotEmpty()) {
            val cur = _playAllIndex.value
            val prev = if (cur <= 0) items.size - 1 else cur - 1
            _playAllIndex.value = prev
            return@synchronized prev
        }
        queuePrevIndex(queueCurrentLocked(env), queueLocked(env).entries.size)
    }

    fun queueSetCurrent(env: Env, index: Int) = synchronized(lock) {
        if (!loaded) load(env)
        val playAll = _playAllItems.value
        if (playAll.isNotEmpty()) {
            val clamped = index.coerceIn(-1, playAll.lastIndex)
            _playAllIndex.value = clamped
            return@synchronized
        }
        val (main, _, others) = loadLocked(env)
        val activeId = _activeFlow.value
        if (activeId == MAIN_ID) {
            persist(env, main, index.coerceIn(-1, main.entries.lastIndex), others, activeId)
        } else {
            val pIdx = others.indexOfFirst { it.id == activeId }
            if (pIdx >= 0) {
                val p = others[pIdx]
                others[pIdx] = p.copy(currentIndex = index.coerceIn(-1, p.entries.lastIndex))
            }
            persist(env, main, queueCurrentLocked(env), others, activeId)
        }
    }

    private fun queueLocked(env: Env): NamedPlaylist {
        val all = _playlistsFlow.value
        return all.firstOrNull { it.id == _activeFlow.value }
            ?: all.firstOrNull { it.id == MAIN_ID }
            ?: NamedPlaylist(MAIN_ID, MAIN_DEFAULT_NAME, emptyList())
    }

    private fun queueCurrentLocked(env: Env): Int {
        val q = queueLocked(env)
        return q.currentIndex.coerceIn(-1, q.entries.lastIndex)
    }

    fun current(env: Env): PlaylistEntry? {
        val idx = currentIndex(env)
        val list = entries(env)
        return if (idx in list.indices) list[idx] else null
    }

    fun playlists(env: Env): List<NamedPlaylist> = synchronized(lock) {
        if (!loaded) load(env)
        // Every playlist list in the app is A-Z; sort once at the source so no
        // caller can accidentally show creation order.
        _playlistsFlow.value.sortedBy { it.name.lowercase(java.util.Locale.getDefault()) }
    }

    fun mainPlaylist(env: Env): NamedPlaylist = synchronized(lock) {
        if (!loaded) load(env)
        _playlistsFlow.value.firstOrNull { it.id == MAIN_ID }
            ?: NamedPlaylist(MAIN_ID, MAIN_DEFAULT_NAME, _flow.value)
    }

    fun playFromPlaylist(env: Env, playlistId: String, index: Int): PlaylistEntry? = synchronized(lock) {
        if (!loaded) load(env)
        val (main, current, others) = loadLocked(env)
        val entry: PlaylistEntry?
        if (playlistId == MAIN_ID) {
            entry = main.entries.getOrNull(index)
        } else {
            val pIdx = others.indexOfFirst { it.id == playlistId }
            if (pIdx < 0) return@synchronized null
            entry = others[pIdx].entries.getOrNull(index)
        }
        if (entry == null) return@synchronized null

        if (playlistId == MAIN_ID) {
            persist(env, main, index, others, MAIN_ID)
        } else {
            val pIdx = others.indexOfFirst { it.id == playlistId }
            others[pIdx] = others[pIdx].copy(currentIndex = index)
            persist(env, main, current, others, playlistId)
        }

        val playAll = _playAllItems.value
        if (playAll.isNotEmpty() && playAll.any { it.videoUrl == entry.videoUrl }) {
            return@synchronized entry
        }
        exitPlayAll()
        entry
    }

    fun playUrlFromPlaylist(env: Env, playlistId: String, videoUrl: String): PlaylistEntry? = synchronized(lock) {
        if (!loaded) load(env)
        val p = _playlistsFlow.value.firstOrNull { it.id == playlistId } ?: return@synchronized null
        val idx = p.entries.indexOfFirst { it.videoUrl == videoUrl }
        if (idx < 0) return@synchronized null
        playFromPlaylist(env, playlistId, idx)
    }

    fun add(env: Env, entry: PlaylistEntry): Int = synchronized(lock) {
        addToPlaylistLocked(env, MAIN_ID, entry)
    }

    fun addOrReplace(env: Env, entry: PlaylistEntry): Int = synchronized(lock) {
        exitPlayAll()
        val (main, current, others) = loadLocked(env)
        val list = main.entries.toMutableList()
        val existingIdx = list.indexOfFirst { it.videoUrl == entry.videoUrl }
        val idx: Int
        if (existingIdx >= 0) {
            val prev = list[existingIdx]
            list[existingIdx] = entry.copy(
                streamUrl = entry.streamUrl ?: prev.streamUrl,
                locale = entry.locale ?: prev.locale,
                trackType = entry.trackType ?: prev.trackType,
                formatSuffix = entry.formatSuffix ?: prev.formatSuffix,
                localPath = entry.localPath ?: prev.localPath,
                localUri = entry.localUri ?: prev.localUri
            )
            idx = existingIdx
        } else {
            list.add(entry)
            idx = list.lastIndex
        }
        persist(env, main.copy(entries = list), idx, others, MAIN_ID)
        idx
    }

    fun removeAt(env: Env, index: Int): Boolean = synchronized(lock) {
        removeFromPlaylistLocked(env, MAIN_ID, index).first
    }

    fun clear(env: Env) = synchronized(lock) {
        val (_, _, others) = loadLocked(env)
        persist(env, NamedPlaylist(MAIN_ID, mainPlaylist(env).name, emptyList()), -1, others)
    }

    fun move(env: Env, from: Int, to: Int) = synchronized(lock) {
        moveInPlaylistLocked(env, MAIN_ID, from, to)
    }

    fun setCurrent(env: Env, index: Int) = synchronized(lock) {
        val (main, _, others) = loadLocked(env)
        persist(env, main, index.coerceIn(-1, main.entries.lastIndex), others)
    }

    fun updateStreamUrl(env: Env, videoUrl: String, streamUrl: String, locale: String?, trackType: String?, formatSuffix: String? = null) = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val changedMain = updateEntry(main, videoUrl) {
            it.copy(streamUrl = streamUrl, locale = locale, trackType = trackType, formatSuffix = formatSuffix ?: it.formatSuffix)
        }
        val changedOthers = others.map { pl -> updateEntry(pl, videoUrl) {
            it.copy(streamUrl = streamUrl, locale = locale, trackType = trackType, formatSuffix = formatSuffix ?: it.formatSuffix)
        } }.toMutableList()
        persist(env, changedMain, current, changedOthers)
    }

    fun updateLocalPath(env: Env, videoUrl: String, localPath: String) = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val changedMain = updateEntry(main, videoUrl) { it.copy(localPath = localPath) }
        val changedOthers = others.map { pl -> updateEntry(pl, videoUrl) { it.copy(localPath = localPath) } }.toMutableList()
        persist(env, changedMain, current, changedOthers)
    }

    private fun updateEntry(playlist: NamedPlaylist, videoUrl: String, transform: (PlaylistEntry) -> PlaylistEntry): NamedPlaylist {
        val idx = playlist.entries.indexOfFirst { it.videoUrl == videoUrl }
        if (idx < 0) return playlist
        val list = playlist.entries.toMutableList()
        list[idx] = transform(list[idx])
        return playlist.copy(entries = list)
    }

    fun nextIndex(env: Env): Int = queueNext(env)

    fun prevIndex(env: Env): Int = queuePrev(env)

    fun createPlaylist(env: Env, name: String): NamedPlaylist = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val created = NamedPlaylist(UUID.randomUUID().toString(), name.ifBlank { "Playlist" }, emptyList())
        others.add(created)
        persist(env, main, current, others)
        created
    }

    fun createLinkedPlaylist(
        env: Env,
        name: String,
        sourceUri: String,
        sourceDocId: String? = null
    ): NamedPlaylist = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val created = NamedPlaylist(
            UUID.randomUUID().toString(),
            name.ifBlank { "Playlist" },
            emptyList(),
            sourceUri = sourceUri,
            sourceDocId = sourceDocId
        )
        others.add(created)
        persist(env, main, current, others)
        created
    }

    fun replaceEntries(env: Env, playlistId: String, entries: List<PlaylistEntry>): Boolean = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val idx = others.indexOfFirst { it.id == playlistId }
        if (idx < 0) return@synchronized false
        val newIndex = entries.indexOfFirst { it.videoUrl == others[idx].entries.getOrNull(others[idx].currentIndex)?.videoUrl }
            .takeIf { it >= 0 } ?: others[idx].currentIndex.coerceIn(-1, entries.lastIndex)
        others[idx] = others[idx].copy(entries = entries, currentIndex = newIndex)
        persist(env, main, current, others)
        true
    }

    fun replaceEntriesIncludingMain(env: Env, playlistId: String, entries: List<PlaylistEntry>): Boolean = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        if (playlistId == MAIN_ID) {
            val newIndex = entries.indexOfFirst { it.videoUrl == main.entries.getOrNull(main.currentIndex)?.videoUrl }
                .takeIf { it >= 0 } ?: main.currentIndex.coerceIn(-1, entries.lastIndex)
            persist(env, main.copy(entries = entries), newIndex, others)
            return true
        }
        val idx = others.indexOfFirst { it.id == playlistId }
        if (idx < 0) return@synchronized false
        val newIndex = entries.indexOfFirst { it.videoUrl == others[idx].entries.getOrNull(others[idx].currentIndex)?.videoUrl }
            .takeIf { it >= 0 } ?: others[idx].currentIndex.coerceIn(-1, entries.lastIndex)
        others[idx] = others[idx].copy(entries = entries, currentIndex = newIndex)
        persist(env, main, current, others)
        true
    }

    fun relinkSource(
        env: Env,
        playlistId: String,
        sourceUri: String,
        sourceDocId: String?
    ): Boolean = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val idx = others.indexOfFirst { it.id == playlistId }
        if (idx < 0) return@synchronized false
        others[idx] = others[idx].copy(sourceUri = sourceUri, sourceDocId = sourceDocId)
        persist(env, main, current, others)
        true
    }

    fun renamePlaylist(env: Env, playlistId: String, newName: String): Boolean = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val safeName = newName.ifBlank { return@synchronized false }
        if (playlistId == MAIN_ID) {
            val archived = NamedPlaylist(UUID.randomUUID().toString(), safeName, main.entries)
            val keptOthers = others.filter { it.id != main.id }.toMutableList()
            val newMain = NamedPlaylist(MAIN_ID, MAIN_DEFAULT_NAME, emptyList())
            keptOthers.add(0, archived)
            persist(env, newMain, -1, keptOthers)
            return@synchronized true
        }
        val idx = others.indexOfFirst { it.id == playlistId }
        if (idx < 0) return@synchronized false
        others[idx] = others[idx].copy(name = safeName)
        persist(env, main, current, others)
        true
    }

    fun deletePlaylist(env: Env, playlistId: String): Boolean = synchronized(lock) {
        if (playlistId == MAIN_ID) {
            clear(env)
            return true
        }
        val (main, current, others) = loadLocked(env)
        val removed = others.removeAll { it.id == playlistId }
        if (removed) {
            val active = if (_activeFlow.value == playlistId) MAIN_ID else _activeFlow.value
            persist(env, main, current, others, active)
        }
        removed
    }

    fun addToPlaylist(env: Env, playlistId: String, entry: PlaylistEntry): Int = synchronized(lock) {
        addToPlaylistLocked(env, playlistId, entry)
    }

    fun addManyToPlaylist(env: Env, playlistId: String, entries: List<PlaylistEntry>): Int = synchronized(lock) {
        if (entries.isEmpty()) return@synchronized 0
        entries.forEach { addToPlaylistLocked(env, playlistId, it) }
        entries.size
    }

    fun upsertLocalDownload(env: Env, entry: PlaylistEntry) = synchronized(lock) {
        val (main, current, others) = loadLocked(env)
        val existingIdx = main.entries.indexOfFirst { it.videoUrl == entry.videoUrl }
        val merged = if (existingIdx >= 0) {
            mergeEntry(main.entries[existingIdx], entry)
        } else {
            entry
        }
        val m = main.copy(entries = if (existingIdx >= 0) {
            main.entries.toMutableList().also { it[existingIdx] = merged }
        } else {
            main.entries + merged
        })
        persist(env, m, current, others)
    }

    private fun addToPlaylistLocked(env: Env, playlistId: String, entry: PlaylistEntry): Int {
        val (main, current, others) = loadLocked(env)
        if (playlistId == MAIN_ID) {
            val list = main.entries.toMutableList()
            val existingIdx = list.indexOfFirst { it.videoUrl == entry.videoUrl }
            val idx = if (existingIdx >= 0) {
                // Same merge as custom playlists: a re-add must refresh the audio
                // pointer instead of silently keeping the old (video) entry.
                list[existingIdx] = mergeEntry(list[existingIdx], entry)
                existingIdx
            } else {
                list.add(entry)
                list.lastIndex
            }
            persist(env, main.copy(entries = list), current, others)
            return idx
        }
        val pIdx = others.indexOfFirst { it.id == playlistId }
        if (pIdx < 0) return -1
        val list = others[pIdx].entries.toMutableList()
        val existingIdx = list.indexOfFirst { it.videoUrl == entry.videoUrl }
        val idx = if (existingIdx >= 0) {
            val prev = list[existingIdx]
            list[existingIdx] = mergeEntry(prev, entry)
            existingIdx
        } else {
            list.add(entry)
            list.lastIndex
        }
        others[pIdx] = others[pIdx].copy(entries = list)
        persist(env, main, current, others)
        return idx
    }

    fun removeFromPlaylist(env: Env, playlistId: String, index: Int): Pair<Boolean, PlaylistEntry?> = synchronized(lock) {
        removeFromPlaylistLocked(env, playlistId, index)
    }

    private fun removeFromPlaylistLocked(env: Env, playlistId: String, index: Int): Pair<Boolean, PlaylistEntry?> {
        val (main, current, others) = loadLocked(env)
        if (playlistId == MAIN_ID) {
            val list = main.entries.toMutableList()
            if (index !in list.indices) return false to null
            val removed = list.removeAt(index)
            var cur = current
            cur = when {
                list.isEmpty() -> -1
                index < cur -> cur - 1
                index == cur -> minOf(cur, list.lastIndex)
                else -> cur
            }
            persist(env, main.copy(entries = list), cur, others)
            return true to removed
        }
        val pIdx = others.indexOfFirst { it.id == playlistId }
        if (pIdx < 0) return false to null
        val list = others[pIdx].entries.toMutableList()
        if (index !in list.indices) return false to null
        val removed = list.removeAt(index)
        val p = others[pIdx]
        var cur = p.currentIndex
        cur = when {
            list.isEmpty() -> -1
            index < cur -> cur - 1
            index == cur -> minOf(cur, list.lastIndex)
            else -> cur
        }
        others[pIdx] = p.copy(entries = list, currentIndex = cur)
        persist(env, main, current, others)
        return true to removed
    }

    fun moveInPlaylist(env: Env, playlistId: String, from: Int, to: Int) = synchronized(lock) {
        moveInPlaylistLocked(env, playlistId, from, to)
    }

    private fun moveInPlaylistLocked(env: Env, playlistId: String, from: Int, to: Int) {
        val (main, current, others) = loadLocked(env)
        if (playlistId == MAIN_ID) {
            val list = main.entries.toMutableList()
            if (from !in list.indices || to !in list.indices) return
            val item = list.removeAt(from)
            list.add(to, item)
            var cur = current
            cur = when (cur) {
                from -> to
                in minOf(from, to)..maxOf(from, to) -> if (from < to) cur - 1 else cur + 1
                else -> cur
            }
            persist(env, main.copy(entries = list, sortMode = "manual"), cur, others)
            return
        }
        val pIdx = others.indexOfFirst { it.id == playlistId }
        if (pIdx < 0) return
        val list = others[pIdx].entries.toMutableList()
        if (from !in list.indices || to !in list.indices) return
        val item = list.removeAt(from)
        list.add(to, item)
        val p = others[pIdx]
        var cur = p.currentIndex
        cur = when (cur) {
            from -> to
            in minOf(from, to)..maxOf(from, to) -> if (from < to) cur - 1 else cur + 1
            else -> cur
        }
        others[pIdx] = p.copy(entries = list, currentIndex = cur, sortMode = "manual")
        persist(env, main, current, others)
    }

    fun snapshotPlaylist(env: Env, playlistId: String): NamedPlaylist? = synchronized(lock) {
        playlists(env).firstOrNull { it.id == playlistId }
    }

    fun containsUrl(env: Env, videoUrl: String): Boolean = synchronized(lock) {
        playlists(env).any { pl -> pl.entries.any { it.videoUrl == videoUrl } }
    }

    private fun mergeEntry(prev: PlaylistEntry, incoming: PlaylistEntry): PlaylistEntry {
        return incoming.copy(
            streamUrl = incoming.streamUrl ?: prev.streamUrl,
            locale = incoming.locale ?: prev.locale,
            trackType = incoming.trackType ?: prev.trackType,
            formatSuffix = incoming.formatSuffix ?: prev.formatSuffix,
            localPath = incoming.localPath ?: prev.localPath,
            localUri = incoming.localUri ?: prev.localUri
        )
    }
}
