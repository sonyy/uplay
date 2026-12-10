package com.example.ytdl

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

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

// Persisted queue. Service (background) and UI (foreground) share it via SharedPreferences + StateFlow.
object PlaylistStore {
    private const val PREF = "ytdl_playlist"
    private const val KEY = "entries"
    private const val KEY_CURRENT = "current_index"

    private val _flow = MutableStateFlow<List<PlaylistEntry>>(emptyList())
    val flow: StateFlow<List<PlaylistEntry>> = _flow

    private val _currentFlow = MutableStateFlow(-1)
    val currentIndexFlow: StateFlow<Int> = _currentFlow

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        val out = ArrayList<PlaylistEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(PlaylistEntry.fromJson(o))
        }
        _flow.value = out
        _currentFlow.value = prefs.getInt(KEY_CURRENT, -1)
    }

    private fun save(context: Context, list: List<PlaylistEntry>, current: Int) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY, arr.toString())
            .putInt(KEY_CURRENT, current)
            .apply()
        _flow.value = list.map { PlaylistEntry.fromJson(it.toJson()) }
        _currentFlow.value = current
    }

    fun prime(context: Context) {
        if (_flow.value.isEmpty()) load(context)
    }

    fun entries(context: Context): List<PlaylistEntry> {
        if (_flow.value.isEmpty()) load(context)
        return _flow.value
    }

    fun currentIndex(context: Context): Int {
        if (_flow.value.isEmpty()) load(context)
        return _currentFlow.value
    }

    fun current(context: Context): PlaylistEntry? {
        val idx = currentIndex(context)
        val list = entries(context)
        return if (idx in list.indices) list[idx] else null
    }

    fun add(context: Context, entry: PlaylistEntry): Int {
        val list = entries(context).toMutableList()
        val existingIdx = list.indexOfFirst { it.videoUrl == entry.videoUrl }
        val idx: Int
        if (existingIdx >= 0) {
            idx = existingIdx
        } else {
            list.add(entry)
            idx = list.lastIndex
        }
        save(context, list, _currentFlow.value)
        return idx
    }

    fun addOrReplace(context: Context, entry: PlaylistEntry): Int {
        val list = entries(context).toMutableList()
        val existingIdx = list.indexOfFirst { it.videoUrl == entry.videoUrl }
        val idx: Int
        if (existingIdx >= 0) {
            list[existingIdx] = entry
            idx = existingIdx
        } else {
            list.add(entry)
            idx = list.lastIndex
        }
        save(context, list, idx)
        return idx
    }

    fun removeAt(context: Context, index: Int) {
        val list = entries(context).toMutableList()
        if (index !in list.indices) return
        list.removeAt(index)
        var cur = _currentFlow.value
        cur = when {
            list.isEmpty() -> -1
            index < cur -> cur - 1
            index == cur -> minOf(cur, list.lastIndex)
            else -> cur
        }
        save(context, list, cur)
    }

    fun clear(context: Context) {
        save(context, emptyList(), -1)
    }

    fun move(context: Context, from: Int, to: Int) {
        val list = entries(context).toMutableList()
        if (from !in list.indices || to !in list.indices) return
        val item = list.removeAt(from)
        list.add(to, item)
        var cur = _currentFlow.value
        cur = when (cur) {
            from -> to
            in minOf(from, to)..maxOf(from, to) -> if (from < to) cur - 1 else cur + 1
            else -> cur
        }
        save(context, list, cur)
    }

    fun setCurrent(context: Context, index: Int) {
        save(context, entries(context), index.coerceIn(-1, entries(context).lastIndex))
    }

    fun updateStreamUrl(context: Context, videoUrl: String, streamUrl: String, locale: String?, trackType: String?, formatSuffix: String? = null) {
        val list = entries(context).toMutableList()
        val idx = list.indexOfFirst { it.videoUrl == videoUrl }
        if (idx < 0) return
        list[idx] = list[idx].copy(streamUrl = streamUrl, locale = locale, trackType = trackType, formatSuffix = formatSuffix ?: list[idx].formatSuffix)
        save(context, list, _currentFlow.value)
    }

    fun updateLocalPath(context: Context, videoUrl: String, localPath: String) {
        val list = entries(context).toMutableList()
        val idx = list.indexOfFirst { it.videoUrl == videoUrl }
        if (idx < 0) return
        list[idx] = list[idx].copy(localPath = localPath)
        save(context, list, _currentFlow.value)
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
}
