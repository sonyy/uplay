package com.example.uplay.download

import com.example.uplay.env.Env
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

    fun getSearchHistory(env: Env): List<String> {
        val prefs = env.prefs(PREF)
        val arr = JSONArray(prefs.getString(KEY_SEARCH, "[]"))
        return List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
    }

    fun addSearch(env: Env, query: String) {
        val q = query.trim()
        if (q.isBlank()) return
        synchronized(lock) {
            val list = getSearchHistory(env).toMutableList()
            list.removeAll { it.equals(q, ignoreCase = true) }
            list.add(0, q)
            val trimmed = list.take(MAX_SEARCH)
            val arr = JSONArray()
            trimmed.forEach { arr.put(it) }
            env.prefs(PREF).putString(KEY_SEARCH, arr.toString())
        }
    }

    fun removeSearch(env: Env, query: String) {
        synchronized(lock) {
            val list = getSearchHistory(env).filterNot { it.equals(query.trim(), ignoreCase = true) }
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            env.prefs(PREF).putString(KEY_SEARCH, arr.toString())
        }
    }

    fun clearSearch(env: Env) {
        synchronized(lock) {
            env.prefs(PREF).putString(KEY_SEARCH, "[]")
        }
    }

    fun getDownloads(env: Env): List<DownloadTask> {
        val prefs = env.prefs(PREF)
        val arr = JSONArray(prefs.getString(KEY_DOWNLOADS, "[]"))
        val out = ArrayList<DownloadTask>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(DownloadTask.fromJson(o))
        }
        return out
    }

    fun primeDownloadsFlow(env: Env) {
        _downloadsFlow.value = getDownloads(env)
    }

    fun emitDownloads(env: Env) {
        _downloadsFlow.value = getDownloads(env)
    }

    fun upsertDownload(env: Env, task: DownloadTask) {
        synchronized(lock) {
            val list = getDownloads(env).toMutableList()
            val idx = list.indexOfFirst { it.id == task.id }
            if (idx >= 0) list[idx] = task else list.add(0, task)
            saveDownloads(env, list.take(MAX_DOWNLOADS))
        }
    }

    fun removeDownload(env: Env, id: String) {
        synchronized(lock) {
            val list = getDownloads(env).filterNot { it.id == id }
            saveDownloads(env, list)
        }
    }

    fun clearDownloads(env: Env) {
        synchronized(lock) {
            saveDownloads(env, emptyList())
        }
    }

    private fun saveDownloads(env: Env, list: List<DownloadTask>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        env.prefs(PREF).putString(KEY_DOWNLOADS, arr.toString())
        _downloadsFlow.value = list.map { snapshotOf(it) }
    }

    // Copy with fresh JSON round-trip so StateFlow never sees the same mutated instance twice.
    private fun snapshotOf(task: DownloadTask): DownloadTask = DownloadTask.fromJson(task.toJson())
}