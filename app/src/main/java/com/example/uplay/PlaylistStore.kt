package com.example.uplay

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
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
    val localPath: String? = null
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
            localPath = o.optString("localPath").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}

data class NamedPlaylist(
    val id: String,
    val name: String,
    val entries: List<PlaylistEntry>
)

// Persisted playlists. "main" always exists and is the playback queue.
// Every mutation is serialized under [lock].
object PlaylistStore {
    private const val PREF = "uplay_playlist"
    private const val KEY = "entries"
    private const val KEY_CURRENT = "current_index"
    private const val KEY_STATE = "state_v2"

    const val MAIN_ID = "main"
    const val MAIN_DEFAULT_NAME = "Main Playlist"

    private val lock = Any()

    private val _flow = MutableStateFlow<List<PlaylistEntry>>(emptyList())
    val flow: StateFlow<List<PlaylistEntry>> = _flow

    private val _currentFlow = MutableStateFlow(-1)
    val currentIndexFlow: StateFlow<Int> = _currentFlow

    private val _playlistsFlow = MutableStateFlow<List<NamedPlaylist>>(emptyList())
    val playlistsFlow: StateFlow<List<NamedPlaylist>> = _playlistsFlow

    private fun defaultMain(entries: List<PlaylistEntry> = emptyList(), current: Int = -1): JSONObject {
        return JSONObject().apply {
            put("id", MAIN_ID)
            put("name", MAIN_DEFAULT_NAME)
            put("entries", JSONArray().also { arr -> entries.forEach { arr.put(it.toJson()) } })
            put("currentIndex", current)
        }
    }

    private fun readState(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_STATE, null)
        if (raw != null) {
            return runCatching { JSONObject(raw) }.getOrElse { migrateLegacy(prefs) }
        }
        return migrateLegacy(prefs)
    }

    private fun migrateLegacy(prefs: android.content.SharedPreferences): JSONObject {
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
            entries = parseEntries(obj.optJSONArray("entries"))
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

    private fun persist(context: Context, main: NamedPlaylist, current: Int, others: List<NamedPlaylist>) {
        val mainObj = JSONObject().apply {
            put("id", MAIN_ID)
            put("name", main.name.ifBlank { MAIN_DEFAULT_NAME })
            put("entries", JSONArray().also { arr -> main.entries.forEach { arr.put(it.toJson()) } })
            put("currentIndex", current.coerceIn(-1, main.entries.lastIndex))
        }
        val othersArr = JSONArray()
        others.filter { it.id != MAIN_ID }.forEach { p ->
            othersArr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("entries", JSONArray().also { arr -> p.entries.forEach { arr.put(it.toJson()) } })
            })
        }
        val state = JSONObject().apply {
            put("main", mainObj)
            put("playlists", othersArr)
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_STATE, state.toString())
            .apply()
        _flow.value = main.entries.map { PlaylistEntry.fromJson(it.toJson()) }
        _currentFlow.value = current.coerceIn(-1, main.entries.lastIndex)
        val all = ArrayList<NamedPlaylist>(others.size + 1)
        all.add(NamedPlaylist(MAIN_ID, main.name.ifBlank { MAIN_DEFAULT_NAME }, _flow.value))
        others.filter { it.id != MAIN_ID }.forEach { p ->
            all.add(p.copy(entries = p.entries.map { PlaylistEntry.fromJson(it.toJson()) }))
        }
        _playlistsFlow.value = all
    }

    private fun loadLocked(context: Context): Triple<NamedPlaylist, Int, MutableList<NamedPlaylist>> {
        val state = readState(context)
        val (main, current) = mainFromState(state)
        val others = othersFromState(state)
        return Triple(main, current, others)
    }

    fun load(context: Context) {
        synchronized(lock) {
            val (main, current, others) = loadLocked(context)
            persist(context, main, current, others)
        }
    }

    fun prime(context: Context) {
        if (_playlistsFlow.value.isEmpty()) load(context)
    }

    fun entries(context: Context): List<PlaylistEntry> = synchronized(lock) {
        if (_playlistsFlow.value.isEmpty()) load(context)
        _flow.value
    }

    fun currentIndex(context: Context): Int = synchronized(lock) {
        if (_playlistsFlow.value.isEmpty()) load(context)
        _currentFlow.value
    }

    fun current(context: Context): PlaylistEntry? {
        val idx = currentIndex(context)
        val list = entries(context)
        return if (idx in list.indices) list[idx] else null
    }

    fun playlists(context: Context): List<NamedPlaylist> = synchronized(lock) {
        if (_playlistsFlow.value.isEmpty()) load(context)
        _playlistsFlow.value
    }

    fun mainPlaylist(context: Context): NamedPlaylist = synchronized(lock) {
        if (_playlistsFlow.value.isEmpty()) load(context)
        _playlistsFlow.value.firstOrNull { it.id == MAIN_ID }
            ?: NamedPlaylist(MAIN_ID, MAIN_DEFAULT_NAME, _flow.value)
    }

    fun add(context: Context, entry: PlaylistEntry): Int = synchronized(lock) {
        addToPlaylistLocked(context, MAIN_ID, entry)
    }

    fun addOrReplace(context: Context, entry: PlaylistEntry): Int = synchronized(lock) {
        val (main, current, others) = loadLocked(context)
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
                localPath = entry.localPath ?: prev.localPath
            )
            idx = existingIdx
        } else {
            list.add(entry)
            idx = list.lastIndex
        }
        persist(context, main.copy(entries = list), idx, others)
        idx
    }

    fun removeAt(context: Context, index: Int): Boolean = synchronized(lock) {
        removeFromPlaylistLocked(context, MAIN_ID, index).first
    }

    fun clear(context: Context) = synchronized(lock) {
        val (_, _, others) = loadLocked(context)
        persist(context, NamedPlaylist(MAIN_ID, mainPlaylist(context).name, emptyList()), -1, others)
    }

    fun move(context: Context, from: Int, to: Int) = synchronized(lock) {
        moveInPlaylistLocked(context, MAIN_ID, from, to)
    }

    fun setCurrent(context: Context, index: Int) = synchronized(lock) {
        val (main, _, others) = loadLocked(context)
        persist(context, main, index.coerceIn(-1, main.entries.lastIndex), others)
    }

    fun updateStreamUrl(context: Context, videoUrl: String, streamUrl: String, locale: String?, trackType: String?, formatSuffix: String? = null) = synchronized(lock) {
        val (main, current, others) = loadLocked(context)
        val changedMain = updateEntry(main, videoUrl) {
            it.copy(streamUrl = streamUrl, locale = locale, trackType = trackType, formatSuffix = formatSuffix ?: it.formatSuffix)
        }
        val changedOthers = others.map { pl -> updateEntry(pl, videoUrl) {
            it.copy(streamUrl = streamUrl, locale = locale, trackType = trackType, formatSuffix = formatSuffix ?: it.formatSuffix)
        } }.toMutableList()
        persist(context, changedMain, current, changedOthers)
    }

    fun updateLocalPath(context: Context, videoUrl: String, localPath: String) = synchronized(lock) {
        val (main, current, others) = loadLocked(context)
        val changedMain = updateEntry(main, videoUrl) { it.copy(localPath = localPath) }
        val changedOthers = others.map { pl -> updateEntry(pl, videoUrl) { it.copy(localPath = localPath) } }.toMutableList()
        persist(context, changedMain, current, changedOthers)
    }

    private fun updateEntry(playlist: NamedPlaylist, videoUrl: String, transform: (PlaylistEntry) -> PlaylistEntry): NamedPlaylist {
        val idx = playlist.entries.indexOfFirst { it.videoUrl == videoUrl }
        if (idx < 0) return playlist
        val list = playlist.entries.toMutableList()
        list[idx] = transform(list[idx])
        return playlist.copy(entries = list)
    }

    fun nextIndex(context: Context): Int {
        val cur = currentIndex(context)
        val size = entries(context).size
        if (size == 0) return -1
        return if (cur < 0) 0 else (cur + 1) % size
    }

    fun prevIndex(context: Context): Int {
        val cur = currentIndex(context)
        val size = entries(context).size
        if (size == 0) return -1
        return if (cur <= 0) size - 1 else cur - 1
    }

    fun createPlaylist(context: Context, name: String): NamedPlaylist = synchronized(lock) {
        val (main, current, others) = loadLocked(context)
        val created = NamedPlaylist(UUID.randomUUID().toString(), name.ifBlank { "Playlist" }, emptyList())
        others.add(created)
        persist(context, main, current, others)
        created
    }

    fun renamePlaylist(context: Context, playlistId: String, newName: String): Boolean = synchronized(lock) {
        val (main, current, others) = loadLocked(context)
        val safeName = newName.ifBlank { return@synchronized false }
        if (playlistId == MAIN_ID) {
            val archived = NamedPlaylist(UUID.randomUUID().toString(), safeName, main.entries)
            val keptOthers = others.filter { it.id != main.id }.toMutableList()
            val newMain = NamedPlaylist(MAIN_ID, MAIN_DEFAULT_NAME, emptyList())
            keptOthers.add(0, archived)
            persist(context, newMain, -1, keptOthers)
            return@synchronized true
        }
        val idx = others.indexOfFirst { it.id == playlistId }
        if (idx < 0) return@synchronized false
        others[idx] = others[idx].copy(name = safeName)
        persist(context, main, current, others)
        true
    }

    fun deletePlaylist(context: Context, playlistId: String): Boolean = synchronized(lock) {
        if (playlistId == MAIN_ID) {
            clear(context)
            return true
        }
        val (main, current, others) = loadLocked(context)
        val removed = others.removeAll { it.id == playlistId }
        if (removed) persist(context, main, current, others)
        removed
    }

    fun addToPlaylist(context: Context, playlistId: String, entry: PlaylistEntry): Int = synchronized(lock) {
        addToPlaylistLocked(context, playlistId, entry)
    }

    private fun addToPlaylistLocked(context: Context, playlistId: String, entry: PlaylistEntry): Int {
        val (main, current, others) = loadLocked(context)
        if (playlistId == MAIN_ID) {
            val list = main.entries.toMutableList()
            val existingIdx = list.indexOfFirst { it.videoUrl == entry.videoUrl }
            val idx = if (existingIdx >= 0) existingIdx else {
                list.add(entry)
                list.lastIndex
            }
            persist(context, main.copy(entries = list), current, others)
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
        persist(context, main, current, others)
        return idx
    }

    fun removeFromPlaylist(context: Context, playlistId: String, index: Int): Pair<Boolean, PlaylistEntry?> = synchronized(lock) {
        removeFromPlaylistLocked(context, playlistId, index)
    }

    private fun removeFromPlaylistLocked(context: Context, playlistId: String, index: Int): Pair<Boolean, PlaylistEntry?> {
        val (main, current, others) = loadLocked(context)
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
            persist(context, main.copy(entries = list), cur, others)
            return true to removed
        }
        val pIdx = others.indexOfFirst { it.id == playlistId }
        if (pIdx < 0) return false to null
        val list = others[pIdx].entries.toMutableList()
        if (index !in list.indices) return false to null
        val removed = list.removeAt(index)
        others[pIdx] = others[pIdx].copy(entries = list)
        persist(context, main, current, others)
        return true to removed
    }

    fun moveInPlaylist(context: Context, playlistId: String, from: Int, to: Int) = synchronized(lock) {
        moveInPlaylistLocked(context, playlistId, from, to)
    }

    private fun moveInPlaylistLocked(context: Context, playlistId: String, from: Int, to: Int) {
        val (main, current, others) = loadLocked(context)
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
            persist(context, main.copy(entries = list), cur, others)
            return
        }
        val pIdx = others.indexOfFirst { it.id == playlistId }
        if (pIdx < 0) return
        val list = others[pIdx].entries.toMutableList()
        if (from !in list.indices || to !in list.indices) return
        val item = list.removeAt(from)
        list.add(to, item)
        others[pIdx] = others[pIdx].copy(entries = list)
        persist(context, main, current, others)
    }

    fun snapshotPlaylist(context: Context, playlistId: String): NamedPlaylist? = synchronized(lock) {
        playlists(context).firstOrNull { it.id == playlistId }
    }

    fun containsUrl(context: Context, videoUrl: String): Boolean = synchronized(lock) {
        playlists(context).any { pl -> pl.entries.any { it.videoUrl == videoUrl } }
    }

    private fun mergeEntry(prev: PlaylistEntry, incoming: PlaylistEntry): PlaylistEntry {
        return incoming.copy(
            streamUrl = incoming.streamUrl ?: prev.streamUrl,
            locale = incoming.locale ?: prev.locale,
            trackType = incoming.trackType ?: prev.trackType,
            formatSuffix = incoming.formatSuffix ?: prev.formatSuffix,
            localPath = incoming.localPath ?: prev.localPath
        )
    }
}
