package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun segmentFragmentsAreNeverTreatedAsCompleteCachedAudio() {
        val dir = temp.newFolder("audio_cache")
        File(dir, AudioCache.fileName(videoUrl, "m4a") + ".seg0").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, AudioCache.fileName(videoUrl, "webm") + ".seg0").writeBytes(byteArrayOf(4, 5, 6))
        File(dir, AudioCache.fileName(videoUrl, "m4a") + ".m4a.seg1").writeBytes(byteArrayOf(7))

        assertNull(AudioCache.findCachedInDir(dir, videoUrl, "m4a"))
    }

    @Test
    fun completeOtherFormatWinsOverNewerSegmentFragment() {
        val dir = temp.newFolder("audio_cache")
        val m4a = File(dir, AudioCache.fileName(videoUrl, "m4a")).apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(1_000_000L)
        }
        File(dir, AudioCache.fileName(videoUrl, "m4a") + ".seg0").apply {
            writeBytes(byteArrayOf(9, 9, 9))
            setLastModified(2_000_000L)
        }

        val found = AudioCache.findCachedInDir(dir, videoUrl, "webm")

        assertEquals(m4a.absolutePath, found?.absolutePath)
    }

    @Test
    fun isCompleteAudioFileRejectsSegmentsPartFilesAndEmptyFiles() {
        val dir = temp.newFolder("audio_cache")
        val m4a = File(dir, AudioCache.fileName(videoUrl, "m4a")).apply { writeBytes(byteArrayOf(1)) }
        val webm = File(dir, AudioCache.fileName(videoUrl, "webm")).apply { writeBytes(byteArrayOf(1)) }
        val seg = File(dir, AudioCache.fileName(videoUrl, "m4a") + ".seg0").apply { writeBytes(byteArrayOf(1)) }
        val part = File(dir, AudioCache.fileName(videoUrl, "m4a") + ".part.99").apply { writeBytes(byteArrayOf(1)) }
        val empty = File(dir, AudioCache.fileName(videoUrl, "opus")).apply { writeBytes(ByteArray(0)) }

        assertTrue(AudioCache.isCompleteAudioFile(m4a))
        assertTrue(AudioCache.isCompleteAudioFile(webm))
        assertFalse(AudioCache.isCompleteAudioFile(seg))
        assertFalse(AudioCache.isCompleteAudioFile(part))
        assertFalse(AudioCache.isCompleteAudioFile(empty))
    }

    @Test
    fun segmentBaseNameIsIsolatedPerContainerFormat() {
        assertEquals(AudioCache.fileName(videoUrl, "m4a"), AudioCache.segmentBaseName(videoUrl, "m4a"))
        assertNotEquals(
            AudioCache.segmentBaseName(videoUrl, "m4a"),
            AudioCache.segmentBaseName(videoUrl, "webm")
        )
    }
}
