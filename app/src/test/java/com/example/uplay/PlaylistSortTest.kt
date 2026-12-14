package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistSortTest {
    private fun e(url: String, title: String) = PlaylistEntry(videoUrl = url, title = title, uploader = "u")

    @Test
    fun songsSortedAtoZByTitleCaseInsensitive() {
        val input = listOf(e("u1", "banana"), e("u2", "Apple"), e("u3", "cherry"), e("u4", "Banana split"))
        val (sorted, _) = sortedEntriesWithRemappedIndex(input, -1)
        assertEquals(listOf("Apple", "banana", "Banana split", "cherry"), sorted.map { it.title })
    }

    @Test
    fun currentIndexRemappedToSameEntry() {
        val input = listOf(e("u1", "zebra"), e("u2", "apple"), e("u3", "mango"))
        val (sorted, idx) = sortedEntriesWithRemappedIndex(input, 0) // zebra selected
        assertEquals(listOf("apple", "mango", "zebra"), sorted.map { it.title })
        assertEquals(2, idx)
        assertEquals("u1", sorted[idx].videoUrl)
    }

    @Test
    fun noCurrentStaysNoCurrent() {
        val input = listOf(e("u1", "b"), e("u2", "a"))
        val (_, idx) = sortedEntriesWithRemappedIndex(input, -1)
        assertEquals(-1, idx)
    }

    @Test
    fun singleEntryUnchanged() {
        val input = listOf(e("u1", "only"))
        val (sorted, idx) = sortedEntriesWithRemappedIndex(input, 0)
        assertEquals(listOf("only"), sorted.map { it.title })
        assertEquals(0, idx)
    }

    @Test
    fun duplicateTitlesTieBreakByUrlDeterministic() {
        val input = listOf(e("u2", "Song"), e("u1", "Song"))
        val (sorted, _) = sortedEntriesWithRemappedIndex(input, -1)
        assertEquals(listOf("u1", "u2"), sorted.map { it.videoUrl })
    }
}
