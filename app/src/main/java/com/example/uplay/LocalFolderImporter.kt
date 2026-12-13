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
    // Sumber selalu tree URI root yang punya grant persisten; subfolder disimpan
    // sebagai tree URI root + document id anak, bukan tree URI anak yang tak bergrant.
    fun importTree(context: Context, treeUri: Uri, onProgress: ((done: Int, total: Int) -> Unit)? = null): Int {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return 0
        var count = 0
        val rootEntries = ArrayList<PlaylistEntry>()
        val folders = ArrayList<DocumentFile>()
        onProgress?.invoke(0, 0)
        for (child in root.listFiles()) {
            if (child.isDirectory) folders.add(child) else entryForFile(child)?.let { rootEntries.add(it) }
        }
        val total = folders.size + 1
        val subPlaylists = ArrayList<Pair<DocumentFile, List<PlaylistEntry>>>()
        for ((idx, folder) in folders.withIndex()) {
            val sub = folder.listFiles().mapNotNull { entryForFile(it) }.sortedBy { it.title.lowercase() }
            if (sub.isNotEmpty()) subPlaylists.add(folder to sub)
            onProgress?.invoke(idx + 1, total)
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
            val childDocId = runCatching { DocumentsContract.getDocumentId(folder.first.uri) }.getOrNull()
            val created = PlaylistStore.createLinkedPlaylist(
                context,
                folder.first.name ?: "Folder",
                root.uri.toString(),
                childDocId
            )
            PlaylistStore.addManyToPlaylist(context, created.id, entries)
            count += entries.size
        }
        onProgress?.invoke(total, total)
        return count
    }

    // null = folder tidak terbaca (bukan tree URI, grant hilang, provider error).
    // Beda dengan list kosong yang berarti folder memang kosong — pemanggil wajib
    // membedakan keduanya supaya sync tidak menghapus isi playlist saat grant rusak.
    fun rescanFolder(context: Context, treeUri: Uri, docId: String? = null): List<PlaylistEntry>? {
        if (!isTreeUri(treeUri)) return null
        val id = docId?.takeIf { it.isNotBlank() }
            ?: runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, id)
        }.getOrNull() ?: return null
        return runCatching {
            val out = ArrayList<PlaylistEntry>()
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
                ?: return null
            cursor.use { c ->
                while (c.moveToNext()) {
                    val childId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (!isMediaFile(name)) continue
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId).toString()
                    out.add(
                        PlaylistEntry(
                            videoUrl = docUri,
                            title = name.substringBeforeLast('.', name),
                            uploader = "Folder lokal",
                            formatSuffix = name.substringAfterLast('.', "").lowercase().ifBlank { null },
                            localUri = docUri
                        )
                    )
                }
            }
            out.sortedBy { it.title.lowercase() }
        }.getOrNull()
    }

    private fun isTreeUri(uri: Uri): Boolean = uri.pathSegments.contains("tree")

    // Sinkronkan semua playlist ber-sourceUri: file hilang → hilang dari playlist,
    // file baru → muncul. Dipanggil di onResume/onStart PlaylistActivity.
    // ponytail: poll-on-resume saja, tanpa ContentObserver — folder SAF eksternal
    // tidak memicu observer saat app di foreground secara andal, dan ini cukup.
    fun syncLinkedPlaylists(context: Context): Int {
        var changed = 0
        for (playlist in PlaylistStore.playlists(context)) {
            val src = playlist.sourceUri?.takeIf { it.isNotBlank() } ?: continue
            val uri = runCatching { Uri.parse(src) }.getOrNull() ?: continue
            var healedLink: Triple<Uri, String, List<PlaylistEntry>>? = null
            var fresh = rescanFolder(context, uri, playlist.sourceDocId)
            if (fresh == null) {
                healedLink = relinkSource(context, playlist) ?: continue
                fresh = healedLink.third
            }
            val existing = playlist.entries.map { it.videoUrl }
            if (!shouldReplaceEntries(existing, fresh.map { it.videoUrl })) {
                healedLink?.let { PlaylistStore.relinkSource(context, playlist.id, it.first.toString(), it.second) }
                continue
            }
            val merged = playlist.syncedEntries(fresh)
            if (PlaylistStore.replaceEntries(context, playlist.id, merged)) {
                healedLink?.let { PlaylistStore.relinkSource(context, playlist.id, it.first.toString(), it.second) }
                changed++
            }
        }
        return changed
    }

    // Tautan lama (#17) menyimpan document id tanpa tree root yang bergrant.
    // Document id-nya exact, jadi cukup cari root bergrant yang authority-nya sama
    // dan memuat id itu — tanpa heuristik nama folder.
    private fun relinkSource(
        context: Context,
        playlist: NamedPlaylist
    ): Triple<Uri, String, List<PlaylistEntry>>? {
        if (playlist.id == PlaylistStore.MAIN_ID) return null
        val src = playlist.sourceUri ?: return null
        val parsed = runCatching { Uri.parse(src) }.getOrNull() ?: return null
        val docId = runCatching {
            if (isTreeUri(parsed)) DocumentsContract.getTreeDocumentId(parsed)
            else DocumentsContract.getDocumentId(parsed)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val authority = parsed.authority ?: return null
        val root = context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri }
            .firstOrNull { granted ->
                granted.authority == authority &&
                    docIdBelongsToRoot(
                        runCatching { DocumentsContract.getTreeDocumentId(granted) }.getOrNull(),
                        docId
                    )
            } ?: return null
        val fresh = rescanFolder(context, root, docId) ?: return null
        return Triple(root, docId, fresh)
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
        entry.localPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            ?.takeIf { it.exists() && it.length() > 0 && it.canRead() }
}
