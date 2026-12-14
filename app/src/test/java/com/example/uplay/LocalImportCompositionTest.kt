package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalImportCompositionTest {
    private fun e(url: String) = PlaylistEntry(url, url.substringAfterLast('/'), "x")

    @Test fun directChildrenPartitionWithoutLeakage() {
        val rootFiles = listOf(e("root/a.mp3"), e("root/b.mp4"))
        val rockFiles = listOf(e("root/rock/c.mp3"), e("root/rock/d.mp3"))
        val jazzFiles = listOf(e("root/jazz/e.mp3"))
        val groups = partitionDirectChildren(rootFiles, listOf(rockFiles, jazzFiles))

        assertEquals(rootFiles.map { it.videoUrl }, groups.parent.map { it.videoUrl })
        assertEquals(rockFiles.map { it.videoUrl }, groups.children[0].map { it.videoUrl })
        assertEquals(jazzFiles.map { it.videoUrl }, groups.children[1].map { it.videoUrl })
        assertTrue(groups.parent.none { it.videoUrl.contains("/rock/") || it.videoUrl.contains("/jazz/") })
        assertTrue(groups.children.flatten().none { it.videoUrl.startsWith("root/a") })
    }

    // Browse-folder dialog: spec validation, duplicates, empty-folder refusal.
    @Test fun buildSpecPrefersRequestedNameThenDisplayName() {
        val ok = FolderBrowseSupport.buildSpec(
            sourceUri = "content://tree/primary%3AMusic",
            displayName = "Music",
            requestedName = "  Favorit  ",
            entryCount = 3
        )
        assertEquals(
            FolderLinkResult.Ok(
                FolderLinkedPlaylistSpec(
                    "Favorit",
                    "content://tree/primary%3AMusic",
                    null
                )
            ),
            ok
        )

        val fromDisplay = FolderBrowseSupport.buildSpec(
            sourceUri = "content://tree/primary%3AMusic",
            displayName = "Music",
            entryCount = 1
        )
        assertEquals("Music", (fromDisplay as FolderLinkResult.Ok).spec.name)
        assertTrue((fromDisplay).spec.isRoot)
    }

    @Test fun buildSpecRejectsBlankDuplicateAndEmpty() {
        assertEquals(
            FolderLinkError.BLANK_SOURCE_URI,
            (FolderBrowseSupport.buildSpec(sourceUri = "  ") as FolderLinkResult.Err).error
        )
        assertEquals(
            FolderLinkError.DUPLICATE_TARGET,
            (
                FolderBrowseSupport.buildSpec(
                    sourceUri = "content://tree/x",
                    entryCount = 5,
                    existingLinks = setOf(FolderBrowseSupport.linkKey("content://tree/x", null))
                ) as FolderLinkResult.Err
            ).error
        )
        assertEquals(
            FolderLinkError.EMPTY_FOLDER,
            (
                FolderBrowseSupport.buildSpec(
                    sourceUri = "content://tree/x",
                    entryCount = 0
                ) as FolderLinkResult.Err
            ).error
        )
    }

    @Test fun subfolderLinkKeysAreDistinctFromRoot() {
        val rootKey = FolderBrowseSupport.linkKey("content://tree/x", null)
        val subKey = FolderBrowseSupport.linkKey("content://tree/x", "primary:Music/Rock")

        assertEquals("content://tree/x|", rootKey)
        assertEquals("content://tree/x|primary:Music/Rock", subKey)

        val playlists = listOf(
            NamedPlaylist(
                id = "p1", name = "Music",
                entries = listOf(e("content://tree/a.mp3")),
                sourceUri = "content://tree/x",
                sourceDocId = null
            ),
            NamedPlaylist(
                id = "p2", name = "Rock",
                entries = listOf(e("content://tree/b.mp3")),
                sourceUri = "content://tree/x",
                sourceDocId = "primary:Music/Rock"
            ),
            NamedPlaylist(
                id = "p3", name = "Plain",
                entries = listOf(e("content://tree/c.mp3"))
            )
        )
        assertEquals(setOf(rootKey, subKey), FolderBrowseSupport.existingLinkKeys(playlists))
        assertEquals(
            "p2",
            FolderBrowseSupport.findDuplicate(
                playlists, "content://tree/x", "primary:Music/Rock"
            )?.id
        )
        assertEquals(
            null,
            FolderBrowseSupport.findDuplicate(
                playlists, "content://tree/x", "primary:Music/Jazz"
            )
        )
    }

    @Test fun pickedFolderHintCoversEmptyAndCounts() {
        assertEquals("Folder terpilih: Rock", FolderBrowseSupport.pickedFolderHint("Rock", null))
        assertEquals(
            "Folder kosong: Rock — tidak ada file audio/video",
            FolderBrowseSupport.pickedFolderHint("Rock", 0)
        )
        assertEquals("Folder terpilih: Rock · 1 file", FolderBrowseSupport.pickedFolderHint("Rock", 1))
        assertEquals("Folder terpilih: Rock · 12 file", FolderBrowseSupport.pickedFolderHint("Rock", 12))
        assertEquals("Folder terpilih: Folder", FolderBrowseSupport.pickedFolderHint(" ", null))
    }

    @Test fun isLocalFolderUrlMatchesSyncClassification() {
        assertTrue(isLocalFolderUrl("content://media/a.mp3"))
        assertTrue(isLocalFolderUrl("file:///storage/a.mp3"))
        assertEquals(false, isLocalFolderUrl("https://www.youtube.com/watch?v=x"))
        assertEquals(false, isLocalFolderUrl("u://a"))
    }
}
