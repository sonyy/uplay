package com.example.uplay

object LocalFileSync {
    fun isLocalOnlyEntry(entry: PlaylistEntry): Boolean {
        val url = entry.videoUrl
        val isNetwork = url.startsWith("http://") || url.startsWith("https://")
        val hasLocalRef = !entry.localUri.isNullOrBlank() ||
            !entry.localPath.isNullOrBlank() ||
            url.startsWith("content://") ||
            url.startsWith("file://") ||
            url.startsWith("/")
        return hasLocalRef && !isNetwork
    }

    fun isLocalEntry(entry: PlaylistEntry): Boolean = isLocalOnlyEntry(entry)

    fun pruneDeletedLocalEntries(entries: List<PlaylistEntry>, exists: (PlaylistEntry) -> Boolean): List<PlaylistEntry> =
        entries.filter { !isLocalOnlyEntry(it) || exists(it) }
}
