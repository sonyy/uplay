package com.example.uplay

import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.pickCompanionAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickCompanionAudioTest {

    private fun audio(fmt: String, mime: String, bitrate: Int, trackType: String? = null, locale: String? = null) =
        AudioOption(
            label = "$bitrate $fmt",
            url = "https://example.invalid/$fmt/$bitrate",
            formatSuffix = fmt,
            mimeType = mime,
            bitrate = bitrate,
            codec = null,
            locale = locale,
            trackType = trackType
        )

    @Test
    fun mp4Video_picksOriginalM4a_overWebmDub() {
        val audios = listOf(
            audio("webm", "audio/webm", 160, trackType = "DUBBED"),
            audio("m4a", "audio/mp4", 128, trackType = "ORIGINAL"),
            audio("webm", "audio/webm", 96)
        )
        assertEquals(128, pickCompanionAudio(audios, "mp4")?.bitrate)
    }

    @Test
    fun mp4Video_onlyWebmAudio_returnsNull() {
        val audios = listOf(audio("webm", "audio/webm", 160))
        assertNull(pickCompanionAudio(audios, "mp4"))
    }

    @Test
    fun webmVideo_picksWebm() {
        val audios = listOf(
            audio("m4a", "audio/mp4", 256, trackType = "ORIGINAL"),
            audio("webm", "audio/webm", 128)
        )
        val pick = pickCompanionAudio(audios, "webm")
        assertEquals("webm", pick?.formatSuffix)
        assertEquals(128, pick?.bitrate)
    }

    @Test
    fun emptyAudios_returnsNull() {
        assertNull(pickCompanionAudio(emptyList(), "mp4"))
        assertNull(pickCompanionAudio(emptyList(), "webm"))
    }

    @Test
    fun mp4Video_prefersHighestOriginalM4a() {
        val audios = listOf(
            audio("m4a", "audio/mp4", 96, trackType = "ORIGINAL"),
            audio("m4a", "audio/mp4", 192, trackType = "ORIGINAL"),
            audio("webm", "audio/webm", 320, trackType = "DUBBED")
        )
        assertEquals(192, pickCompanionAudio(audios, "mp4")?.bitrate)
    }
}
