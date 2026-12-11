package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class WebmOnlyTest {

    private fun offered(suffix: String) = com.example.uplay.extractor.isOfferedVideoFormat(suffix)

    @Test
    fun webm_isOffered() {
        assertEquals(true, offered("webm"))
        assertEquals(true, offered("WEBM"))
    }

    @Test
    fun mp4_family_isNotOffered() {
        assertEquals(false, offered("mp4"))
        assertEquals(false, offered("m4v"))
        assertEquals(false, offered("mov"))
        assertEquals(false, offered(""))
    }
}
