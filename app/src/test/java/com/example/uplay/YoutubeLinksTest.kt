package com.example.uplay

import com.example.uplay.extractor.YoutubeLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YoutubeLinksTest {
    @Test
    fun `parses watch url with extra params`() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            YoutubeLinks.watchUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")
        )
    }

    @Test
    fun `parses short and shorts urls`() {
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", YoutubeLinks.watchUrl("https://youtu.be/dQw4w9WgXcQ?si=x"))
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", YoutubeLinks.watchUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
    }

    @Test
    fun `plain text stays a text query`() {
        assertNull(YoutubeLinks.watchUrl("lofi hip hop"))
        assertNull(YoutubeLinks.watchUrl("https://example.com/watch?v=dQw4w9WgXcQ"))
    }
}
