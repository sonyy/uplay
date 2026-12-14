package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalImportNamingTest {
    private fun e(url: String) =
        PlaylistEntry(url, url.substringAfterLast('/').substringBeforeLast('.'), "Folder lokal")

    private fun folder(name: String, files: List<PlaylistEntry> = emptyList(), vararg children: MediaFolder) =
        MediaFolder(id = name, name = name, files = files, children = children.toList())

    @Test fun nestedFoldersGetParentChainNames() {
        val tree = folder(
            "Music",
            listOf(e("top.mp3")),
            folder("Rock", listOf(e("rock/b.mp3")), folder("Live", listOf(e("live/a.mp3")))),
            folder("Jazz", listOf(e("jazz/c.mp3")))
        )

        val plan = planFolderImport(tree)

        assertEquals(
            listOf("Music", "Jazz", "Rock", "Rock_Live"),
            plan.map { it.name }
        )
    }

    @Test fun playlistHoldsOnlyItsOwnDirectFiles() {
        val tree = folder(
            "Music",
            listOf(e("top.mp3")),
            folder("Rock", listOf(e("rock/b.mp3")), folder("Live", listOf(e("live/a.mp3"))))
        )

        val plan = planFolderImport(tree)
        val byName = plan.associateBy { it.name }

        assertEquals(listOf("top"), byName.getValue("Music").entries.map { it.title })
        assertEquals(listOf("b"), byName.getValue("Rock").entries.map { it.title })
        assertEquals(listOf("a"), byName.getValue("Rock_Live").entries.map { it.title })
    }

    @Test fun emptyIntermediateFolderKeepsItsNameInTheChain() {
        val tree = folder(
            "Music",
            listOf(e("top.mp3")),
            folder("Rock", emptyList(), folder("Live", listOf(e("live/a.mp3"))))
        )

        val plan = planFolderImport(tree)

        assertEquals(listOf("Music", "Rock_Live"), plan.map { it.name })
    }

    @Test fun foldersWithoutMediaCreateNoPlaylistButAreStillWalked() {
        val tree = folder(
            "Music",
            emptyList(),
            folder("Empty", emptyList()),
            folder("Deep", listOf(e("deep/a.mp3")))
        )

        val plan = planFolderImport(tree)

        assertEquals(listOf("Deep"), plan.map { it.name })
        assertTrue(plan.none { it.name == "Music" || it.name == "Empty" })
    }

    // #22 guard: a readable-but-empty rescan against local entries must not
    // replace them (truncated first page), while a non-empty rescan still
    // applies and network-only playlists still sync as before.
    @Test fun emptyRescanNeverWipesLocalEntries() {
        assertFalse(
            shouldApplyRescan(
                listOf("content://tree/a.mp3"),
                emptyList()
            )
        )
        assertFalse(
            shouldApplyRescan(
                listOf("file:///storage/Music/a.mp3"),
                emptyList()
            )
        )
    }

    @Test fun nonEmptyRescanStillAppliesAndNetworkStillSyncs() {
        assertTrue(
            shouldApplyRescan(
                listOf("content://tree/a.mp3"),
                listOf("content://tree/b.mp3")
            )
        )
        // Changed fresh against network-only entries: guard lets it through
        // (syncedEntries underneath preserves the network entries).
        assertTrue(
            shouldApplyRescan(
                listOf("https://www.youtube.com/watch?v=x"),
                listOf("https://www.youtube.com/watch?v=y")
            )
        )
        // Network-only + empty fresh: nothing local to lose, sync may apply.
        assertTrue(
            shouldApplyRescan(
                listOf("https://www.youtube.com/watch?v=x"),
                emptyList()
            )
        )
    }

    @Test fun unreadableRescanNeverApplies() {
        assertFalse(shouldApplyRescan(listOf("content://tree/a.mp3"), null))
        assertFalse(shouldApplyRescan(emptyList(), null))
        assertFalse(shouldApplyRescan(emptyList(), emptyList()))
    }

    @Test fun folderDisplayNameExtractsLeafName() {
        assertEquals("Rock", FolderBrowseSupport.folderDisplayName("primary:Music/Rock"))
        assertEquals("Music", FolderBrowseSupport.folderDisplayName("primary:Music"))
        assertEquals("", FolderBrowseSupport.folderDisplayName(""))
        assertEquals("", FolderBrowseSupport.folderDisplayName(null))
        assertEquals(
            "Rock",
            FolderBrowseSupport.folderDisplayName(
                "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FRock"
            )
        )
    }

    @Test fun playlistNameForMirrorsImportChainNaming() {
        assertEquals("Rock", FolderBrowseSupport.playlistNameFor("Music", emptyList(), "Rock"))
        assertEquals(
            "Rock_Live",
            FolderBrowseSupport.playlistNameFor("Music", listOf("Rock"), "Live")
        )
        assertEquals("Music", FolderBrowseSupport.playlistNameFor("Music", emptyList(), " "))
    }

    @Test fun importSummaryCountsPerFolder() {
        val tree = folder(
            "Music",
            listOf(e("top.mp3")),
            folder("Rock", listOf(e("rock/b.mp3"), e("rock/a.mp3"))),
            folder("Jazz", listOf(e("jazz/c.mp3")))
        )
        val summary = FolderBrowseSupport.summarize(planFolderImport(tree))

        assertEquals(3, summary.totalPlaylists)
        assertEquals(4, summary.totalFiles)
        assertEquals(
            listOf("Music" to 1, "Jazz" to 1, "Rock" to 2),
            summary.rows.map { it.playlistName to it.fileCount }
        )
        assertTrue(summary.headline().contains("3 playlist"))
        assertTrue(summary.headline().contains("4 file"))
        assertTrue(summary.headline().contains("Rock (2)"))
    }

    @Test fun emptyImportSummaryReadsAsNoFiles() {
        val summary = FolderBrowseSupport.summarize(
            planFolderImport(folder("Music", emptyList(), folder("Empty", emptyList())))
        )

        assertEquals(0, summary.totalPlaylists)
        assertEquals(0, summary.totalFiles)
        assertEquals("Tidak ada file audio/video di folder ini", summary.headline())
    }

    @Test fun importChoiceLabelsAreUnambiguous() {
        assertEquals(
            "Buat playlist baru per subfolder",
            FolderBrowseSupport.createPlaylistsLabel()
        )
        assertEquals(
            "Tambahkan file langsung folder ini ke \"Rock Classics\"",
            FolderBrowseSupport.addToActiveLabel("Rock Classics")
        )
        assertEquals(
            "Tambahkan file langsung folder ini ke playlist aktif",
            FolderBrowseSupport.addToActiveLabel(null)
        )
        assertEquals(
            "Tambahkan file langsung folder ini ke playlist aktif",
            FolderBrowseSupport.addToActiveLabel("  ")
        )
    }
}
