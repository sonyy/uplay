package com.example.uplay.download

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressViewTest {

    private fun mp3Task(
        state: DownloadState = DownloadState.CONVERTING,
        bytes: Long = 4_000_000L,
        total: Long = 4_000_000L,
        convertPct: Int = -1,
        message: String = ""
    ) = DownloadTask(
        id = "t1",
        videoPageUrl = "https://www.youtube.com/watch?v=abc",
        title = "Lagu",
        uploader = "Artist",
        kind = DownloadKind.AUDIO_MP3,
        label = "128k",
        mimeType = "audio/mpeg",
        formatSuffix = "mp3",
        targetName = "Lagu.mp3",
        state = state,
        bytesDownloaded = bytes,
        totalBytes = total,
        convertPercent = convertPct,
        message = message
    )

    @Test
    fun `converting shows determinate bar with convert percent even when download is 100 percent`() {
        val v = progressViewFor(mp3Task(convertPct = 42, message = "Mengonversi ke MP3... 42%"))
        assertTrue(v.barVisible)
        assertFalse("convert progress bar must not be indeterminate when percent known", v.indeterminate)
        assertEquals(42, v.percent)
        assertTrue("expected text to mention 42% and converting, got '${v.text}'", v.text.contains("42%") && v.text.contains("Mengonversi"))
    }

    @Test
    fun `converting without known percent falls back to indeterminate`() {
        val v = progressViewFor(mp3Task(convertPct = -1))
        assertTrue(v.barVisible)
        assertTrue(v.indeterminate)
        assertTrue(v.text.contains("Mengonversi"))
    }

    @Test
    fun `downloading shows download percent on determinate bar`() {
        val v = progressViewFor(mp3Task(state = DownloadState.DOWNLOADING, bytes = 25L, total = 100L))
        assertTrue(v.barVisible)
        assertFalse(v.indeterminate)
        assertEquals(25, v.percent)
        assertTrue(v.text.contains("25%"))
    }

    @Test
    fun `completed hides progress bar`() {
        val v = progressViewFor(mp3Task(state = DownloadState.COMPLETED, message = "Selesai: /sdcard/x.mp3"))
        assertFalse(v.barVisible)
        assertFalse(v.indeterminate)
        assertEquals("Selesai", v.text)
    }

    @Test
    fun `shouldRebindProgress detects convertPercent change`() {
        val a = mp3Task(convertPct = 10)
        val b = a.copy(convertPercent = 11)
        assertTrue(shouldRebindProgress(a, b))
        assertFalse(shouldRebindProgress(a, a.copy()))
    }

    @Test
    fun `convertPercent survives JSON round trip and defaults to -1 for legacy tasks`() {
        val t = mp3Task(convertPct = 37)
        val restored = DownloadTask.fromJson(JSONObject(t.toJson().toString()))
        assertEquals(37, restored.convertPercent)

        val legacyJson = t.toJson().apply { remove("convertPercent") }
        assertEquals(-1, DownloadTask.fromJson(legacyJson).convertPercent)
    }

    @Test
    fun `estimateConvertPercent uses duration when known and bitrate estimate when missing`() {
        assertEquals(25, estimateConvertPercent(2_500_000L, 10_000_000L, 128_000, 1_600_000L))
        assertEquals(25, estimateConvertPercent(25_000_000L, -1L, 128_000, 1_600_000L))
        assertNull(estimateConvertPercent(25_000_000L, -1L, 0, 0L))
        assertNotNull(estimateConvertPercent(0L, 10_000_000L, 128_000, 1_600_000L))
    }
}
