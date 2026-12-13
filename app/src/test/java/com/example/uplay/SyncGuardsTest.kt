package com.example.uplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncGuardsTest {

    @Test fun unreadableFolderNeverReplacesEntries() {
        assertFalse(shouldReplaceEntries(listOf("u://a"), null))
        assertFalse(shouldReplaceEntries(emptyList(), null))
    }

    @Test fun replacesOnlyOnRealChange() {
        assertFalse(shouldReplaceEntries(listOf("u://a", "u://b"), listOf("u://a", "u://b")))
        assertTrue(shouldReplaceEntries(listOf("u://a", "u://b"), listOf("u://a")))
        assertTrue(shouldReplaceEntries(listOf("u://a"), listOf("u://a", "u://b")))
        assertTrue(shouldReplaceEntries(listOf("u://a"), emptyList()))
    }

    @Test fun documentIdBelongsToGrantedRoot() {
        assertTrue(docIdBelongsToRoot("primary:", "primary:Music"))
        assertTrue(docIdBelongsToRoot("primary:", "primary:Music/Rock"))
        assertTrue(docIdBelongsToRoot("primary:Music", "primary:Music/Rock"))
        assertTrue(docIdBelongsToRoot("primary:Music", "primary:Music"))
        assertFalse(docIdBelongsToRoot("primary:Music", "primary:Movies/x"))
        assertFalse(docIdBelongsToRoot("primary:Music", "primary:MusicVideos"))
        assertFalse(docIdBelongsToRoot(null, "primary:Music"))
        assertFalse(docIdBelongsToRoot("primary:", null))
    }
}
