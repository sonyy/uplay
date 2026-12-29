package com.example.uplay

import com.example.uplay.env.AppPaths
import com.example.uplay.env.ContentOpener
import com.example.uplay.env.Env
import com.example.uplay.env.FileSaver
import com.example.uplay.env.KeyValueStore
import com.example.uplay.env.NetworkMonitor
import com.example.uplay.extractor.VideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream

class HomeResultsStoreTest {

    private class FakePrefs : KeyValueStore {
        val strings = mutableMapOf<String, String>()
        override fun getString(key: String, default: String?): String? = strings[key] ?: default
        override fun putString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override fun getBoolean(key: String, default: Boolean): Boolean = default
        override fun putBoolean(key: String, value: Boolean) = Unit
        override fun getInt(key: String, default: Int): Int = default
        override fun putInt(key: String, value: Int) = Unit
    }

    private class FakeEnv(val prefsStore: FakePrefs) : Env {
        override fun prefs(name: String): KeyValueStore = prefsStore
        override val paths: AppPaths = object : AppPaths {
            override val filesDir: File = File(".")
            override val cacheDir: File = File(".")
        }
        override val network: NetworkMonitor = object : NetworkMonitor {
            override val isCellular: Boolean = false
            override val isUnmetered: Boolean = true
        }
        override val saver: FileSaver = object : FileSaver {
            override fun write(src: File, displayName: String, mimeType: String): File = throw UnsupportedOperationException()
            override fun writeToTree(treeUri: String, src: File, displayName: String, mimeType: String, docId: String?): String? = null
        }
        override val opener: ContentOpener = object : ContentOpener {
            override fun open(uri: String): InputStream? = null
        }
        override fun crashLog(t: Throwable, where: String) = Unit
    }

    private fun item(id: String) = VideoItem(
        name = "Song $id",
        url = "https://www.youtube.com/watch?v=$id",
        thumbnailUrl = "https://img.youtube.com/vi/$id/hqdefault.jpg",
        uploaderName = "Artist $id",
        uploaderUrl = "https://www.youtube.com/channel/$id",
        uploaderAvatarUrl = null,
        durationSeconds = 210,
        viewCount = 1234,
        textualUploadDate = "2 weeks ago"
    )

    @Test
    fun `saved home results round-trip through prefs`() {
        val env = FakeEnv(FakePrefs())
        val expected = listOf(item("a"), item("b"))
        HomeResultsStore.save(env, expected)
        assertEquals(expected, HomeResultsStore.get(env))
    }

    @Test
    fun `corrupt cache degrades to empty without throwing`() {
        val prefs = FakePrefs()
        prefs.strings[HomeResultsStore.PREF] = "{not json"
        assertTrue(HomeResultsStore.get(FakeEnv(prefs)).isEmpty())
    }

    @Test
    fun `re-entering Home with cached results does not fetch fresh results`() {
        assertTrue(HomeResultsPolicy.shouldFetchHome(
            cachedCount = 3, visibleCount = 3, pullToRefresh = false
        ) == false)
    }

    @Test
    fun `pull-down refresh always fetches fresh results`() {
        assertTrue(HomeResultsPolicy.shouldFetchHome(
            cachedCount = 3, visibleCount = 3, pullToRefresh = true
        ))
    }

    @Test
    fun `empty cache fetches initial results`() {
        assertTrue(HomeResultsPolicy.shouldFetchHome(
            cachedCount = 0, visibleCount = 0, pullToRefresh = false
        ))
    }
}
