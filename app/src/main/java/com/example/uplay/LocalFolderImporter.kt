package com.example.uplay

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

// SAF folder import (#6): picked folder -> one playlist of pointer entries
// (content URIs, no copy/convert). Every subfolder at any depth becomes its own
// playlist, named by its folder chain joined with "_" (#147).
// Komposisi folder hasil importTree: parent hanya file langsungnya,
// tiap anak hanya file langsungnya (tanpa bocor antarfolder).
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

data class DirectChildren(val parent: List<PlaylistEntry>, val children: List<List<PlaylistEntry>>)

fun partitionDirectChildren(
    parent: List<PlaylistEntry>,
    children: List<List<PlaylistEntry>>
): DirectChildren = DirectChildren(parent, children)

data class MediaFolder(
    val id: String,
    val name: String,
    val files: List<PlaylistEntry>,
    val children: List<MediaFolder>
)

data class ImportPlaylistPlan(
    val folderId: String?,
    val name: String,
    val entries: List<PlaylistEntry>
)

// Empty rescan must not wipe a non-empty linked playlist (#22 guard):
// fresh == null already means unreadable; an empty fresh list against local
// entries is treated the same way so a truncated/empty first page on a
// subfolder can never delete files the user still has. Genuinely deleted
// files are still reported once the folder reads with a non-empty listing;
// deleting every file in a linked folder keeps the last synced entries
// until the folder gains files again (ponytail guard, see FolderBrowseSupport).
fun isLocalFolderUrl(url: String): Boolean =
    url.startsWith("content://") || url.startsWith("file://")

fun shouldApplyRescan(existingUrls: List<String>, freshUrls: List<String>?): Boolean {
    if (freshUrls == null) return false
    if (freshUrls.isNotEmpty()) return existingUrls != freshUrls
    val hasLocal = existingUrls.any(::isLocalFolderUrl)
    return !hasLocal && existingUrls.isNotEmpty()
}

// User contract (#147/#150): root keeps its name; deeper folders join their
// chain without the root ("Child_Grand"); folders with no direct media get no playlist.
fun planFolderImport(root: MediaFolder): List<ImportPlaylistPlan> {
    val out = ArrayList<ImportPlaylistPlan>()
    fun walk(folder: MediaFolder, chain: List<String>, isRoot: Boolean) {
        val name = if (isRoot) folder.name else (chain + folder.name).joinToString("_")
        if (folder.files.isNotEmpty()) {
            out.add(
                ImportPlaylistPlan(
                    folderId = if (isRoot) null else folder.id,
                    name = name,
                    entries = folder.files.sortedBy { it.title.lowercase() }
                )
            )
        }
        val nextChain = if (isRoot) emptyList<String>() else chain + folder.name
        folder.children.sortedBy { it.name.lowercase() }.forEach { walk(it, nextChain, false) }
    }
    walk(root, emptyList(), true)
    return out
}

object LocalFolderImporter {

    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "webm")
    private val VIDEO_EXT = setOf("mp4", "mkv", "webm", "mov", "3gp", "avi", "m4v")

    fun isMediaFile(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in AUDIO_EXT || ext in VIDEO_EXT
    }

    private data class ChildDoc(val id: String, val name: String, val isDir: Boolean)

    // One ContentResolver.query per folder. DocumentFile.listFiles() + isDirectory
    // + name issues a separate provider query per property per child, which is what
    // made big tree imports crawl; the cursor already carries everything we need.
    // null = folder tidak terbaca (grant hilang / provider error / halaman pertama
    // masih loading tanpa satu baris pun) — beda dari list kosong = folder memang
    // kosong. Import memakai wrapper non-null di bawahnya; rescan/sync memakai
    // varian ini supaya halaman terpotong tidak terlihat seperti "folder kosong"
    // yang isinya lalu dihapus dari playlist (#22).
    private fun childDocumentsOrNull(context: Context, treeUri: Uri, docId: String): List<ChildDoc>? {
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        }.getOrNull() ?: return null
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS
        )
        // EXTRA_LOADING: some providers (cloud/WebDAV) return partial results in pages.
        // Re-query until EXTRA_LOADING is false (bounded retries) and merge by document id.
        val merged = LinkedHashMap<String, ChildDoc>()
        var attempts = 0
        var loading = true
        var pageError = false
        while (true) {
            val cursor = runCatching { context.contentResolver.query(childrenUri, projection, null, null, null) }.getOrNull()
                ?: break
            cursor.use { c ->
                loading = runCatching { c.extras?.getBoolean(DocumentsContract.EXTRA_LOADING) == true }
                    .getOrDefault(false)
                try {
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR ||
                            (c.getLong(3) and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE.toLong()) != 0L
                        merged[id] = ChildDoc(id, name, isDir)
                    }
                } catch (_: Exception) {
                    pageError = true
                }
            }
            if (pageError) break
            if (!loading) break
            if (++attempts >= 8) break
            Thread.sleep(120)
        }
        // ponytail: still loading after bounded retries may be a truncated
        // page; report unreadable so sync keeps old entries (#22). Upgrade:
        // raise retries / completion polling when a provider hangs loading.
        if (pageError || loading) return null
        return merged.values.toList()
    }

    private fun childDocuments(context: Context, treeUri: Uri, docId: String): List<ChildDoc> =
        childDocumentsOrNull(context, treeUri, docId) ?: emptyList()

    private fun entryForChild(treeUri: Uri, childId: String, name: String): PlaylistEntry {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId).toString()
        return PlaylistEntry(
            videoUrl = uri,
            title = name.substringBeforeLast('.', name),
            uploader = "Folder lokal",
            formatSuffix = name.substringAfterLast('.', "").lowercase().ifBlank { null },
            localUri = uri
        )
    }

    private fun treeRootId(treeUri: Uri): String? =
        runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()

    private fun documentName(context: Context, treeUri: Uri, docId: String): String? {
        val docUri = runCatching { DocumentsContract.buildDocumentUriUsingTree(treeUri, docId) }.getOrNull()
            ?: return null
        return runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    // Import whole tree: one playlist for root files + one playlist per subfolder.
    // Playlists remember their source folder URI so they can be re-synced (#17).
    // Sumber selalu tree URI root yang punya grant persisten; subfolder disimpan
    // sebagai tree URI root + document id anak, bukan tree URI anak yang tak bergrant.
    suspend fun importTree(context: Context, treeUri: Uri, onProgress: ((done: Int, total: Int) -> Unit)? = null): Int = withContext(Dispatchers.IO) {
        val rootId = treeRootId(treeUri) ?: return@withContext 0
        onProgress?.invoke(0, 0)
        var scanned = 0
        val rootName = documentName(context, treeUri, rootId) ?: "Folder"
        val plan = planFolderImport(
            readMediaFolder(context, treeUri, rootId, rootName) { onProgress?.invoke(++scanned, 0) }
        )
        onProgress?.invoke(0, plan.size)
        // Persist in NonCancellable so activity death / config change cannot
        // leave playlists half-written (previously per-playlist loop did partial writes).
        val count = withContext(NonCancellable + Dispatchers.IO) {
            PlaylistStore.createLinkedPlaylists(context, plan, treeUri.toString())
        }
        onProgress?.invoke(plan.size, plan.size)
        count
    }

    private fun readMediaFolder(
        context: Context,
        treeUri: Uri,
        docId: String,
        name: String,
        onFolder: (() -> Unit)? = null
    ): MediaFolder {
        onFolder?.invoke()
        val files = ArrayList<PlaylistEntry>()
        val subs = ArrayList<MediaFolder>()
        for (child in childDocuments(context, treeUri, docId)) {
            if (child.isDir) {
                subs.add(readMediaFolder(context, treeUri, child.id, child.name, onFolder))
            } else if (isMediaFile(child.name)) {
                files.add(entryForChild(treeUri, child.id, child.name))
            }
        }
        return MediaFolder(id = docId, name = name, files = files, children = subs)
    }

    // null = folder tidak terbaca (bukan tree URI, grant hilang, provider error).
    // Beda dengan list kosong yang berarti folder memang kosong — pemanggil wajib
    // membedakan keduanya supaya sync tidak menghapus isi playlist saat grant rusak.
    fun rescanFolder(context: Context, treeUri: Uri, docId: String? = null): List<PlaylistEntry>? {
        if (!isTreeUri(treeUri)) return null
        val id = docId?.takeIf { it.isNotBlank() }
            ?: runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null
        // #22: rescan must use the same paged traversal as import. The old
        // single-query rescan saw only the first EXTRA_LOADING page of a
        // subfolder and returned a truncated (often empty) list, which sync
        // then treated as readable truth and dropped the missing files.
        // childDocumentsOrNull also flags dirs via FLAG_DIR_SUPPORTS_CREATE,
        // matching import, so subfolders are never misread as media files.
        val children = childDocumentsOrNull(context, treeUri, id) ?: return null
        return children
            .filter { !it.isDir && isMediaFile(it.name) }
            .map { entryForChild(treeUri, it.id, it.name) }
            .sortedBy { it.title.lowercase() }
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
            if (!shouldReplaceEntries(existing, fresh.map { it.videoUrl }) ||
                !shouldApplyRescan(existing, fresh.map { it.videoUrl })
            ) {
                if (fresh.isNotEmpty() || existing.none(::isLocalFolderUrl)) {
                    healedLink?.let { PlaylistStore.relinkSource(context, playlist.id, it.first.toString(), it.second) }
                }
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

    fun syncAllLocalFiles(context: Context): Int {
        var changed = syncLinkedPlaylists(context)
        for (playlist in PlaylistStore.playlists(context)) {
            var mutated = false
            val updated = playlist.entries.mapNotNull { entry ->
                val hasLocalRef = !entry.localUri.isNullOrBlank() ||
                    !entry.localPath.isNullOrBlank() ||
                    entry.videoUrl.startsWith("content://") ||
                    entry.videoUrl.startsWith("file://")
                if (!hasLocalRef) return@mapNotNull entry
                if (localFileExists(context, entry)) return@mapNotNull entry

                if (LocalFileSync.isLocalOnlyEntry(entry)) {
                    mutated = true
                    null
                } else {
                    mutated = true
                    entry.copy(localPath = null, localUri = null)
                }
            }
            if (mutated) {
                changed += if (playlist.id == PlaylistStore.MAIN_ID) {
                    if (PlaylistStore.replaceEntriesIncludingMain(context, playlist.id, updated)) 1 else 0
                } else {
                    if (PlaylistStore.replaceEntries(context, playlist.id, updated)) 1 else 0
                }
            }
        }
        return changed
    }

    private fun localFileExists(context: Context, entry: PlaylistEntry): Boolean {
        val localPath = entry.localPath?.takeIf { it.isNotBlank() }
        if (localPath != null) {
            val f = File(localPath)
            if (f.exists() && f.length() > 0L) return true
            if (entry.localUri.isNullOrBlank() &&
                !entry.videoUrl.startsWith("content://") &&
                !entry.videoUrl.startsWith("file://") &&
                !entry.videoUrl.startsWith("/")
            ) {
                return false
            }
        }

        val candidates = linkedSetOf<String>()
        entry.localUri?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
        entry.videoUrl.takeIf { it.startsWith("content://") || it.startsWith("file://") || it.startsWith("/") }?.let { candidates.add(it) }

        if (candidates.isEmpty()) {
            return localPath == null
        }

        for (uriStr in candidates) {
            val exists = when {
                uriStr.startsWith("file://") -> {
                    val f = File(Uri.parse(uriStr).path ?: "")
                    f.exists() && f.length() > 0L
                }
                uriStr.startsWith("content://") -> contentUriExists(context, Uri.parse(uriStr))
                uriStr.startsWith("/") -> {
                    val f = File(uriStr)
                    f.exists() && f.length() > 0L
                }
                else -> false
            }
            if (exists) return true
        }
        return false
    }

    private fun contentUriExists(context: Context, uri: Uri): Boolean {
        try {
            context.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return false
            }
        } catch (_: Exception) {
        }
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                stream.read() >= 0
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    fun localDirs(context: Context): Set<String> {
        val dirs = mutableSetOf<String>()
        for (playlist in PlaylistStore.playlists(context)) {
            for (entry in playlist.entries) {
                entry.localPath?.takeIf { it.isNotBlank() }?.let {
                    val f = File(it)
                    f.parentFile?.absolutePath?.let { dirs.add(it) }
                }
                val uriStr = entry.localUri ?: entry.videoUrl
                if (uriStr.startsWith("file://")) {
                    File(Uri.parse(uriStr).path ?: "").parentFile?.absolutePath?.let { dirs.add(it) }
                }
            }
        }
        return dirs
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

    // Tambahkan file langsung saja (1 level, tanpa subfolder) ke playlist aktif
    // yang sudah dipilih — beda dari importTree yang membuat satu playlist per
    // subfolder. Deduplikasi berdasarkan videoUrl.
    suspend fun importMediaInto(context: Context, treeUri: Uri, targetPlaylistId: String): Int = withContext(Dispatchers.IO) {
        val rootId = treeRootId(treeUri) ?: return@withContext 0
        val found = ArrayList<PlaylistEntry>()
        for (child in childDocuments(context, treeUri, rootId)) {
            if (!child.isDir && isMediaFile(child.name)) found.add(entryForChild(treeUri, child.id, child.name))
        }
        val targetUrl = targetPlaylistId
        val existingUrls = PlaylistStore.playlists(context)
            .firstOrNull { it.id == targetUrl }?.entries?.map { it.videoUrl } ?: emptyList()
        val newEntries = found.distinctBy { it.videoUrl }.filter { it.videoUrl !in existingUrls }
        if (newEntries.isEmpty()) 0
        else PlaylistStore.addManyToPlaylist(context, targetUrl, newEntries)
    }

    suspend fun importFilesInto(context: Context, uris: List<Uri>, targetPlaylistId: String): Int = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext 0
        val found = ArrayList<PlaylistEntry>()
        for (uri in uris) {
            val name = displayNameOf(context, uri) ?: continue
            if (!isMediaFile(name)) continue
            found.add(entryForDocument(uri, name))
        }
        val existingUrls = PlaylistStore.playlists(context)
            .firstOrNull { it.id == targetPlaylistId }?.entries?.map { it.videoUrl } ?: emptyList()
        val newEntries = found.distinctBy { it.videoUrl }.filter { it.videoUrl !in existingUrls }
        if (newEntries.isEmpty()) 0
        else PlaylistStore.addManyToPlaylist(context, targetPlaylistId, newEntries)
    }

    suspend fun importFilesAsNewPlaylist(context: Context, uris: List<Uri>, name: String): Int = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext 0
        val entries = ArrayList<PlaylistEntry>()
        for (uri in uris) {
            val display = displayNameOf(context, uri) ?: continue
            if (!isMediaFile(display)) continue
            entries.add(entryForDocument(uri, display))
        }
        val distinct = entries.distinctBy { it.videoUrl }
        if (distinct.isEmpty()) return@withContext 0
        val playlistName = name.ifBlank { "Playlist baru" }
        val created = PlaylistStore.createPlaylist(context, playlistName)
        PlaylistStore.addManyToPlaylist(context, created.id, distinct)
        distinct.size
    }

    private fun displayNameOf(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    private fun entryForDocument(uri: Uri, name: String): PlaylistEntry {
        val uriStr = uri.toString()
        return PlaylistEntry(
            videoUrl = uriStr,
            title = name.substringBeforeLast('.', name),
            uploader = "File lokal",
            formatSuffix = name.substringAfterLast('.', "").lowercase().ifBlank { null },
            localUri = uriStr
        )
    }

    fun localUriOf(entry: PlaylistEntry): Uri? =
        entry.localUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }

    fun localPathOf(entry: PlaylistEntry): File? =
        entry.localPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            ?.takeIf { it.exists() && it.length() > 0 && it.canRead() }
}
