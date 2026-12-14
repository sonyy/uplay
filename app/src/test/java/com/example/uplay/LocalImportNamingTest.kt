package com.example.uplay

import org.junit.Assert.assertEquals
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
            listOf("Music", "Music_Jazz", "Music_Rock", "Music_Rock_Live"),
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
        assertEquals(listOf("b"), byName.getValue("Music_Rock").entries.map { it.title })
        assertEquals(listOf("a"), byName.getValue("Music_Rock_Live").entries.map { it.title })
    }

    @Test fun emptyIntermediateFolderKeepsItsNameInTheChain() {
        val tree = folder(
            "Music",
            listOf(e("top.mp3")),
            folder("Rock", emptyList(), folder("Live", listOf(e("live/a.mp3"))))
        )

        val plan = planFolderImport(tree)

        assertEquals(listOf("Music", "Music_Rock_Live"), plan.map { it.name })
    }

    @Test fun foldersWithoutMediaCreateNoPlaylistButAreStillWalked() {
        val tree = folder(
            "Music",
            emptyList(),
            folder("Empty", emptyList()),
            folder("Deep", listOf(e("deep/a.mp3")))
        )

        val plan = planFolderImport(tree)

        assertEquals(listOf("Music_Deep"), plan.map { it.name })
        assertTrue(plan.none { it.name == "Music" || it.name == "Music_Empty" })
    }
}
