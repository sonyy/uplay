package com.example.uplay

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File

// SAF folder import for #6: picked folder -> one playlist of pointer entries
// (content URIs, no copy/convert); each immediate subfolder -> its own playlist.
// ponytail: one level deep only — nested subfolders of subfolders are not recursed.
object LocalFolderImporter {

    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "webm")
    private val VIDEO_EXT = setOf("mp4", "mkv", "webm", "mov", "3gp", "avi", "m4v")

    fun isMediaFile(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in AUDIO_EXT || ext in VIDEO_EXT
    }

    fun entryForFile(file: DocumentFile): PlaylistEntry? {
        if (!file.isFile) return null
        val name = file.name ?: return null
        if (!isMediaFile(name)) return null
        val uri = file.uri.toString()
        return PlaylistEntry(
            videoUrl = uri,
            title = name.substringBeforeLast('.', name),
            uploader = "Folder lokal",
            formatSuffix = name.substringAfterLast('.', "").lowercase().ifBlank { null },
            localUri = uri
        )
    }

    fun importTree(context: Context, treeUri: Uri): Int {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return 0
        var count = 0
        val rootEntries = ArrayList<PlaylistEntry>()
        val subPlaylists = ArrayList<Pair<String, List<PlaylistEntry>>>()
        for (child in root.listFiles()) {
            if (child.isDirectory) {
                val sub = child.listFiles().mapNotNull { entryForFile(it) }.sortedBy { it.title.lowercase() }
                if (sub.isNotEmpty()) subPlaylists.add((child.name ?: "Folder") to sub)
            } else {
                entryForFile(child)?.let { rootEntries.add(it) }
            }
        }
        if (rootEntries.isNotEmpty()) {
            val sorted = rootEntries.sortedBy { it.title.lowercase() }
            val created = PlaylistStore.createPlaylist(context, root.name ?: "Folder lokal")
            PlaylistStore.addManyToPlaylist(context, created.id, sorted)
            count += sorted.size
        }
        for ((name, entries) in subPlaylists) {
            val created = PlaylistStore.createPlaylist(context, name)
            PlaylistStore.addManyToPlaylist(context, created.id, entries)
            count += entries.size
        }
        return count
    }

    fun localUriOf(entry: PlaylistEntry): Uri? =
        entry.localUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }

    fun localPathOf(entry: PlaylistEntry): File? =
        entry.localPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
}
