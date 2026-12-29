package com.example.uplay

import com.example.uplay.env.Env
import com.example.uplay.extractor.VideoItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists the last successfully loaded Home feed so reopening Home (or recreating the
 * Activity) restores the existing results without hitting the network. Only an explicit
 * pull-to-refresh may replace this cache.
 */
object HomeResultsStore {
    const val PREF = "uplay_home_results"
    private const val KEY_ITEMS = "items"
    private const val MAX_ITEMS = 50

    fun get(env: Env): List<VideoItem> = runCatching {
        val arr = JSONArray(env.prefs(PREF).getString(KEY_ITEMS, "[]") ?: "[]")
        List(minOf(arr.length(), MAX_ITEMS)) { i -> videoItemFromJson(arr.getJSONObject(i)) }
    }.getOrDefault(emptyList())

    fun save(env: Env, items: List<VideoItem>) {
        val arr = JSONArray()
        items.take(MAX_ITEMS).forEach { arr.put(it.toJson()) }
        env.prefs(PREF).putString(KEY_ITEMS, arr.toString())
    }
}

/** Pure decision shared by Home entry points: never auto-fetch when results already exist. */
object HomeResultsPolicy {
    fun shouldFetchHome(cachedCount: Int, visibleCount: Int, pullToRefresh: Boolean): Boolean =
        pullToRefresh || (cachedCount == 0 && visibleCount == 0)
}

private fun VideoItem.toJson(): JSONObject = JSONObject().apply {
    put("name", name)
    put("url", url)
    put("thumbnailUrl", thumbnailUrl)
    put("uploaderName", uploaderName)
    put("uploaderUrl", uploaderUrl)
    put("uploaderAvatarUrl", uploaderAvatarUrl)
    put("durationSeconds", durationSeconds)
    put("viewCount", viewCount)
    put("textualUploadDate", textualUploadDate)
}

private fun videoItemFromJson(o: JSONObject): VideoItem = VideoItem(
    name = o.optString("name"),
    url = o.optString("url"),
    thumbnailUrl = o.optString("thumbnailUrl").takeIf { it.isNotEmpty() },
    uploaderName = o.optString("uploaderName"),
    uploaderUrl = o.optString("uploaderUrl"),
    uploaderAvatarUrl = o.optString("uploaderAvatarUrl").takeIf { it.isNotEmpty() },
    durationSeconds = o.optLong("durationSeconds"),
    viewCount = o.optLong("viewCount"),
    textualUploadDate = o.optString("textualUploadDate").takeIf { it.isNotEmpty() }
)
