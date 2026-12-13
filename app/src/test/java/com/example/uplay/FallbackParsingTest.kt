package com.example.uplay

import com.example.uplay.extractor.parseInvidiousSubtitles
import com.example.uplay.extractor.parsePipedSubtitles
import com.example.uplay.extractor.parsePipedVideos
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackParsingTest {

    @Test
    fun pipedSubtitles_carryNameCodeAndMime() {
        val root = JSONObject(
            """
            {"subtitles":[
              {"url":"https://example.invalid/timedtext?id=dQw4w9WgXcQ&lang=en&fmt=ttml","mimeType":"application/ttml+xml","name":"English","code":"en"},
              {"url":"https://example.invalid/timedtext?id=dQw4w9WgXcQ&lang=id&fmt=vtt","mimeType":"text/vtt","name":"Indonesian","code":"id"}
            ]}
            """.trimIndent()
        )
        val subs = parsePipedSubtitles(root)
        assertEquals(2, subs.size)
        assertEquals("English", subs[0].label)
        assertEquals("en", subs[0].languageCode)
        assertEquals("application/ttml+xml", subs[0].mimeType)
        assertEquals("text/vtt", subs[1].mimeType)
    }

    @Test
    fun invidiousCaptions_absolutizeRelativeUrls() {
        val root = JSONObject(
            """
            {"captions":[
              {"label":"English","languageCode":"en","url":"/api/v1/captions/xyz?lang=en"}
            ]}
            """.trimIndent()
        )
        val subs = parseInvidiousSubtitles(root, "https://inv.example.org")
        assertEquals(1, subs.size)
        assertEquals("English", subs[0].label)
        assertEquals("en", subs[0].languageCode)
        assertTrue(subs[0].url.startsWith("https://inv.example.org/api/v1/captions/"))
    }

    @Test
    fun pipedVideos_heightRecoveredFromQualityLabel_whenHeightZero() {
        val root = JSONObject(
            """
            {"videoStreams":[
              {"url":"https://example.invalid/v360.mp4","format":"MP4","quality":"360p","mimeType":"video/mp4","height":0,"width":640,"videoOnly":false},
              {"url":"https://example.invalid/v720.webm","format":"WEBM","quality":"720p","mimeType":"video/webm","height":720,"width":1280,"videoOnly":true}
            ]}
            """.trimIndent()
        )
        // parsePipedVideos returns the full list in both slots; the quality ladder
        // dedupes by height and ranks formats. What matters here: no entry is dropped
        // just because the API sent height=0.
        val (progressive, videoOnly) = parsePipedVideos(root)
        assertEquals(2, progressive.size)
        assertEquals(setOf(360, 720), progressive.map { it.height }.toSet())
        assertEquals(2, videoOnly.size)
    }

    @Test
    fun pipedVideos_skipsEntriesWithoutUsableHeight() {
        val root = JSONObject(
            """
            {"videoStreams":[
              {"url":"https://example.invalid/lbry.mp4","format":"MP4","quality":"LBRY","mimeType":"video/mp4","height":0,"width":0,"videoOnly":false}
            ]}
            """.trimIndent()
        )
        val (progressive, videoOnly) = parsePipedVideos(root)
        assertTrue(progressive.isEmpty())
        assertTrue(videoOnly.isEmpty())
    }
}
