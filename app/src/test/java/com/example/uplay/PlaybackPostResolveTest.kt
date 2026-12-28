package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackPostResolveTest {

    @Test
    fun supersededPlayback_withResolvedStream_stillCachesInBackgroundWithoutPlaying() {
        val plan = postResolvePlaybackPlan(streamUrl = "https://cdn.example/audio1.m4a", isCurrentGeneration = false)
        assertEquals(
            PostResolvePlan(cacheInBackground = true, playStreamNow = false, downloadThenPlay = false),
            plan
        )
    }

    @Test
    fun supersededPlayback_withoutStream_stillCachesInBackgroundWithoutForegroundWait() {
        val plan = postResolvePlaybackPlan(streamUrl = null, isCurrentGeneration = false)
        assertEquals(
            PostResolvePlan(cacheInBackground = true, playStreamNow = false, downloadThenPlay = false),
            plan
        )
    }

    @Test
    fun currentPlayback_withResolvedStream_cachesAndStreamsImmediately() {
        val plan = postResolvePlaybackPlan(streamUrl = "https://cdn.example/audio1.m4a", isCurrentGeneration = true)
        assertEquals(
            PostResolvePlan(cacheInBackground = true, playStreamNow = true, downloadThenPlay = false),
            plan
        )
    }

    @Test
    fun currentPlayback_withoutStream_downloadsForegroundThenPlays() {
        val plan = postResolvePlaybackPlan(streamUrl = "  ", isCurrentGeneration = true)
        assertEquals(
            PostResolvePlan(cacheInBackground = false, playStreamNow = false, downloadThenPlay = true),
            plan
        )
    }
}
