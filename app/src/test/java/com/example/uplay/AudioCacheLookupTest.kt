package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AudioCacheLookupTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val videoUrl = "https://www.youtube.com/watch?v=cache-lookup-test"

    @Test
    fun cachedFileIsFoundWhenEntryFormatSuffixChanges() {
        val dir = temp.newFolder("audio_cache")
        val webm = File(dir, AudioCache.fileName(videoUrl, "webm")).apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }

        val found = AudioCache.findCachedInDir(dir, videoUrl, "m4a")

        assertEquals(webm.absolutePath, found?.absolutePath)
    }

    @Test
    fun exactFormatIsPreferredOverOtherCachedFormats() {
        val dir = temp.newFolder("audio_cache")
        val m4a = File(dir, AudioCache.fileName(videoUrl, "m4a")).apply {
            writeBytes(byteArrayOf(4, 5, 6))
        }
        File(dir, AudioCache.fileName(videoUrl, "webm")).writeBytes(byteArrayOf(1, 2, 3))

        val found = AudioCache.findCachedInDir(dir, videoUrl, "m4a")

        assertEquals(m4a.absolutePath, found?.absolutePath)
    }

    @Test
    fun partialAndEmptyCacheFilesAreIgnored() {
        val dir = temp.newFolder("audio_cache")
        File(dir, AudioCache.fileName(videoUrl, "m4a") + ".part.123").writeBytes(byteArrayOf(1))
        File(dir, AudioCache.fileName(videoUrl, "webm")).writeBytes(ByteArray(0))

        assertNull(AudioCache.findCachedInDir(dir, videoUrl, "m4a"))
    }
}
