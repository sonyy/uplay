package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueMathTest {
    @Test fun nextWrapsWithinQueue() {
        assertEquals(1, queueNextIndex(0, 3))
        assertEquals(0, queueNextIndex(2, 3))
        assertEquals(0, queueNextIndex(-1, 3))
        assertEquals(-1, queueNextIndex(0, 0))
    }

    @Test fun prevWrapsWithinQueue() {
        assertEquals(2, queuePrevIndex(0, 3))
        assertEquals(0, queuePrevIndex(1, 3))
        assertEquals(-1, queuePrevIndex(0, 0))
    }

    @Test fun customQueueStaysWithinItsOwnSize() {
        // Index 1 of a 2-item custom queue wraps to 0 — never a main-playlist position.
        assertEquals(0, queueNextIndex(1, 2))
        assertEquals(1, queuePrevIndex(0, 2))
    }

    @Test fun singleItemQueueReplaysItself() {
        // #10: one-item playlist — next/prev from lockscreen/island must replay
        // the same item, not kill the player.
        assertEquals(0, queueNextIndex(0, 1))
        assertEquals(0, queuePrevIndex(0, 1))
    }

    @Test fun shufflePicksDifferentItemWhenPossible() {
        val random = java.util.Random(7)
        repeat(40) {
            val next = shuffleOtherIndex(2, 5, random)
            assert(next in 0..4)
            assert(next != 2)
        }
        assertEquals(0, shuffleOtherIndex(0, 1, java.util.Random(1)))
        assertEquals(-1, shuffleOtherIndex(0, 0, java.util.Random(1)))
    }

    @Test fun syncedPlaylistDropsDeletedAndKeepsOrder() {
        val old = NamedPlaylist(
            id = "p1", name = "Folder",
            entries = listOf(
                PlaylistEntry("u://a", "A", "x"),
                PlaylistEntry("u://b", "B", "x"),
                PlaylistEntry("u://c", "C", "x")
            ),
            currentIndex = 1
        )
        val fresh = listOf(
            PlaylistEntry("u://c", "C", "x"),
            PlaylistEntry("u://d", "D", "x"),
            PlaylistEntry("u://a", "A", "x")
        )
        val merged = old.syncedEntries(fresh)
        // b deleted outside uplay → gone; a,c keep old order; d appended
        assertEquals(listOf("u://a", "u://c", "u://d"), merged.map { it.videoUrl })
    }

    @Test fun syncedPlaylistKeepsManuallyAddedNetworkEntries() {
        // Folder playlist + a YouTube item added manually from search: the folder
        // rescan knows nothing about it, but it must survive the sync.
        val old = NamedPlaylist(
            id = "p1", name = "Folder",
            entries = listOf(
                PlaylistEntry("content://a", "A", "x"),
                PlaylistEntry("https://www.youtube.com/watch?v=abc", "Added from search", "x")
            ),
            currentIndex = 0
        )
        val fresh = listOf(PlaylistEntry("content://a", "A", "x"))
        val merged = old.syncedEntries(fresh)
        assertEquals(
            listOf("content://a", "https://www.youtube.com/watch?v=abc"),
            merged.map { it.videoUrl }
        )
    }

    @Test fun rowPlaybackAndTapActionCoverPausedLocalAndError() {
        val url = "content://media/audio/1"
        val entry = PlaylistEntry(url, "Local", "Folder lokal", localUri = url)
        val paused = PlaybackUiState(isPaused = true, videoUrl = url, title = entry.title)
        assertEquals(RowPlayback.PAUSED, rowPlaybackFor(entry.videoUrl, paused))
        assertEquals(RowTapAction.RESUME_CURRENT, rowTapAction(rowPlaybackFor(entry.videoUrl, paused)))

        val errored = PlaybackUiState(error = "403", videoUrl = url)
        assertEquals(RowPlayback.PAUSED, rowPlaybackFor(entry.videoUrl, errored))

        val idleState = PlaybackUiState(videoUrl = null)
        assertEquals(RowPlayback.IDLE, rowPlaybackFor(entry.videoUrl, idleState))
        assertEquals(RowTapAction.RESTART_TRACK, rowTapAction(RowPlayback.IDLE))

        val playing = PlaybackUiState(isPlaying = true, videoUrl = url)
        assertEquals(RowTapAction.PAUSE_CURRENT, rowTapAction(rowPlaybackFor(entry.videoUrl, playing)))

        val loading = PlaybackUiState(isLoading = true, videoUrl = url)
        assertEquals(RowPlayback.LOADING, rowPlaybackFor(entry.videoUrl, loading))
        assertEquals(RowTapAction.PAUSE_CURRENT, rowTapAction(rowPlaybackFor(entry.videoUrl, loading)))

        val other = PlaybackUiState(isPlaying = true, videoUrl = "https://example/a")
        assertEquals(RowPlayback.IDLE, rowPlaybackFor(entry.videoUrl, other))
    }
}
