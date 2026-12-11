package com.example.uplay

import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.pickMuxableCompanionAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MuxCompatibilityTest {

    private fun audio(fmt: String, mime: String, bitrate: Int, codec: String? = null, trackType: String? = null) =
        AudioOption(
            label = "$bitrate $fmt",
            url = "https://example.invalid/$fmt/$bitrate",
            formatSuffix = fmt,
            mimeType = mime,
            bitrate = bitrate,
            codec = codec,
            locale = null,
            trackType = trackType
        )

    // Device symptom: MP4 downloads converted but the file errors / will not play.
    // Stream-copy into MPEG-4 only works for AAC audio (audio/mp4); Opus-in-MP4
    // or other codecs must never be selected as the companion for MP4 video.

    @Test
    fun mp4Video_picksAacM4a_notOpusMp4() {
        val audios = listOf(
            audio("m4a", "audio/mp4", 192, codec = "opus"),
            audio("m4a", "audio/mp4", 128, codec = "mp4a.40.2")
        )
        assertEquals(128, pickMuxableCompanionAudio(audios, "mp4")?.bitrate)
    }

    @Test
    fun mp4Video_onlyOpusAudio_returnsNull() {
        val audios = listOf(audio("m4a", "audio/mp4", 192, codec = "opus"))
        assertNull(pickMuxableCompanionAudio(audios, "mp4"))
    }

    @Test
    fun mp4Video_webmAudio_returnsNull() {
        val audios = listOf(audio("webm", "audio/webm", 160, codec = "opus"))
        assertNull(pickMuxableCompanionAudio(audios, "mp4"))
    }

    @Test
    fun webmVideo_picksOpusWebm() {
        val audios = listOf(
            audio("m4a", "audio/mp4", 256, codec = "mp4a.40.2"),
            audio("webm", "audio/webm", 128, codec = "opus")
        )
        assertEquals(128, pickMuxableCompanionAudio(audios, "webm")?.bitrate)
    }

    @Test
    fun webmVideo_aacWebm_returnsNull() {
        // AAC inside WebM is not a valid stream-copy target either.
        val audios = listOf(audio("webm", "audio/webm", 128, codec = "mp4a.40.2"))
        assertNull(pickMuxableCompanionAudio(audios, "webm"))
    }
}
