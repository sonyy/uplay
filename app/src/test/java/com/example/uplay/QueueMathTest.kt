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
}
