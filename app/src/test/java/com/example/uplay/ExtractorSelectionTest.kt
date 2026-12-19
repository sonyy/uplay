package com.example.uplay

import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.buildAudioLabel
import com.example.uplay.extractor.preferOriginalLanguage
import com.example.uplay.extractor.preferredOriginalIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.stream.AudioTrackType
import java.util.Locale

class ExtractorSelectionTest {

    private fun audio(bitrate: Int, trackType: String? = null, locale: String? = null, fmt: String = "m4a") =
        AudioOption(
            label = "$bitrate $fmt",
            url = "https://example.invalid/$fmt/$bitrate",
            formatSuffix = fmt,
            mimeType = if (fmt == "webm") "audio/webm" else "audio/mp4",
            bitrate = bitrate,
            codec = null,
            locale = locale,
            trackType = trackType
        )

    // 1.8: original-language preference (dub root-cause fix)
    @Test
    fun prefer_picksHighestOriginal_overHigherDub() {
        val audios = listOf(
            audio(320, trackType = "DUBBED"),
            audio(128, trackType = "ORIGINAL"),
            audio(96, trackType = "ORIGINAL")
        )
        assertEquals(128, preferOriginalLanguage(audios)?.bitrate)
    }

    @Test
    fun prefer_picksHighestUnclassified_overDubWhenNoOriginal() {
        val audios = listOf(
            audio(320, trackType = "DUBBED"),
            audio(160, trackType = null),
            audio(96, trackType = null)
        )
        assertEquals(160, preferOriginalLanguage(audios)?.bitrate)
    }

    @Test
    fun prefer_empty_returnsNull() {
        assertNull(preferOriginalLanguage(emptyList()))
    }

    // 5.1: sheet auto-selects the same track
    @Test
    fun preferredIndex_pointsAtOriginalTrack() {
        val audios = listOf(
            audio(320, trackType = "DUBBED"),
            audio(128, trackType = "ORIGINAL"),
            audio(96, trackType = null)
        )
        assertEquals(1, preferredOriginalIndex(audios))
    }

    @Test
    fun preferredIndex_empty_returnsMinusOne() {
        assertEquals(-1, preferredOriginalIndex(emptyList()))
    }

    // 5.8: labels must tag the track type so users can see dub vs original
    @Test
    fun label_tagsOriginalAndIncludesBitrate() {
        val label = buildAudioLabel(128, "M4A", null, Locale("id"), AudioTrackType.ORIGINAL, null)
        assertTrue(label.contains("128kbps"))
        assertTrue(label.contains("[Original]"))
        assertTrue(label.contains("Indonesian"))
    }

    @Test
    fun label_bareTrack_isBitratePlusFormatOnly() {
        assertEquals("96kbps", buildAudioLabel(96, null, null, null, null, null))
    }

    // 6.7/12.6: metered network must not auto-prefetch; explicit flows are not gated here
    @Test
    fun autoDownload_requiresEnabledAndUnmetered() {
        assertTrue(NetworkPolicy.shouldAutoDownload(prefetchEnabled = true, unmetered = true))
        assertEquals(false, NetworkPolicy.shouldAutoDownload(prefetchEnabled = true, unmetered = false))
        assertEquals(false, NetworkPolicy.shouldAutoDownload(prefetchEnabled = false, unmetered = true))
        assertEquals(false, NetworkPolicy.shouldAutoDownload(prefetchEnabled = false, unmetered = false))
    }

    // 7.3: notification transport toggles play/pause on the playing flag
    @Test
    fun transport_playing_showsPauseAction() {
        val actions = PlaybackNotificationActions.transport(playing = true, shuffleEnabled = false)
        assertEquals(5, actions.size)
        assertEquals(ExoPlaybackService.ACTION_PREV, actions[0].action)
        assertEquals(ExoPlaybackService.ACTION_PAUSE, actions[1].action)
        assertEquals(ExoPlaybackService.ACTION_NEXT, actions[2].action)
        assertEquals(ExoPlaybackService.ACTION_SHUFFLE, actions[3].action)
        assertEquals(ExoPlaybackService.ACTION_STOP, actions[4].action)
    }

    @Test
    fun transport_paused_showsResumeAction() {
        val actions = PlaybackNotificationActions.transport(playing = false, shuffleEnabled = false)
        assertEquals(5, actions.size)
        assertEquals(ExoPlaybackService.ACTION_RESUME, actions[1].action)
        assertEquals(ExoPlaybackService.ACTION_SHUFFLE, actions[3].action)
        assertEquals(ExoPlaybackService.ACTION_STOP, actions[4].action)
    }
}
