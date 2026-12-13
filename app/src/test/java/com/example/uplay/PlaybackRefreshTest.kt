package com.example.uplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRefreshTest {

    private val playing = PlaybackFlags(isPlaying = true, isLoading = false, isPaused = false)
    private val paused = PlaybackFlags(isPlaying = false, isLoading = false, isPaused = true)

    @Test fun pauseForcesRefreshEvenWhenUrlAndPositionsMatch() {
        assertTrue(
            playbackRowsNeedRefresh(
                prevUrl = "u://a", nextUrl = "u://a",
                prevFlags = playing, nextFlags = paused,
                positionsChanged = false
            )
        )
    }

    @Test fun unchangedStateSkipsRefresh() {
        assertFalse(
            playbackRowsNeedRefresh(
                prevUrl = "u://a", nextUrl = "u://a",
                prevFlags = playing, nextFlags = playing,
                positionsChanged = false
            )
        )
    }

    @Test fun urlOrPositionChangeStillRefreshes() {
        assertTrue(
            playbackRowsNeedRefresh(null, "u://a", null, playing, false)
        )
        assertTrue(
            playbackRowsNeedRefresh("u://a", "u://a", playing, playing, true)
        )
    }
}
