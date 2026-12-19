package com.example.uplay

import java.io.File

object LocalFileSync {
    fun isLocalEntry(entry: PlaylistEntry): Boolean =
        entry.videoUrl.startsWith("content://") || entry.videoUrl.startsWith("file://")

    fun pruneDeletedLocalEntries(entries: List<PlaylistEntry>, exists: (PlaylistEntry) -> Boolean): List<PlaylistEntry> =
        entries.filter { !isLocalEntry(it) || exists(it) }
}
