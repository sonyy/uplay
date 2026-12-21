package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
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

    @Test fun shuffleStepNextNeverRepeatsUntilAllPlayed() {
        val random = java.util.Random(123)
        val size = 20
        var order = buildShuffleCycle(size, random = random)
        var pos = 0
        var current = order[pos]
        var count = 0
        val played = mutableListOf(current)
        repeat(size - 1) {
            val step = shuffleStep(order, pos, current, size, count, random, forward = true)
            order = step.order; pos = step.pos; count = step.count
            played += step.next
            assertNotEquals("next must differ from current", current, step.next)
            current = step.next
        }
        assertEquals(size.toLong(), played.toSet().size.toLong())
        assertEquals((0 until size).toSet(), played.toSet())
    }

    @Test fun shuffleStepWrapDoesNotRepeatLastItem() {
        val random = java.util.Random(7)
        val size = 10
        val order = buildShuffleCycle(size, random = random)
        val current = order.last()
        val step = shuffleStep(order, order.lastIndex, current, size, 0, random, forward = true)
        assertNotEquals("wrap must not start with the item just played", current, step.next)
    }

    @Test fun shuffleStepPrevNeverRepeatsUntilAllPlayed() {
        val random = java.util.Random(99)
        val size = 15
        var order = buildShuffleCycle(size, random = random)
        var pos = order.lastIndex
        var current = order[pos]
        var count = 0
        val played = mutableListOf(current)
        repeat(size - 1) {
            val step = shuffleStep(order, pos, current, size, count, random, forward = false)
            order = step.order; pos = step.pos; count = step.count
            played += step.next
            assertNotEquals("prev must differ from current", current, step.next)
            current = step.next
        }
        assertEquals(size.toLong(), played.toSet().size.toLong())
        assertEquals((0 until size).toSet(), played.toSet())
    }

    // Regression: a manual jump (current changes but pos still points at the old
    // item, as when queueSetCurrent no longer realigns) must NOT re-traverse the
    // stale cycle and replay its tail. It must rebuild a fresh cycle avoiding current.
    @Test fun shuffleStepJumpRebuildsFreshCycleNoTailReplay() {
        val random = java.util.Random(77)
        val size = 8
        val order = buildShuffleCycle(size, random = random)
        val stalePos = 2 // pos points at order[2], but current jumps to order[5]
        val current = order[5]
        val step = shuffleStep(order, stalePos, current, size, 0, random, forward = true)
        assertNotEquals("jump must rebuild, not continue stale cycle", order, step.order)
        assertNotEquals("next must differ from jumped-to current", current, step.next)
        assertEquals(size, step.order.toSet().size)
        assertEquals((0 until size).toSet(), step.order.toSet())
    }

    @Test fun shuffleStepFullLoopRebuildsAfterSizeSteps() {
        val random = java.util.Random(21)
        val size = 6
        var order = buildShuffleCycle(size, random = random)
        var pos = 0
        var current = order[pos]
        var count = 0
        var rebuilt = false
        repeat(size + 1) {
            val step = shuffleStep(order, pos, current, size, count, random, forward = true)
            if (step.order !== order) rebuilt = true
            order = step.order; pos = step.pos; count = step.count
            current = step.next
        }
        assertTrue("should rebuild after a full loop", rebuilt)
    }

    @Test fun buildShuffleCycleIsPermutationAndAvoidsEnds() {
        val random = java.util.Random(5)
        val size = 8
        val cycle = buildShuffleCycle(size, avoidFirst = 3, avoidLast = 5, random = random)
        assertEquals(size, cycle.toSet().size)
        assertEquals((0 until size).toSet(), cycle.toSet())
        assertNotEquals(3, cycle.first())
        assertNotEquals(5, cycle.last())
    }

    @Test fun shuffleSingleItemAlwaysItself() {
        val random = java.util.Random(1)
        val step = shuffleStep(listOf(0), 0, 0, 1, 0, random, forward = true)
        assertEquals(0, step.next)
        val pStep = shuffleStep(listOf(0), 0, 0, 1, 0, random, forward = false)
        assertEquals(0, pStep.next)
    }

    @Test fun shuffleStepUnknownCurrentRebuilds() {
        val random = java.util.Random(3)
        val size = 6
        val step = shuffleStep(listOf(0, 1, 2), 0, 99, size, 0, random, forward = true)
        assertEquals(size, step.order.size)
        assertTrue("next must be valid index", step.next in 0 until size)
    }

    @Test fun shuffleCycleSteppingIsCheapPerItem() {
        val random = java.util.Random(11)
        val size = 1000
        var order = buildShuffleCycle(size, random = random)
        var pos = 0
        var current = order[pos]
        var count = 0
        var wraps = 0
        repeat(size - 1) {
            val step = shuffleStep(order, pos, current, size, count, random, forward = true)
            if (step.order !== order) wraps++
            order = step.order; pos = step.pos; count = step.count
            current = step.next
        }
        assertEquals(0L, wraps.toLong())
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
        assertEquals(RowTapAction.RESTART_TRACK, rowTapAction(rowPlaybackFor(entry.videoUrl, idleState)))

        val playing = PlaybackUiState(isPlaying = true, videoUrl = url)
        assertEquals(RowTapAction.PAUSE_CURRENT, rowTapAction(rowPlaybackFor(entry.videoUrl, playing)))

        val loading = PlaybackUiState(isLoading = true, videoUrl = url)
        assertEquals(RowTapAction.PAUSE_CURRENT, rowTapAction(rowPlaybackFor(entry.videoUrl, loading)))

        val other = PlaybackUiState(isPlaying = true, videoUrl = "https://example/a")
        assertEquals(RowPlayback.IDLE, rowPlaybackFor(entry.videoUrl, other))
    }
}