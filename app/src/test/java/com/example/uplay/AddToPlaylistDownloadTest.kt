package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class AddToPlaylistDownloadTest {
    @Test
    fun folderLinkedPlaylistDownloadsIntoItsOwnFolder() {
        val p = NamedPlaylist("1", "Folder", emptyList(), sourceUri = "content://tree/primary%3AMusic%2FPlaylists")
        assertEquals(AudioDownloadDestination.PLAYLIST_FOLDER, audioDownloadDestination(p))
    }

    @Test
    fun plainPlaylistFallsBackToSettingsLocation() {
        val p = NamedPlaylist("2", "Plain", emptyList())
        assertEquals(AudioDownloadDestination.SETTINGS_LOCATION, audioDownloadDestination(p))
    }

    @Test
    fun blankSourceUriFallsBackToSettingsLocation() {
        val p = NamedPlaylist("3", "Blank", emptyList(), sourceUri = "   ")
        assertEquals(AudioDownloadDestination.SETTINGS_LOCATION, audioDownloadDestination(p))
    }

    @Test
    fun folderLinkedByDocIdOnlyStillUsesPlaylistFolder() {
        val p = NamedPlaylist("4", "Linked", emptyList(), sourceUri = "content://tree/x", sourceDocId = "primary:Music")
        assertEquals(AudioDownloadDestination.PLAYLIST_FOLDER, audioDownloadDestination(p))
    }
}
