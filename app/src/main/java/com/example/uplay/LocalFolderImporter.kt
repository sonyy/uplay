package com.example.uplay

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File

// SAF folder import (#6): picked folder -> one playlist of pointer entries
// (content URIs, no copy/convert); each immediate subfolder -> its own playlist.
// ponytail: one level deep only — nested subfolders of subfolders are not recursed.
// Komposisi folder hasil importTree: parent hanya file langsungnya,
// tiap anak hanya file langsungnya (tanpa bocor antarfolder).
data class DirectChildren(val parent: List<PlaylistEntry>, val children: List<List<PlaylistEntry>>)

fun partitionDirectChildren(
    parent: List<PlaylistEntry>,
    children: List<List<PlaylistEntry>>
): DirectChildren = DirectChildren(parent, children)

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

    // Import whole tree: one playlist for root files + one playlist per subfolder.
    // Playlists remember their source folder URI so they can be re-synced (#17).
    // URI subfolder dibangun sebagai tree URI dari root: URI dokumen anak yang
    // disimpan apa adanya bikin rescan (#17) membaca volume, bukan subfolder itu.
    fun importTree(context: Context, treeUri: Uri): Int {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return 0
        var count = 0
        val rootEntries = ArrayList<PlaylistEntry>()
        val subPlaylists = ArrayList<Pair<DocumentFile, List<PlaylistEntry>>>()
        for (child in root.listFiles()) {
            if (child.isDirectory) {
                val sub = child.listFiles().mapNotNull { entryForFile(it) }.sortedBy { it.title.lowercase() }
                if (sub.isNotEmpty()) subPlaylists.add(child to sub)
            } else {
                entryForFile(child)?.let { rootEntries.add(it) }
            }
        }
        val groups = partitionDirectChildren(rootEntries, subPlaylists.map { it.second })
        if (groups.parent.isNotEmpty()) {
            val sorted = groups.parent.sortedBy { it.title.lowercase() }
            val created = PlaylistStore.createLinkedPlaylist(context, root.name ?: "Folder lokal", root.uri.toString())
            PlaylistStore.addManyToPlaylist(context, created.id, sorted)
            count += sorted.size
        }
        for ((idx, folder) in subPlaylists.withIndex()) {
            val entries = groups.children.getOrNull(idx).orEmpty()
            if (entries.isEmpty()) continue
            val childTreeUri = childTreeUri(context, root.uri, folder.first.uri)
            val created = PlaylistStore.createLinkedPlaylist(
                context,
                folder.first.name ?: "Folder",
                childTreeUri?.toString() ?: folder.first.uri.toString()
            )
            PlaylistStore.addManyToPlaylist(context, created.id, entries)
            count += entries.size
        }
        return count
    }

    // URI dokumen anak → tree URI yang menunjuk subfolder yang sama:
    // DocumentsContract.buildTreeDocumentUri(authority, documentId).
    private fun childTreeUri(context: Context, rootTreeUri: Uri, childUri: Uri): Uri? {
        val authority = rootTreeUri.authority ?: return null
        val childDocId = runCatching { DocumentsContract.getDocumentId(childUri) }.getOrNull() ?: return null
        return runCatching { DocumentsContract.buildTreeDocumentUri(authority, childDocId) }.getOrNull()
    }

    // URI dokumen (.../document/...) → tree URI setara. Menyelamatkan playlist lama
    // yang sourceUri-nya terlanjur berupa URI dokumen anak.
    private fun asTreeUri(uri: Uri): Uri {
        val authority = uri.authority ?: return uri
        if (uri.path?.contains("/document/") != true) return uri
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return uri
        return runCatching { DocumentsContract.buildTreeDocumentUri(authority, docId) }.getOrDefault(uri)
    }

    // Rescan satu folder sumber; hasil merge ditulis menggantikan isi playlist.
    fun rescanFolder(context: Context, folderUri: Uri): List<PlaylistEntry> {
        val folder = DocumentFile.fromTreeUri(context, asTreeUri(folderUri)) ?: return emptyList()
        // Hanya file langsung: subfolder tidak pernah ikut masuk playlist induknya.
        return folder.listFiles()
            .filter { it.isFile }
            .mapNotNull { entryForFile(it) }
            .sortedBy { it.title.lowercase() }
    }

    // Sinkronkan semua playlist ber-sourceUri: file hilang → hilang dari playlist,
    // file baru → muncul. Dipanggil di onResume/onStart PlaylistActivity.
    // ponytail: poll-on-resume saja, tanpa ContentObserver — folder SAF eksternal
    // tidak memicu observer saat app di foreground secara andal, dan ini cukup.
    fun syncLinkedPlaylists(context: Context): Int {
        var changed = 0
        for (playlist in PlaylistStore.playlists(context)) {
            val src = playlist.sourceUri?.takeIf { it.isNotBlank() } ?: continue
            val uri = runCatching { Uri.parse(src) }.getOrNull() ?: continue
            val fresh = runCatching { rescanFolder(context, uri) }.getOrDefault(emptyList())
            val merged = playlist.syncedEntries(fresh)
            if (merged.map { it.videoUrl } == playlist.entries.map { it.videoUrl }) continue
            if (PlaylistStore.replaceEntries(context, playlist.id, merged)) changed++
        }
        return changed
    }

    // Import semua file audio/video (1 level) ke playlist target — tanpa buat playlist baru.
    // Deduplikasi berdasarkan videoUrl.
    fun importMediaInto(context: Context, treeUri: Uri, targetPlaylistId: String): Int {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return 0
        val found = ArrayList<PlaylistEntry>()
        for (child in root.listFiles()) {
            if (child.isFile) entryForFile(child)?.let { found.add(it) }
        }
        val targetUrl = targetPlaylistId
        val existingUrls = PlaylistStore.playlists(context)
            .firstOrNull { it.id == targetUrl }?.entries?.map { it.videoUrl } ?: emptyList()
        val newEntries = found.distinctBy { it.videoUrl }.filter { it.videoUrl !in existingUrls }
        if (newEntries.isEmpty()) return 0
        PlaylistStore.addManyToPlaylist(context, targetUrl, newEntries)
        return newEntries.size
    }

    fun localUriOf(entry: PlaylistEntry): Uri? =
        entry.localUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }

    fun localPathOf(entry: PlaylistEntry): File? =
        entry.localPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
}
