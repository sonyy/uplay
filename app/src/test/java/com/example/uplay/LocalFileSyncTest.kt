package com.example.uplay

import org.junit.Assert.*
import org.junit.Test

class LocalFileSyncTest {
    private val contentDeleted = PlaylistEntry(
        videoUrl = "content://media/external/audio/song1.mp3",
        title = "Deleted content import",
        uploader = "Folder A",
        localUri = "content://media/external/audio/song1.mp3"
    )
    private val fileDeleted = PlaylistEntry(
        videoUrl = "file:///storage/emulated/0/Download/Uplay/song2.mp3",
        title = "Deleted file import",
        uploader = "Folder B",
        localPath = "/storage/emulated/0/Download/Uplay/song2.mp3"
    )
    private val httpGone = PlaylistEntry(
        videoUrl = "http://example.com/stream.m3u8",
        title = "Http stream",
        uploader = "Search"
    )
    private val httpsGone = PlaylistEntry(
        videoUrl = "https://youtube.com/watch?v=abc123",
        title = "Https stream",
        uploader = "Search"
    )
    private val contentKept = PlaylistEntry(
        videoUrl = "content://media/external/audio/song3.mp3",
        title = "Kept content import",
        uploader = "Folder A",
        localUri = "content://media/external/audio/song3.mp3"
    )
    private val fileKept = PlaylistEntry(
        videoUrl = "file:///storage/emulated/0/Download/Uplay/song4.mp3",
        title = "Kept file import",
        uploader = "Folder B",
        localPath = "/storage/emulated/0/Download/Uplay/song4.mp3"
    )

    private fun missing(entry: PlaylistEntry): Boolean = false
    private fun present(entry: PlaylistEntry): Boolean = true

    @Test fun isLocalEntryClassifiesUrls() {
        assertTrue(LocalFileSync.isLocalEntry(contentDeleted))
        assertTrue(LocalFileSync.isLocalEntry(fileDeleted))
        assertTrue(LocalFileSync.isLocalEntry(contentKept))
        assertTrue(LocalFileSync.isLocalEntry(fileKept))
        assertFalse(LocalFileSync.isLocalEntry(httpGone))
        assertFalse(LocalFileSync.isLocalEntry(httpsGone))
    }

    @Test fun pruneDeletesMissingLocalEntries() {
        val entries = listOf(contentDeleted, fileDeleted)
        val kept = LocalFileSync.pruneDeletedLocalEntries(entries) { missing(it) }
        assertEquals(emptyList<PlaylistEntry>(), kept)
    }

    @Test fun pruneKeepsNetworkEntriesEvenWhenMissing() {
        val entries = listOf(httpGone, httpsGone)
        val kept = LocalFileSync.pruneDeletedLocalEntries(entries) { missing(it) }
        assertEquals(listOf(httpGone, httpsGone), kept)
    }

    @Test fun pruneKeepsExistingLocalEntries() {
        val entries = listOf(contentKept, fileKept)
        val kept = LocalFileSync.pruneDeletedLocalEntries(entries) { present(it) }
        assertEquals(listOf(contentKept, fileKept), kept)
    }

    @Test fun prunePreservesOriginalOrder() {
        val entries = listOf(
            contentDeleted, httpGone, fileDeleted, httpsGone, contentKept, fileKept
        )
        val keptUrls = setOf(httpGone.videoUrl, httpsGone.videoUrl, contentKept.videoUrl, fileKept.videoUrl)
        val kept = LocalFileSync.pruneDeletedLocalEntries(entries) { keptUrls.contains(it.videoUrl) }
        assertEquals(listOf(httpGone, httpsGone, contentKept, fileKept), kept)
    }
}
