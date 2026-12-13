package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProgressDiffTest {

    private fun p(downloaded: Long, total: Long) = AudioPrefetcher.PrefetchProgress(downloaded, total)
    private fun item(url: String) = PlaylistEntry(url, url, "x")

    @Test fun finishedDownloadCountsAsChangedSoBarCanHide() {
        val items = listOf(item("u://a"), item("u://b"))
        val old = mapOf("u://a" to p(5, 10), "u://b" to p(1, 10))
        val fresh = mapOf("u://b" to p(2, 10))
        assertEquals(listOf(0, 1), progressDirtyIndices(old, fresh, items))
    }

    @Test fun sameProgressIsNotDirty() {
        val items = listOf(item("u://a"), item("u://b"))
        val map = mapOf("u://a" to p(5, 10))
        assertEquals(emptyList<Int>(), progressDirtyIndices(map, map, items))
    }

    @Test fun onlyItemsWhoseValueMovedAreDirty() {
        val items = listOf(item("u://a"), item("u://b"))
        val old = mapOf("u://a" to p(5, 10), "u://b" to p(3, 10))
        val fresh = mapOf("u://a" to p(6, 10), "u://b" to p(3, 10))
        assertEquals(listOf(0), progressDirtyIndices(old, fresh, items))
    }

    @Test fun convertedItemShowsNoBar() {
        val converted = PlaylistEntry("u://a", "A", "x", localPath = "/tmp/a.m4a")
        assertNull(progressForEntry(converted, mapOf("u://a" to p(5, 10))))
    }

    @Test fun finishedProgressShowsNoBar() {
        assertNull(progressForEntry(item("u://a"), mapOf("u://a" to p(10, 10))))
    }

    @Test fun runningDownloadStillShowsBar() {
        assertEquals(p(5, 10), progressForEntry(item("u://a"), mapOf("u://a" to p(5, 10))))
    }

    @Test fun missingEntryShowsNoBar() {
        assertNull(progressForEntry(item("u://a"), emptyMap()))
    }
}
