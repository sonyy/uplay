package com.example.uplay.download

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.uplay.SettingsActivity
import java.io.File
import java.io.FileInputStream
import java.io.IOException

// Writes finished files into user-chosen folder (SAF tree URI) exactly as picked.
// Folder can be anywhere (e.g. /Music, /Download/music/Uplay) — never re-rooted under Download.
object SaveFolder {

    fun write(
        context: Context,
        src: File,
        displayName: String,
        mimeType: String
    ): File {
        val treeUri: Uri? = SettingsActivity.getSavePathUri(context)
        if (treeUri != null) {
            try {
                return writeViaSaf(context, treeUri, src, displayName, mimeType)
            } catch (e: Exception) {
                // fall through to MediaStore defaults if grant expired / non-primary volume
                android.util.Log.w("SaveFolder", "SAF write gagal, fallback MediaStore: ${e.message}")
            }
        }
        return MediaStoreSaver.writeDefault(context, src, displayName, mimeType)
    }

    /**
     * Write into a specific SAF tree root, creating nested relative dirs (e.g. "Anime & Japanese").
     * Returns absolute-like File path when resolvable.
     */
    fun writeToTreeRelative(
        context: Context,
        treeUri: Uri,
        relativeDir: String?,
        src: File,
        displayName: String,
        mimeType: String
    ): File {
        return writeViaSaf(context, treeUri, src, displayName, mimeType, null, relativeDir)
    }

    /**
     * Write into a specific playlist's folder tree (folder-linked playlists).
     * Returns the written file's content URI string for the entry's localUri,
     * or a plain path when the tree resolves to a real file.
     */
    fun writeToTree(
        context: Context,
        treeUri: Uri,
        src: File,
        displayName: String,
        mimeType: String,
        docId: String? = null
    ): String {
        val written = writeViaSaf(context, treeUri, src, displayName, mimeType, docId)
        return written.absolutePath
    }

    private fun writeViaSaf(
        context: Context,
        treeUri: Uri,
        src: File,
        displayName: String,
        mimeType: String,
        docId: String? = null,
        relativeDir: String? = null
    ): File {
        val resolver: ContentResolver = context.contentResolver
        val base = folderFor(context, treeUri, docId)
            ?: throw IOException("Folder pilihan tidak terbaca")
        val root = ensureSubDirs(base, relativeDir)
        val safeName = sanitize(displayName)

        // unique name: "name (1).ext" if exists
        var candidate = safeName
        var i = 1
        while (root.findFile(candidate) != null && i < 5000) {
            candidate = uniqueName(safeName, i)
            i++
        }
        val created = root.createFile(mimeType, candidate)
            ?: throw IOException("Gagal membuat file di folder pilihan")

        resolver.openOutputStream(created.uri, "w")?.use { out ->
            FileInputStream(src).use { inp ->
                val copied = inp.copyTo(out)
                if (copied <= 0L) throw IOException("Gagal menulis file (0 bytes)")
            }
            out.flush()
        } ?: throw IOException("Output stream null")

        val rel = if (!docId.isNullOrBlank()) {
            val r = docId.substringAfter("primary:", "").trim('/')
            if (r.isBlank()) relativePathOfTree(treeUri) else r
        } else relativePathOfTree(treeUri)
        val relFull = listOfNotNull(rel?.trim('/')?.takeIf { it.isNotBlank() }, relativeDir?.trim('/')?.takeIf { it.isNotBlank() })
            .joinToString("/")
        val fallbackDir = if (relFull.isBlank()) android.os.Environment.getExternalStorageDirectory()
            else java.io.File(android.os.Environment.getExternalStorageDirectory(), relFull)
        return localFileForTree(context, treeUri, candidate, relativeDir)
            ?: java.io.File(fallbackDir, candidate)
    }

    private fun ensureSubDirs(root: DocumentFile, relativeDir: String?): DocumentFile {
        val rel = relativeDir?.replace('\\', '/')?.trim('/')?.takeIf { it.isNotBlank() } ?: return root
        var cur = root
        for (part in rel.split('/')) {
            val name = part.trim().takeIf { it.isNotEmpty() } ?: continue
            val existing = cur.findFile(name)
            cur = if (existing != null && existing.isDirectory) existing
            else cur.createDirectory(name) ?: throw IOException("Gagal membuat folder: $name")
        }
        return cur
    }

    // Best-effort physical File for a SAF-created file (for history "open file" action).
    // Falls back to a constructed primary-storage path; the SAF uri contents are authoritative.
    fun localFileForTree(context: Context, treeUri: Uri, fileName: String, relativeDir: String? = null): File? {
        val rel = relativePathOfTree(treeUri) ?: return null
        val relFull = listOfNotNull(rel.trim('/').takeIf { it.isNotBlank() }, relativeDir?.trim('/')?.takeIf { it.isNotBlank() }).joinToString("/")
        val root = android.os.Environment.getExternalStorageDirectory()
        val dir = if (relFull.isBlank()) root else File(root, relFull)
        val f = File(dir, fileName)
        return if (f.exists() && f.length() > 0L) f else f
    }

    // Resolve the target folder DocumentFile for a tree URI, optionally narrowed to a
    // subfolder identified by its document id (folder-linked sub-playlists).
    fun folderFor(context: Context, treeUri: Uri, docId: String?): DocumentFile? {
        if (docId.isNullOrBlank()) return DocumentFile.fromTreeUri(context, treeUri)
        return runCatching {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            DocumentFile.fromSingleUri(context, docUri)
        }.getOrNull() ?: DocumentFile.fromTreeUri(context, treeUri)
    }

    // "Music/MyUplay" for primary:Music/MyUplay ; "" for primary root ; null for non-primary volumes.
    fun relativePathOfTree(treeUri: Uri): String? {
        return try {
            val treeId = DocumentsContract.getTreeDocumentId(treeUri)
            if (treeId.startsWith("primary:")) treeId.substringAfter("primary:").trim('/') else null
        } catch (_: Exception) {
            null
        }
    }

    // RELATIVE_PATH value for MediaStore relative to storage root (no Download/ prefix).
    // e.g. picked /Music -> "Music"; picked /Download/music/Uplay -> "Download/music/Uplay".
    // Default (no custom folder) -> "Download/Uplay".
    fun mediaStoreRelativePath(context: Context): String {
        val uri = SettingsActivity.getSavePathUri(context)
        if (uri != null) {
            val rel = relativePathOfTree(uri)
            if (!rel.isNullOrBlank()) return rel
        }
        val legacy = SettingsActivity.getSavePathForWrite(context)
        if (legacy != null) {
            val root = android.os.Environment.getExternalStorageDirectory().absolutePath
            val p = legacy.absolutePath
            if (p.startsWith(root)) {
                val rel = p.substring(root.length).trim('/')
                if (rel.isNotBlank()) return rel
            }
        }
        return android.os.Environment.DIRECTORY_DOWNLOADS + "/Uplay"
    }

    private fun resolveDisplayNameFromUri(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(android.provider.MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    private fun uniqueName(name: String, i: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($i)${name.substring(dot)}" else "$name ($i)"
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim()
        val safe = cleaned.ifBlank { "download.bin" }
        return if (safe.length > 120) {
            val dot = safe.lastIndexOf('.')
            if (dot > 0 && dot > safe.length - 12) {
                val ext = safe.substring(dot)
                safe.substring(0, (120 - ext.length).coerceAtLeast(1)) + ext
            } else safe.substring(0, 120)
        } else safe
    }
}

// Default fallback when no custom folder (or SAF unavailable): MediaStore Downloads/Uplay.
object MediaStoreSaver {

    fun writeDefault(context: Context, src: File, displayName: String, mimeType: String): File {
        if (!src.exists() || src.length() <= 0L) throw IOException("File sumber tidak valid (${src.length()} bytes)")
        val safeName = sanitize(displayName)
        val relPath = android.os.Environment.DIRECTORY_DOWNLOADS + "/Uplay"

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, mimeType)
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Gagal membuat file di $relPath")
            try {
                val copied = resolver.openOutputStream(uri, "w").use { out ->
                    val output = out ?: throw IOException("Output stream null")
                    src.inputStream().use { inp -> inp.copyTo(output) }
                }
                try { resolver.openOutputStream(uri, "wa")?.use { it.flush() } } catch (_: Exception) {}
                if (copied <= 0L) throw IOException("Gagal menulis file (0 bytes)")
                values.clear()
                values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)

                val publicFile = File(
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                    "Uplay/$safeName"
                )
                if (publicFile.exists() && publicFile.length() > 0L) return publicFile
                val resolved = resolveName(resolver, uri)
                if (!resolved.isNullOrBlank()) {
                    val byName = File(
                        android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                        "Uplay/$resolved"
                    )
                    if (byName.exists() && byName.length() > 0L) return byName
                    return File("/storage/emulated/0/Download/Uplay/$resolved")
                }
                return publicFile
            } catch (e: Exception) {
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                throw e
            }
        } else {
            val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Uplay")
            if (!dir.exists()) dir.mkdirs()
            val dest = uniqueFile(dir, safeName)
            src.inputStream().use { inp -> java.io.FileOutputStream(dest).use { out -> inp.copyTo(out); out.fd.sync() } }
            if (!dest.exists() || dest.length() <= 0L) throw IOException("Gagal menyimpan file")
            return dest
        }
    }

    private fun resolveName(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(android.provider.MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists() && i < 5000) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim()
        val safe = cleaned.ifBlank { "download.bin" }
        return if (safe.length > 120) {
            val dot = safe.lastIndexOf('.')
            if (dot > 0 && dot > safe.length - 12) {
                val ext = safe.substring(dot)
                safe.substring(0, (120 - ext.length).coerceAtLeast(1)) + ext
            } else safe.substring(0, 120)
        } else safe
    }
}
