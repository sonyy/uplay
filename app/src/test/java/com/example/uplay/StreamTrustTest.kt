package com.example.uplay

import com.example.uplay.extractor.isCachedStreamPlayable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamTrustTest {

    // #26 device evidence 2026-12-11: replaying a previously played item fails
    // "Malformed URL" (17:31-17:39, then 18:44) while valid signed URLs play.
    // The cache gate must treat anything that is not a well-formed http(s) URL
    // (or an expired signed URL) as untrusted — never hand it to the player.

    private val now = 1_700_000_000L

    @Test
    fun cachedMalformedUrl_isNotPlayable() {
        assertEquals(false, isCachedStreamPlayable("not a url", nowSec = now))
        assertEquals(false, isCachedStreamPlayable("", nowSec = now))
        assertEquals(false, isCachedStreamPlayable("ftp://example.invalid/x", nowSec = now))
        assertEquals(false, isCachedStreamPlayable("/relative/path.m4a", nowSec = now))
    }

    @Test
    fun cachedExpiredSignedUrl_isNotPlayable() {
        assertEquals(false, isCachedStreamPlayable("https://example.invalid/v?expire=1699990000", nowSec = now))
    }

    @Test
    fun cachedValidSignedUrl_isPlayable() {
        assertTrue(isCachedStreamPlayable("https://example.invalid/v?expire=1700007200", nowSec = now))
    }

    @Test
    fun cachedHttpUrlWithoutExpire_isNotPlayable() {
        // Fail-closed (same rule as isSignedStreamExpired): a signed CDN URL with
        // no expire param cannot be trusted on replay.
        assertEquals(false, isCachedStreamPlayable("https://r1---sn.googlevideo.com/videoplayback?itag=251", nowSec = now))
    }
}
