package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalImportCompositionTest {
    private fun e(url: String) = PlaylistEntry(url, url.substringAfterLast('/'), "x")

    @Test fun directChildrenPartitionWithoutLeakage() {
        val rootFiles = listOf(e("root/a.mp3"), e("root/b.mp4"))
        val rockFiles = listOf(e("root/rock/c.mp3"), e("root/rock/d.mp3"))
        val jazzFiles = listOf(e("root/jazz/e.mp3"))
        val groups = partitionDirectChildren(rootFiles, listOf(rockFiles, jazzFiles))

        assertEquals(rootFiles.map { it.videoUrl }, groups.parent.map { it.videoUrl })
        assertEquals(rockFiles.map { it.videoUrl }, groups.children[0].map { it.videoUrl })
        assertEquals(jazzFiles.map { it.videoUrl }, groups.children[1].map { it.videoUrl })
        assertTrue(groups.parent.none { it.videoUrl.contains("/rock/") || it.videoUrl.contains("/jazz/") })
        assertTrue(groups.children.flatten().none { it.videoUrl.startsWith("root/a") })
    }
}
