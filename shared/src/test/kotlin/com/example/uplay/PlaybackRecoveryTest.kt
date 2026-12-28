package com.example.uplay

import com.example.uplay.extractor.AudioOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {

    private val nowSec = 2_000_000_000L

    private fun audio(bitrate: Int, url: String, trackType: String? = "ORIGINAL") = AudioOption(
        label = "$bitrate",
        url = url,
        formatSuffix = "m4a",
        mimeType = "audio/mp4",
        bitrate = bitrate,
        codec = null,
        locale = "en",
        trackType = trackType
    )

    @Test
    fun streamFirstFailureWithNetworkRefreshesStream() {
        val decision = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = false,
                canUseNetwork = true,
                isRemoteEntry = true,
                localFallbackAvailable = false,
                freshRetryTried = false,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.REFRESH_STREAM, decision)
    }

    @Test
    fun streamFailureAfterFreshRetryFallsBackToLocalCacheBeforeSkipping() {
        val withCache = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = false,
                canUseNetwork = true,
                isRemoteEntry = true,
                localFallbackAvailable = true,
                freshRetryTried = true,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.PLAY_LOCAL_CACHE, withCache)

        val withoutCache = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = false,
                canUseNetwork = true,
                isRemoteEntry = true,
                localFallbackAvailable = false,
                freshRetryTried = true,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.SKIP_NEXT, withoutCache)
    }

    @Test
    fun exhaustedRetriesAlwaysSkipSoRecoveryCannotLoopForever() {
        val decision = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = false,
                canUseNetwork = true,
                isRemoteEntry = true,
                localFallbackAvailable = true,
                freshRetryTried = true,
                localFallbackTried = true
            )
        )
        assertEquals(PlaybackRecoveryAction.SKIP_NEXT, decision)
    }

    @Test
    fun offlineStreamFailureUsesLocalCacheWithoutAttemptingNetworkRefresh() {
        val decision = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = false,
                canUseNetwork = false,
                isRemoteEntry = true,
                localFallbackAvailable = true,
                freshRetryTried = false,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.PLAY_LOCAL_CACHE, decision)
    }

    @Test
    fun offlineStreamFailureWithoutLocalCacheSkipsWithoutRefreshing() {
        val decision = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = false,
                canUseNetwork = false,
                isRemoteEntry = true,
                localFallbackAvailable = false,
                freshRetryTried = false,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.SKIP_NEXT, decision)
    }

    @Test
    fun brokenLocalFileOnRemoteEntryFallsBackToNetworkStreamInsteadOfStopping() {
        val decision = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = true,
                canUseNetwork = true,
                isRemoteEntry = true,
                localFallbackAvailable = false,
                freshRetryTried = false,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.REFRESH_STREAM, decision)
    }

    @Test
    fun brokenLocalFileAfterRefreshTriedCanTryOtherCacheOnce() {
        val withOtherCache = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = true,
                canUseNetwork = true,
                isRemoteEntry = true,
                localFallbackAvailable = true,
                freshRetryTried = true,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.PLAY_LOCAL_CACHE, withOtherCache)

        val exhausted = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = true,
                canUseNetwork = true,
                isRemoteEntry = true,
                localFallbackAvailable = true,
                freshRetryTried = true,
                localFallbackTried = true
            )
        )
        assertEquals(PlaybackRecoveryAction.SKIP_NEXT, exhausted)
    }

    @Test
    fun brokenNonRemoteLocalFileNeverSentToNetworkExtractor() {
        val decision = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = true,
                canUseNetwork = true,
                isRemoteEntry = false,
                localFallbackAvailable = false,
                freshRetryTried = false,
                localFallbackTried = false
            )
        )
        assertEquals(PlaybackRecoveryAction.SKIP_NEXT, decision)
    }

    @Test
    fun causeChainTraversesNestedCausesAndTerminatesOnCycles() {
        assertEquals(emptyList<Throwable>(), causeChainOf(null))

        val inner = IllegalArgumentException("inner")
        val mid = java.io.IOException("mid", inner)
        val outer = RuntimeException("outer", mid)
        assertEquals(listOf(outer, mid, inner), causeChainOf(outer))

        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        val cyclic = causeChainOf(a)
        assertEquals(listOf(a, b), cyclic)
        assertEquals(cyclic.size, cyclic.toSet().size)
    }

    @Test
    fun freshStreamUrlMustBeHttpUnrejectedAndNotStaleGooglevideo() {
        val freshGooglevideo = "https://rr1.googlevideo.com/videoplayback?expire=${nowSec + 3600}&itag=140"
        assertTrue(isFreshStreamUrlUsable(freshGooglevideo, emptySet(), nowSec))
        assertFalse(isFreshStreamUrlUsable(freshGooglevideo, setOf(freshGooglevideo), nowSec))
        assertFalse(isFreshStreamUrlUsable(null, emptySet(), nowSec))
        assertFalse(isFreshStreamUrlUsable("", emptySet(), nowSec))
        assertFalse(isFreshStreamUrlUsable("ftp://example.com/a", emptySet(), nowSec))
        assertFalse(isFreshStreamUrlUsable("not a url", emptySet(), nowSec))

        val nearlyExpired = "https://rr1.googlevideo.com/videoplayback?expire=${nowSec + 60}&itag=140"
        assertFalse(isFreshStreamUrlUsable(nearlyExpired, emptySet(), nowSec))

        assertFalse(isFreshStreamUrlUsable("https://rr1.googlevideo.com/videoplayback?id=unsigned", emptySet(), nowSec))
        assertTrue(isFreshStreamUrlUsable("https://pipedproxy.example.net/videoplayback?id=proxy", emptySet(), nowSec))
        assertTrue(isFreshStreamUrlUsable("https://googlevideo.com.evil.example/videoplayback", emptySet(), nowSec))
    }

    @Test
    fun pickAudioExcludingAvoidsRejectedUrlsButStillPrefersOriginalLanguage() {
        val highUrl = "https://rr1.googlevideo.com/videoplayback?expire=${nowSec + 3600}&itag=140"
        val lowUrl = "https://rr1.googlevideo.com/videoplayback?expire=${nowSec + 3600}&itag=139"
        val dubUrl = "https://rr1.googlevideo.com/videoplayback?expire=${nowSec + 3600}&itag=141"
        val high = audio(128, highUrl, "ORIGINAL")
        val low = audio(96, lowUrl, "ORIGINAL")
        val dub = audio(320, dubUrl, "DUBBED")
        val audios = listOf(high, dub, low)

        assertEquals(highUrl, pickAudioOptionExcluding(audios, emptySet(), nowSec)?.url)
        assertEquals(lowUrl, pickAudioOptionExcluding(audios, setOf(highUrl), nowSec)?.url)
        assertNull(pickAudioOptionExcluding(audios, setOf(highUrl, lowUrl, dubUrl), nowSec))
    }
}
