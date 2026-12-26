package com.example.uplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSavePrefetchTest {
    @Test
    fun optInOffNeverCopiesPrefetchToDownloads() {
        assertFalse(AudioPrefetcher.shouldCopyPrefetchToDownloads(false, AudioDownloadDestination.SETTINGS_LOCATION))
        assertFalse(AudioPrefetcher.shouldCopyPrefetchToDownloads(false, AudioDownloadDestination.PLAYLIST_FOLDER))
    }

    @Test
    fun optInOnCopiesOnlySettingsLocationPrefetch() {
        assertTrue(AudioPrefetcher.shouldCopyPrefetchToDownloads(true, AudioDownloadDestination.SETTINGS_LOCATION))
        assertFalse(AudioPrefetcher.shouldCopyPrefetchToDownloads(true, AudioDownloadDestination.PLAYLIST_FOLDER))
    }
}
