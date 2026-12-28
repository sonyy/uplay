package com.example.uplay.download

import com.example.uplay.env.Env
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray

object HistoryStore {
    private const val PREF = "uplay_history"
    private const val KEY_SEARCH = "search_history"
    private const val KEY_DOWNLOADS = "download_history"
    private const val MAX_SEARCH = 20
    private const val MAX_DOWNLOADS = 100

    private val _downloadsFlow = MutableStateFlow<List<DownloadTask>>(emptyList())
    val downloadsFlow: StateFlow<List<DownloadTask>> = _downloadsFlow
    private val lock = Any()
    private var cachedEnv: Env? = null
    private var cachedDownloads: List<DownloadTask> = emptyList()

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

    fun getDownloads(env: Env): List<DownloadTask> = synchronized(lock) {
        ensureCacheLoadedLocked(env)
        cachedDownloads.map { it.copy() }
    }

    fun primeDownloadsFlow(env: Env) {
        _downloadsFlow.value = getDownloads(env)
    }

    fun emitDownloads(env: Env) {
        _downloadsFlow.value = getDownloads(env)
    }

    fun upsertDownload(env: Env, task: DownloadTask) {
        synchronized(lock) {
            ensureCacheLoadedLocked(env)
            val list = cachedDownloads.toMutableList()
            val idx = list.indexOfFirst { it.id == task.id }
            val snapshot = task.copy()
            if (idx >= 0) list[idx] = snapshot else list.add(0, snapshot)
            saveDownloadsLocked(env, list.take(MAX_DOWNLOADS))
        }
    }

    fun removeDownload(env: Env, id: String) {
        synchronized(lock) {
            ensureCacheLoadedLocked(env)
            val list = cachedDownloads.filterNot { it.id == id }
            saveDownloadsLocked(env, list)
        }
    }

    fun clearDownloads(env: Env) {
        synchronized(lock) {
            saveDownloadsLocked(env, emptyList())
        }
    }

    private fun ensureCacheLoadedLocked(env: Env) {
        if (cachedEnv === env) return
        val prefs = env.prefs(PREF)
        val arr = JSONArray(prefs.getString(KEY_DOWNLOADS, "[]"))
        val out = ArrayList<DownloadTask>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(DownloadTask.fromJson(o))
        }
        cachedDownloads = out
        cachedEnv = env
    }

    private fun saveDownloadsLocked(env: Env, list: List<DownloadTask>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        env.prefs(PREF).putString(KEY_DOWNLOADS, arr.toString())
        cachedDownloads = list.map { it.copy() }
        cachedEnv = env
        _downloadsFlow.value = cachedDownloads.map { it.copy() }
    }
}
