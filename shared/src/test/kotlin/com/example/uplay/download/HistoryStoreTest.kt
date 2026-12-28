package com.example.uplay.download

import com.example.uplay.env.AppPaths
import com.example.uplay.env.ContentOpener
import com.example.uplay.env.Env
import com.example.uplay.env.FileSaver
import com.example.uplay.env.KeyValueStore
import com.example.uplay.env.NetworkMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

class HistoryStoreTest {

    private class CountingPrefs : KeyValueStore {
        val strings = mutableMapOf<String, String>()
        val getStringCalls = AtomicInteger(0)

        override fun getString(key: String, default: String?): String? {
            getStringCalls.incrementAndGet()
            return strings[key] ?: default
        }

        override fun putString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }

        override fun getBoolean(key: String, default: Boolean): Boolean = default
        override fun putBoolean(key: String, value: Boolean) = Unit
        override fun getInt(key: String, default: Int): Int = default
        override fun putInt(key: String, value: Int) = Unit
    }

    private class FakeEnv(val prefsStore: CountingPrefs) : Env {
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

    private fun task(id: String) = DownloadTask(
        id = id,
        videoPageUrl = "https://www.youtube.com/watch?v=$id",
        title = "Song $id",
        uploader = "Artist",
        kind = DownloadKind.AUDIO_MP3,
        label = "128k",
        mimeType = "audio/mpeg",
        formatSuffix = "mp3",
        targetName = "$id.mp3",
        state = DownloadState.DOWNLOADING
    )

    @Test
    fun `progress upserts do not re-read prefs from storage on every tick`() {
        val prefs = CountingPrefs()
        val env = FakeEnv(prefs)
        HistoryStore.clearDownloads(env)
        val t = task("tick")
        HistoryStore.upsertDownload(env, t)
        val readsBefore = prefs.getStringCalls.get()
        for (i in 1..20) {
            t.convertPercent = i
            t.message = "Mengonversi ke MP3... $i%"
            HistoryStore.upsertDownload(env, t)
        }
        val extraReads = prefs.getStringCalls.get() - readsBefore
        assertTrue("expected cached list to avoid re-reading prefs on each upsert, extraReads=$extraReads", extraReads <= 1)

        val stored = HistoryStore.getDownloads(env)
        assertEquals(1, stored.size)
        assertEquals(20, stored[0].convertPercent)
        assertEquals(1, HistoryStore.downloadsFlow.value.size)
    }

    @Test
    fun `getDownloads returns copies so caller mutation does not corrupt cache until upsert`() {
        val prefs = CountingPrefs()
        val env = FakeEnv(prefs)
        HistoryStore.clearDownloads(env)
        HistoryStore.upsertDownload(env, task("iso"))

        val fetched = HistoryStore.getDownloads(env)
        fetched[0].state = DownloadState.PAUSED
        fetched[0].message = "Terhenti"

        val after = HistoryStore.getDownloads(env)
        assertEquals(DownloadState.DOWNLOADING, after[0].state)
        assertNotSame(after[0], HistoryStore.downloadsFlow.value[0])

        HistoryStore.upsertDownload(env, fetched[0])
        assertEquals(DownloadState.PAUSED, HistoryStore.getDownloads(env)[0].state)
        assertEquals(DownloadState.PAUSED, HistoryStore.downloadsFlow.value[0].state)
    }

    @Test
    fun `remove and clear keep flow and storage consistent`() {
        val prefs = CountingPrefs()
        val env = FakeEnv(prefs)
        HistoryStore.clearDownloads(env)
        HistoryStore.upsertDownload(env, task("a"))
        HistoryStore.upsertDownload(env, task("b"))
        assertEquals(2, HistoryStore.getDownloads(env).size)

        HistoryStore.removeDownload(env, "a")
        assertEquals(listOf("b"), HistoryStore.getDownloads(env).map { it.id })
        assertEquals(listOf("b"), HistoryStore.downloadsFlow.value.map { it.id })

        HistoryStore.clearDownloads(env)
        assertTrue(HistoryStore.getDownloads(env).isEmpty())
        assertTrue(HistoryStore.downloadsFlow.value.isEmpty())
        assertEquals("[]", prefs.strings["download_history"])
    }
}
