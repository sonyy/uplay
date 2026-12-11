package com.example.uplay

import com.example.uplay.extractor.isSignedStreamExpired
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResolutionTest {

    // Device evidence 2026-12-11: video plays fail HTTP 403 while downloads (UA124) work.
    // These tests pin the two playback-specific divergences: cached signed URLs without an
    // "expire" param were trusted forever, and playback presented an older UA than download.

    @Test
    fun signedUrlWithoutExpireParam_isTreatedExpired() {
        assertTrue(isSignedStreamExpired("https://r1---sn.googlevideo.com/videoplayback?itag=251", nowSec = 1_700_000_000L))
    }

    @Test
    fun signedUrlWithFutureExpire_isNotExpired() {
        assertEquals(false, isSignedStreamExpired("https://example.invalid/v?expire=1700007200", nowSec = 1_700_000_000L))
    }

    @Test
    fun signedUrlPastExpire_isExpired() {
        assertTrue(isSignedStreamExpired("https://example.invalid/v?expire=1699990000", nowSec = 1_700_000_000L))
    }

    @Test
    fun playbackUserAgent_matchesWorkingDownloader() {
        assertTrue(
            "playback UA must present Android 14 / Chrome 124 like SegmentedDownloader",
            AudioCache.USER_AGENT.contains("Android 14") && AudioCache.USER_AGENT.contains("Chrome/124")
        )
    }
}
