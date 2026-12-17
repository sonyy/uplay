package com.example.uplay.download

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

object HistoryStore {
    private const val PREF = "uplay_history"
    private const val KEY_SEARCH = "search_history"
    private const val KEY_DOWNLOADS = "download_history"
    private const val MAX_SEARCH = 20
    private const val MAX_DOWNLOADS = 100

    private val _downloadsFlow = MutableStateFlow<List<DownloadTask>>(emptyList())
    val downloadsFlow: StateFlow<List<DownloadTask>> = _downloadsFlow
    private val lock = Any()

    fun getSearchHistory(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_SEARCH, "[]"))
        return List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
    }

    fun addSearch(context: Context, query: String) {
        val q = query.trim()
        if (q.isBlank()) return
        synchronized(lock) {
            val list = getSearchHistory(context).toMutableList()
            list.removeAll { it.equals(q, ignoreCase = true) }
            list.add(0, q)
            val trimmed = list.take(MAX_SEARCH)
            val arr = JSONArray()
            trimmed.forEach { arr.put(it) }
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_SEARCH, arr.toString()).apply()
        }
    }

    fun removeSearch(context: Context, query: String) {
        synchronized(lock) {
            val list = getSearchHistory(context).filterNot { it.equals(query.trim(), ignoreCase = true) }
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_SEARCH, arr.toString()).apply()
        }
    }

    fun clearSearch(context: Context) {
        synchronized(lock) {
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_SEARCH, "[]").apply()
        }
    }

    fun getDownloads(context: Context): List<DownloadTask> {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_DOWNLOADS, "[]"))
        val out = ArrayList<DownloadTask>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(DownloadTask.fromJson(o))
        }
        return out
    }

    fun primeDownloadsFlow(context: Context) {
        _downloadsFlow.value = getDownloads(context)
    }

    fun emitDownloads(context: Context) {
        _downloadsFlow.value = getDownloads(context)
    }

    fun upsertDownload(context: Context, task: DownloadTask) {
        synchronized(lock) {
            val list = getDownloads(context).toMutableList()
            val idx = list.indexOfFirst { it.id == task.id }
            if (idx >= 0) list[idx] = task else list.add(0, task)
            saveDownloads(context, list.take(MAX_DOWNLOADS))
        }
    }

    fun removeDownload(context: Context, id: String) {
        synchronized(lock) {
            val list = getDownloads(context).filterNot { it.id == id }
            saveDownloads(context, list)
        }
    }

    fun clearDownloads(context: Context) {
        synchronized(lock) {
            saveDownloads(context, emptyList())
        }
    }

    private fun saveDownloads(context: Context, list: List<DownloadTask>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_DOWNLOADS, arr.toString()).apply()
        _downloadsFlow.value = list.map { snapshotOf(it) }
    }

    // Copy with fresh JSON round-trip so StateFlow never sees the same mutated instance twice.
    private fun snapshotOf(task: DownloadTask): DownloadTask = DownloadTask.fromJson(task.toJson())
}
