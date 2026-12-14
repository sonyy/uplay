package com.example.uplay

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

// Browse-folder support for the New Playlist dialog (#13/#14/#15).
// Pure logic (spec validation, display name, duplicate/empty hints, import
// summary) is separated from the two Android helpers at the bottom so the
// pure parts stay unit-testable on the JVM without SAF stubs.
// ponytail: FolderBrowseSupport stays a plain object (not an interface) — the
// integrator has exactly one caller shape; add a seam only if a second
// Android-free adapter appears.

// Spec for a folder-linked playlist created from the New Playlist dialog.
// Mirrors PlaylistStore.createLinkedPlaylist(name, sourceUri, sourceDocId):
// sourceUri is the picked tree root (the URI holding the persistable grant);
// sourceDocId narrows to a subfolder inside that root, null = the root itself.
data class FolderLinkedPlaylistSpec(
    val name: String,
    val sourceUri: String,
    val sourceDocId: String? = null
) {
    // Root playlist keeps its own folder name; subfolder spec carries the
    // chain-joined name computed by planFolderImport — never invent one here.
    val isRoot: Boolean get() = sourceDocId.isNullOrBlank()
}

enum class FolderLinkError { BLANK_SOURCE_URI, BLANK_NAME, DUPLICATE_TARGET, EMPTY_FOLDER }

sealed class FolderLinkResult {
    data class Ok(val spec: FolderLinkedPlaylistSpec) : FolderLinkResult()
    data class Err(val error: FolderLinkError, val message: String) : FolderLinkResult()
}

object FolderBrowseSupport {

    // ---- pure: spec building / validation ----

    // Validate + normalize a picked tree into a createLinkedPlaylist-ready spec.
    // existingLinks: "sourceUri|sourceDocId" pairs already linked (see linkKey).
    // entryCount: direct media files found in the picked folder (null = unknown,
    // e.g. before any scan) — a known-empty folder is refused so the dialog can
    // warn instead of creating a playlist that sync would immediately empty (#22).
    fun buildSpec(
        sourceUri: String?,
        sourceDocId: String? = null,
        displayName: String? = null,
        requestedName: String? = null,
        entryCount: Int? = null,
        existingLinks: Set<String> = emptySet()
    ): FolderLinkResult {
        val uri = sourceUri?.trim().orEmpty()
        if (uri.isEmpty()) {
            return FolderLinkResult.Err(
                FolderLinkError.BLANK_SOURCE_URI,
                "Pilih folder dulu"
            )
        }
        val docId = sourceDocId?.trim()?.takeIf { it.isNotEmpty() }
        if (linkKey(uri, docId) in existingLinks) {
            return FolderLinkResult.Err(
                FolderLinkError.DUPLICATE_TARGET,
                "Playlist untuk folder ini sudah ada"
            )
        }
        if (entryCount != null && entryCount <= 0) {
            return FolderLinkResult.Err(
                FolderLinkError.EMPTY_FOLDER,
                "Folder ini tidak berisi file audio/video"
            )
        }
        val name = requestedName?.trim()?.takeIf { it.isNotEmpty() }
            ?: displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: folderDisplayName(docId ?: uri)
        if (name.isBlank()) {
            return FolderLinkResult.Err(
                FolderLinkError.BLANK_NAME,
                "Nama playlist kosong"
            )
        }
        return FolderLinkResult.Ok(FolderLinkedPlaylistSpec(name, uri, docId))
    }

    // Stable identity for one linked folder: same tree root + same subfolder.
    // Root links (sourceDocId null) key on the tree URI alone.
    fun linkKey(sourceUri: String, sourceDocId: String?): String =
        sourceUri.trim() + "|" + sourceDocId?.trim().orEmpty()

    fun existingLinkKeys(playlists: List<NamedPlaylist>): Set<String> =
        playlists.mapNotNull { p ->
            val uri = p.sourceUri?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            linkKey(uri, p.sourceDocId)
        }.toSet()

    // First playlist (if any) already linked to this tree+docId.
    fun findDuplicate(
        playlists: List<NamedPlaylist>,
        sourceUri: String,
        sourceDocId: String?
    ): NamedPlaylist? {
        val key = linkKey(sourceUri, sourceDocId)
        return playlists.firstOrNull { p ->
            val uri = p.sourceUri?.trim()?.takeIf { it.isNotEmpty() } ?: return@firstOrNull false
            linkKey(uri, p.sourceDocId) == key
        }
    }

    // ---- pure: display names ----

    // Human-readable folder name from a document id or tree URI string.
    // "primary:Music/Rock" -> "Rock"; "primary:" -> "primary" is kept blank-safe
    // by falling back to the raw segment. Percent-encoded tree URIs are decoded
    // best-effort (android.net.Uri.decode would also work but is Android-bound).
    fun folderDisplayName(docIdOrUri: String?): String {
        val raw = docIdOrUri?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val afterTree = raw.substringAfterLast("/tree/", raw)
        val decoded = percentDecode(afterTree.substringAfterLast("%3A", afterTree))
        val docPart = decoded.substringAfter("tree/", decoded)
        val last = docPart.substringAfterLast('/').substringAfterLast(':')
        return last.trim().ifEmpty { decoded.substringAfterLast('/').trim() }
    }

    // Playlist name for a fresh subfolder link, following the import contract:
    // root keeps its folder name; subfolders use their chain without the root
    // joined by "_" (Child_Grand). Pure mirror of planFolderImport's naming so
    // the dialog preview matches what a full tree import would create.
    fun playlistNameFor(rootName: String, chain: List<String>, folderName: String): String {
        val clean = (chain + folderName).map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return rootName.trim()
        return clean.joinToString("_")
    }

    // Hint line for the dialog after a folder is picked (pure, testable).
    fun pickedFolderHint(displayName: String, entryCount: Int?): String {
        val name = displayName.trim().ifEmpty { "Folder" }
        return when {
            entryCount == null -> "Folder terpilih: $name"
            entryCount <= 0 -> "Folder kosong: $name — tidak ada file audio/video"
            entryCount == 1 -> "Folder terpilih: $name · 1 file"
            else -> "Folder terpilih: $name · $entryCount file"
        }
    }

    // ---- pure: import preview / summary (#20/#21) ----

    // Per-playlist counts for the import preview, in plan order.
    data class ImportSummaryRow(val playlistName: String, val fileCount: Int, val folderId: String?)

    data class ImportSummary(
        val rows: List<ImportSummaryRow>,
        val totalPlaylists: Int,
        val totalFiles: Int
    ) {
        // One-line preview the dialog/toast can show verbatim, e.g.
        // "3 playlist · 42 file — Rock (12), Jazz (30)".
        // Empty plan reads as "Tidak ada file audio/video di folder ini"
        // so an empty picked folder never looks like a successful import.
        fun headline(): String {
            if (rows.isEmpty()) return "Tidak ada file audio/video di folder ini"
            val filesPart = when (totalFiles) {
                1 -> "1 file"
                else -> "$totalFiles file"
            }
            val playlistsPart = when (totalPlaylists) {
                1 -> "1 playlist"
                else -> "$totalPlaylists playlist"
            }
            val detail = rows.joinToString(", ") { "${it.playlistName} (${it.fileCount})" }
            return "$playlistsPart · $filesPart — $detail"
        }
    }

    fun summarize(plan: List<ImportPlaylistPlan>): ImportSummary {
        val rows = plan.map { ImportSummaryRow(it.name, it.entries.size, it.folderId) }
        return ImportSummary(rows, rows.size, rows.sumOf { it.fileCount })
    }

    // Unambiguous labels for the two import paths (#20/#21). The store/toast
    // layer should reuse these verbatim so "create playlists per subfolder"
    // never reads like "add everything into the active playlist".
    fun createPlaylistsLabel(): String = "Buat playlist baru per subfolder"

    fun addToActiveLabel(activePlaylistName: String?): String {
        val name = activePlaylistName?.trim()?.takeIf { it.isNotEmpty() }
        return if (name != null) "Tambahkan file langsung folder ini ke \"$name\""
        else "Tambahkan file langsung folder ini ke playlist aktif"
    }

    // ---- pure helpers ----

    private fun percentDecode(s: String): String {
        if ('%' !in s) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                val v = runCatching { hex.toInt(16) }.getOrNull()
                if (v != null) {
                    out.append(v.toChar())
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    // ---- android: SAF helpers (keep minimal; integrator wires the click) ----
    // Call from PlaylistActivity after ACTION_OPEN_DOCUMENT_TREE returns:
    //   val spec = FolderBrowseSupport.specFromTreeUri(this, treeUri, nameInput)
    //   if (spec is FolderLinkResult.Ok) PlaylistStore.createLinkedPlaylist(
    //       this, spec.spec.name, spec.spec.sourceUri, spec.spec.sourceDocId)

    fun displayNameForTreeUri(context: Context, treeUri: Uri): String? {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null
        val docUri = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        }.getOrNull() ?: return null
        return runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: folderDisplayName(docId).takeIf { it.isNotEmpty() }
    }

    fun specFromTreeUri(
        context: Context,
        treeUri: Uri,
        requestedName: String? = null,
        entryCount: Int? = null,
        existingLinks: Set<String> = emptySet()
    ): FolderLinkResult = buildSpec(
        sourceUri = treeUri.toString(),
        sourceDocId = null,
        displayName = displayNameForTreeUri(context, treeUri),
        requestedName = requestedName,
        entryCount = entryCount,
        existingLinks = existingLinks
    )
}
