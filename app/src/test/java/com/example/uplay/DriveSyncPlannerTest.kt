package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveSyncPlannerTest {
    private fun s(path: String, size: Long, mtime: Long, id: String? = null) = FileSnap(path, size, mtime, id)
    private fun st(path: String, lSize: Long, lMtime: Long, rId: String?, rMtime: Long, rSize: Long) =
        SyncStateEntry(path, lSize, lMtime, rId, rMtime, rSize)

    @Test fun newLocalUploads() {
        val d = DriveSyncPlanner.plan(mapOf("a.mp3" to s("a.mp3", 10, 100)), emptyMap(), emptyMap())
        assertEquals(SyncAction.UPLOAD, d.single().action)
    }

    @Test fun newRemoteDownloads() {
        val d = DriveSyncPlanner.plan(emptyMap(), mapOf("a.mp3" to s("a.mp3", 10, 100, "r1")), emptyMap())
        assertEquals(SyncAction.DOWNLOAD, d.single().action)
    }

    @Test fun localChangedUploads() {
        val local = mapOf("a.mp3" to s("a.mp3", 20, 200))
        val remote = mapOf("a.mp3" to s("a.mp3", 10, 100, "r1"))
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(local, remote, state)
        assertEquals(SyncAction.UPLOAD, d.single().action)
    }

    @Test fun remoteChangedDownloads() {
        val local = mapOf("a.mp3" to s("a.mp3", 10, 100))
        val remote = mapOf("a.mp3" to s("a.mp3", 30, 300, "r1"))
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(local, remote, state)
        assertEquals(SyncAction.DOWNLOAD, d.single().action)
    }

    @Test fun remoteDeletedDeletesLocalWhenLocalUnchanged() {
        val local = mapOf("a.mp3" to s("a.mp3", 10, 100))
        val remote = emptyMap<String, FileSnap>()
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(local, remote, state)
        assertEquals(SyncAction.DELETE_LOCAL, d.single().action)
    }

    @Test fun localDeletedDeletesRemoteWhenRemoteUnchanged() {
        val local = emptyMap<String, FileSnap>()
        val remote = mapOf("a.mp3" to s("a.mp3", 10, 100, "r1"))
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(local, remote, state)
        assertEquals(SyncAction.DELETE_REMOTE, d.single().action)
    }

    @Test fun remoteDeletedButLocalChangedReuploads() {
        val local = mapOf("a.mp3" to s("a.mp3", 99, 500))
        val remote = emptyMap<String, FileSnap>()
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(local, remote, state)
        assertEquals(SyncAction.UPLOAD, d.single().action)
    }

    @Test fun localDeletedButRemoteChangedRedownloads() {
        val local = emptyMap<String, FileSnap>()
        val remote = mapOf("a.mp3" to s("a.mp3", 55, 500, "r1"))
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(local, remote, state)
        assertEquals(SyncAction.DOWNLOAD, d.single().action)
    }

    @Test fun inSyncNoop() {
        val local = mapOf("a.mp3" to s("a.mp3", 10, 100))
        val remote = mapOf("a.mp3" to s("a.mp3", 10, 100, "r1"))
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(local, remote, state)
        assertEquals(SyncAction.NONE, d.single().action)
    }

    @Test fun bothGoneDropsState() {
        val state = mapOf("a.mp3" to st("a.mp3", 10, 100, "r1", 100, 10))
        val d = DriveSyncPlanner.plan(emptyMap(), emptyMap(), state)
        assertEquals(SyncAction.NONE, d.single().action)
    }

    @Test fun singleLocalFolderUsesSelectedDriveFolderDirectly() {
        val id = DriveSyncTarget.remoteFolderId(1, "folder-abc", "Music") { _, _ ->
            throw AssertionError("Subfolder tidak boleh dibuat saat hanya 1 folder lokal")
        }
        assertEquals("folder-abc", id)
    }

    @Test fun multipleLocalFoldersUseNamedSubfolderUnderSelectedDriveFolder() {
        val id = DriveSyncTarget.remoteFolderId(2, "folder-abc", "Music") { parent, name ->
            assertEquals("folder-abc", parent)
            assertEquals("Music", name)
            "child-1"
        }
        assertEquals("child-1", id)
    }

    @Test fun bothExistNoStateIdenticalSkipsSync() {
        val local = mapOf("a.mp3" to s("a.mp3", 10, 100))
        val remote = mapOf("a.mp3" to s("a.mp3", 10, 100, "r1"))
        val d = DriveSyncPlanner.plan(local, remote, emptyMap())
        assertEquals(SyncAction.NONE, d.single().action)
    }
}
