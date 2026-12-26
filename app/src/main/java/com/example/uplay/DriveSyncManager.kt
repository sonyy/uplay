package com.example.uplay

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.text.buildString

data class SyncReport(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val deletedLocal: Int = 0,
    val deletedRemote: Int = 0,
    val scannedLocal: Int = 0,
    val scannedRemote: Int = 0,
    val errors: List<String> = emptyList()
) {
    val total get() = uploaded + downloaded + deletedLocal + deletedRemote
    fun summary(): String {
        val details = mutableListOf<String>()
        if (uploaded > 0) details.add("upload: $uploaded file (lokal -> GDrive)")
        if (downloaded > 0) details.add("download: $downloaded file (GDrive -> lokal)")
        if (deletedLocal > 0) details.add("hapus lokal: $deletedLocal file")
        if (deletedRemote > 0) details.add("hapus GDrive: $deletedRemote file")
        val actionText = if (details.isEmpty()) "Semua file sudah sinkron (0 berubah)" else details.joinToString(", ")
        return "$actionText (lokal: ${scannedLocal}, GDrive: ${scannedRemote})"
    }
}

object DriveSyncTarget {
    fun remoteFolderId(
        localFolderCount: Int,
        driveRootId: String,
        folderDisplayName: String,
        ensureSubfolder: (String, String) -> String
    ): String {
        return if (localFolderCount <= 1) driveRootId
        else ensureSubfolder(driveRootId, folderDisplayName.ifBlank { "UplaySync" })
    }
}

class DriveSyncManager(private val context: Context) {
    // Fallback IPs for Google hosts used by the Drive API. Used only when both
    // Dns.SYSTEM.lookup and InetAddress.getAllByName fail (e.g. emulator/device
    // whose system resolver cannot resolve googleapis.com even though the device
    // can reach other internet hosts). Avoids silent sync failure such as
    // "returned no addresses for www.googleapis.com".
    private val googleDnsFallback = mapOf(
        "www.googleapis.com" to arrayOf(
            "172.217.112.4","172.217.113.4","172.217.114.4","172.217.115.4",
            "172.217.116.4","172.217.117.4","172.217.118.4","172.217.119.4"
        ),
        "oauth2.googleapis.com" to arrayOf("172.217.194.95"),
        "drive.googleapis.com" to arrayOf(
            "172.217.112.4","172.217.113.4","172.217.114.4","172.217.115.4",
            "172.217.116.4","172.217.117.4","172.217.118.4","172.217.119.4"
        )
    )

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                googleDnsFallback[hostname]?.let { ips ->
                    try {
                        val resolved = Dns.SYSTEM.lookup(hostname)
                        if (resolved.isNotEmpty()) return resolved
                    } catch (_: Exception) {}
                    try {
                        return ips.map { java.net.InetAddress.getByAddress(hostname, java.net.InetAddress.getByName(it).address) }.toList()
                    } catch (_: Exception) {}
                }
                return try {
                    Dns.SYSTEM.lookup(hostname)
                } catch (_: Exception) {
                    try {
                        InetAddress.getAllByName(hostname).toList()
                    } catch (_: Exception) {
                        googleDnsFallback[hostname]?.let { ips ->
                            return ips.map { java.net.InetAddress.getByAddress(hostname, java.net.InetAddress.getByName(it).address) }.toList()
                        }
                        throw UnknownHostException("No address found for $hostname")
                    }
                }
            }
        })
        .build()

    private val TAG = "DriveSync"

    suspend fun syncAll(token: String, progress: ((String) -> Unit)? = null): SyncReport = withContext(Dispatchers.IO) {
        var up = 0; var down = 0; var delL = 0; var delR = 0; var scanL = 0; var scanR = 0
        val errs = mutableListOf<String>()
        val folders = DriveSyncPrefs.localFolders(context)
        if (folders.isEmpty()) return@withContext SyncReport(errors = listOf("Tidak ada folder lokal yang dipilih"))
        val rootId = DriveSyncPrefs.driveRootId(context)

        for ((i, folder) in folders.withIndex()) {
            try {
                val pair = syncOneFolder(token, folder, rootId, i, folders.size, progress)
                up += pair.uploaded; down += pair.downloaded; delL += pair.deletedLocal; delR += pair.deletedRemote
                scanL += pair.scannedLocal; scanR += pair.scannedRemote
                errs.addAll(pair.errors)
            } catch (e: Exception) {
                Log.w(TAG, "sync folder ${folder.displayName} failed", e)
                errs.add("${folder.displayName}: ${e.message}")
            }
        }
        val report = SyncReport(up, down, delL, delR, scanL, scanR, errs)
        DriveSyncPrefs.setLastSync(context, System.currentTimeMillis())
        DriveSyncPrefs.setLastError(context, if (errs.isEmpty()) null else errs.joinToString("; ").take(500))
        if (errs.isNotEmpty()) {
            CrashReporter.send("Drive sync error\n${errs.joinToString("\n")}")
        }
        report
    }

    private fun syncOneFolder(
        token: String,
        folder: SyncFolder,
        driveRootId: String,
        folderIdx: Int,
        totalFolders: Int,
        progress: ((String) -> Unit)?
    ): SyncReport {
        val treeUri = Uri.parse(folder.treeUri)
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return SyncReport(errors = listOf("URI folder tidak valid: ${folder.displayName}"))

        val local = listLocalFiles(treeUri, rootDocId)
        val totalLocalFolders = DriveSyncPrefs.localFolders(context).size
        val remoteFolderId = DriveSyncTarget.remoteFolderId(
            localFolderCount = totalLocalFolders,
            driveRootId = driveRootId,
            folderDisplayName = folder.displayName,
            ensureSubfolder = { parent, name -> ensureRemoteFolder(token, parent, name) }
        )
        val remote = listRemoteFiles(token, remoteFolderId)
        Log.i(TAG, "sync folder=${folder.displayName} local=${local.size} remote=${remote.size} driveRoot=$driveRootId -> $remoteFolderId direct=${totalLocalFolders <= 1}")

        val state = DriveSyncPrefs.loadState(context, folder.treeUri)
        val decisions = DriveSyncPlanner.plan(local, remote, state)

        var up = 0; var down = 0; var delL = 0; var delR = 0
        var processed = 0
        val errs = mutableListOf<String>()
        if (local.isEmpty() && remote.isEmpty()) {
            errs.add("${folder.displayName}: 0 file terbaca (lokal=0, drive=0). Cek folder Drive yg dipilih & isi folder lokal.")
        }

        for (d in decisions) {
            try {
                when (d.action) {
                    SyncAction.UPLOAD -> {
                        val snap = local[d.path] ?: continue
                        val existingId = state[d.path]?.remoteId ?: remote[d.path]?.id
                        val newId = uploadFile(token, remoteFolderId, treeUri, rootDocId, snap, existingId)
                        up++
                        state[d.path] = SyncStateEntry(d.path, snap.size, snap.mtime, newId, snap.mtime, snap.size)
                    }
                    SyncAction.DOWNLOAD -> {
                        val snap = remote[d.path] ?: continue
                        downloadFile(token, treeUri, rootDocId, snap)
                        down++
                        val localSnap = localSnapFromTree(treeUri, rootDocId, d.path)
                        state[d.path] = SyncStateEntry(d.path, localSnap?.size ?: snap.size, localSnap?.mtime ?: snap.mtime, snap.id, snap.mtime, snap.size)
                    }
                    SyncAction.DELETE_LOCAL -> {
                        deleteLocal(treeUri, rootDocId, d.path)
                        delL++
                        state.remove(d.path)
                    }
                    SyncAction.DELETE_REMOTE -> {
                        val rid = state[d.path]?.remoteId ?: remote[d.path]?.id
                        if (rid != null) deleteRemote(token, rid)
                        delR++
                        state.remove(d.path)
                    }
                    SyncAction.NONE -> {
                        // refresh state ids if missing
                        val l = local[d.path]; val r = remote[d.path]
                        if (l != null && r != null) {
                            state[d.path] = SyncStateEntry(d.path, l.size, l.mtime, r.id ?: state[d.path]?.remoteId, r.mtime, r.size)
                        } else if (l == null && r == null) {
                            state.remove(d.path)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "action ${d.action} ${d.path} failed", e)
                errs.add("${d.path}: ${e.message}")
            }
            processed++
            progress?.invoke(driveSyncSummary(up, down, delL, delR, local.size + remote.size))
        }
        DriveSyncPrefs.saveState(context, folder.treeUri, state)
        return SyncReport(up, down, delL, delR, local.size, remote.size, errs)
    }

    private fun driveSyncSummary(up: Int, down: Int, delL: Int, delR: Int, scanned: Int): String {
        return buildString {
            appendLine("lokal ke drive : $up")
            appendLine("drive ke local : $down")
            appendLine("lokal deleted: $delL")
            appendLine("drive deleted : $delR")
            appendLine("total synced: ${up + down + delL + delR}")
            appendLine("total files scanned: $scanned")
        }
    }

    // ---- local (SAF) ----

    private data class DocInfo(val id: String, val name: String, val mime: String, val size: Long, val mtime: Long, val isDir: Boolean)

    private fun listChildren(treeUri: Uri, parentDocId: String): List<DocInfo> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val out = mutableListOf<DocInfo>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idI = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameI = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeI = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeI = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modI = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (c.moveToNext()) {
                    val id = if (idI >= 0) c.getString(idI) else continue
                    val name = if (nameI >= 0) c.getString(nameI) ?: continue else continue
                    val mime = if (mimeI >= 0) c.getString(mimeI) ?: "" else ""
                    val size = if (sizeI >= 0) c.getLong(sizeI) else 0L
                    val mtime = if (modI >= 0) c.getLong(modI) else 0L
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    out.add(DocInfo(id, name, mime, size, mtime, isDir))
                }
            }
        }
        return out
    }

    private fun listLocalFiles(treeUri: Uri, rootDocId: String): Map<String, FileSnap> {
        val out = LinkedHashMap<String, FileSnap>()
        fun walk(parentId: String, prefix: String) {
            for (child in listChildren(treeUri, parentId)) {
                if (child.name.startsWith(".")) continue
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDir) walk(child.id, rel)
                else out[rel] = FileSnap(rel, child.size, child.mtime, child.id)
            }
        }
        walk(rootDocId, "")
        return out
    }

    private fun localSnapFromTree(treeUri: Uri, rootDocId: String, relPath: String): FileSnap? {
        val parts = relPath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var parent = rootDocId
        var info: DocInfo? = null
        for ((idx, part) in parts.withIndex()) {
            val kids = listChildren(treeUri, parent)
            val match = kids.firstOrNull { it.name == part } ?: return null
            info = match
            if (idx < parts.lastIndex) {
                if (!match.isDir) return null
                parent = match.id
            }
        }
        val i = info ?: return null
        return FileSnap(relPath, i.size, i.mtime, i.id)
    }

    private fun ensureLocalDirs(treeUri: Uri, rootDocId: String, relDir: String): String {
        if (relDir.isBlank()) return rootDocId
        var parent = rootDocId
        for (seg in relDir.split('/').filter { it.isNotEmpty() }) {
            val kids = listChildren(treeUri, parent)
            val existing = kids.firstOrNull { it.name == seg && it.isDir }
            parent = if (existing != null) existing.id else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parent)
                val created = DocumentsContract.createDocument(context.contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, seg)
                    ?: throw IllegalStateException("Gagal buat folder lokal: $seg")
                DocumentsContract.getDocumentId(created)
            }
        }
        return parent
    }

    private fun deleteLocal(treeUri: Uri, rootDocId: String, relPath: String) {
        val snap = localSnapFromTree(treeUri, rootDocId, relPath) ?: return
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, snap.id!!)
        DocumentsContract.deleteDocument(context.contentResolver, docUri)
    }

    // ---- Drive REST ----

    private fun authReq(token: String, url: String): Request.Builder =
        Request.Builder().url(url).addHeader("Authorization", "Bearer $token")

    private fun ensureRemoteFolder(token: String, parentId: String, name: String): String {
        val q = "name='${esc(name)}' and '${esc(parentId)}' in parents and mimeType='application/vnd.google-apps.folder' and trashed=false"
        val url = "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&fields=files(id,name)&pageSize=10&supportsAllDrives=true&includeItemsFromAllDrives=true"
        http.newCall(authReq(token, url).get().build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Drive list folder gagal: ${resp.code} $body")
            val files = JSONObject(body).optJSONArray("files")
            if (files != null && files.length() > 0) return files.getJSONObject(0).getString("id")
        }
        val meta = JSONObject().put("name", name).put("mimeType", "application/vnd.google-apps.folder")
            .put("parents", org.json.JSONArray().put(parentId))
        val req = authReq(token, "https://www.googleapis.com/drive/v3/files?supportsAllDrives=true")
            .post(meta.toString().toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Drive create folder gagal: ${resp.code} $body")
            return JSONObject(body).getString("id")
        }
    }

    fun listFolders(token: String, parentId: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var pageToken: String? = null
        do {
            val q = "'${esc(parentId)}' in parents and mimeType='application/vnd.google-apps.folder' and trashed=false"
            var url = "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&fields=nextPageToken,files(id,name)&pageSize=200&orderBy=name&supportsAllDrives=true&includeItemsFromAllDrives=true"
            if (pageToken != null) url += "&pageToken=${enc(pageToken)}"
            http.newCall(authReq(token, url).get().build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("Gagal ambil folder Drive: ${resp.code} $body")
                val obj = JSONObject(body)
                val files = obj.optJSONArray("files")
                if (files != null) {
                    for (i in 0 until files.length()) {
                        val f = files.getJSONObject(i)
                        val name = f.optString("name").trim()
                        val id = f.optString("id").trim()
                        if (name.isNotEmpty() && id.isNotEmpty()) out.add(id to name)
                    }
                }
                pageToken = obj.optString("nextPageToken").takeIf { it.isNotBlank() && it != "null" }
            }
        } while (pageToken != null)
        return out.sortedBy { it.second.lowercase() }
    }

    private fun listRemoteFiles(token: String, folderId: String): Map<String, FileSnap> {
        val out = LinkedHashMap<String, FileSnap>()
        fun walk(parentId: String, prefix: String) {
            var pageToken: String? = null
            do {
                val q = "'${esc(parentId)}' in parents and trashed=false"
                var url = "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&fields=nextPageToken,files(id,name,mimeType,size,modifiedTime)&pageSize=1000&supportsAllDrives=true&includeItemsFromAllDrives=true"
                if (pageToken != null) url += "&pageToken=${enc(pageToken)}"
                http.newCall(authReq(token, url).get().build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) throw IllegalStateException("Drive list gagal: ${resp.code} $body")
                    val obj = JSONObject(body)
                    val files = obj.optJSONArray("files")
                    if (files != null) {
                        for (i in 0 until files.length()) {
                            val f = files.getJSONObject(i)
                            val name = f.optString("name")
                            if (name.isBlank() || name.startsWith(".")) continue
                            val id = f.optString("id")
                            val mime = f.optString("mimeType")
                            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                            if (mime == "application/vnd.google-apps.folder") {
                                walk(id, rel)
                            } else {
                                val size = f.optString("size").toLongOrNull() ?: 0L
                                val mtime = parseRfc3339(f.optString("modifiedTime"))
                                out[rel] = FileSnap(rel, size, mtime, id)
                            }
                        }
                    }
                    pageToken = obj.optString("nextPageToken").takeIf { it.isNotBlank() && it != "null" }
                }
            } while (pageToken != null)
        }
        walk(folderId, "")
        return out
    }

    private fun uploadFile(token: String, remoteFolderId: String, treeUri: Uri, rootDocId: String, local: FileSnap, existingId: String?): String {
        val localDoc = localSnapFromTree(treeUri, rootDocId, local.path) ?: throw IllegalStateException("File lokal hilang: ${local.path}")
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, localDoc.id!!)
        val mime = guessMime(local.path)

        return if (existingId != null) {
            val reqBody = context.contentResolver.openInputStream(docUri)?.use { inp ->
                inp.readBytes().toRequestBody(mime.toMediaTypeOrNull())
            } ?: throw IllegalStateException("Tidak bisa buka file lokal: ${local.path}")

            val req = authReq(token, "https://www.googleapis.com/upload/drive/v3/files/${enc(existingId)}?uploadType=media&supportsAllDrives=true")
                .patch(reqBody).build()
            http.newCall(req).execute().use { resp ->
                val b = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("Upload(update) gagal: ${resp.code} $b")
                JSONObject(b).optString("id").ifBlank { existingId }
            }
        } else {
            val fileBytes = context.contentResolver.openInputStream(docUri)?.use { inp ->
                inp.readBytes()
            } ?: throw IllegalStateException("Tidak bisa buka file lokal: ${local.path}")

            val boundary = "uplay_sync_${System.currentTimeMillis()}"
            val meta = JSONObject().put("name", local.path.substringAfterLast('/'))
                .put("parents", org.json.JSONArray().put(remoteFolderId))
            val metaPart = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${meta}\r\n"
            val mediaHeader = "--$boundary\r\nContent-Type: $mime\r\n\r\n"
            val end = "\r\n--$boundary--"
            val bytes = metaPart.toByteArray() + mediaHeader.toByteArray() + fileBytes + end.toByteArray()
            val req = authReq(token, "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&supportsAllDrives=true&fields=id")
                .post(bytes.toRequestBody("multipart/related; boundary=$boundary".toMediaTypeOrNull()))
                .build()
            http.newCall(req).execute().use { resp ->
                val b = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("Upload gagal: ${resp.code} $b")
                JSONObject(b).getString("id")
            }
        }
    }

    private fun downloadFile(token: String, treeUri: Uri, rootDocId: String, remote: FileSnap) {
        val fileId = remote.id ?: throw IllegalStateException("Remote id kosong: ${remote.path}")
        val dir = remote.path.substringBeforeLast('/', "")
        val name = remote.path.substringAfterLast('/')
        val parentDocId = ensureLocalDirs(treeUri, rootDocId, dir)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)

        val mime = guessMime(name)
        val existing = listChildren(treeUri, parentDocId).firstOrNull { it.name == name && !it.isDir }
        val targetUri = if (existing != null) {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, existing.id)
        } else {
            DocumentsContract.createDocument(context.contentResolver, parentUri, mime, name)
                ?: throw IllegalStateException("Gagal buat file lokal: ${remote.path}")
        }

        val tmp = DocumentsContract.createDocument(context.contentResolver, parentUri, mime, "$name.tmp")
            ?: throw IllegalStateException("Gagal buat file sementara: ${remote.path}")
        try {
            val req = authReq(token, "https://www.googleapis.com/drive/v3/files/${enc(fileId)}?alt=media&supportsAllDrives=true").get().build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Download gagal: ${resp.code}")
                val body = resp.body ?: throw IllegalStateException("Body kosong")
                context.contentResolver.openOutputStream(tmp, "w")?.use { out ->
                    BufferedOutputStream(out).use { bos ->
                        body.byteStream().use { inp -> inp.copyTo(bos) }
                        bos.flush()
                    }
                } ?: throw IllegalStateException("Tidak bisa tulis file lokal: ${remote.path}")
            }
            if (existing != null) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, targetUri) }
            }
            val renamed = runCatching {
                DocumentsContract.renameDocument(context.contentResolver, tmp, name)
            }.getOrNull()
            if (renamed == null) {
                context.contentResolver.openInputStream(tmp)?.use { inp ->
                    context.contentResolver.openOutputStream(targetUri, "w")?.use { out ->
                        inp.copyTo(out)
                        out.flush()
                    } ?: throw IllegalStateException("Tidak bisa tulis file lokal: ${remote.path}")
                } ?: throw IllegalStateException("Tidak bisa baca file sementara: ${remote.path}")
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, tmp) }
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, tmp) }
            throw e
        }
    }

    private fun deleteRemote(token: String, fileId: String) {
        val req = authReq(token, "https://www.googleapis.com/drive/v3/files/${enc(fileId)}?supportsAllDrives=true").delete().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 404) {
                val b = resp.body?.string().orEmpty()
                throw IllegalStateException("Delete remote gagal: ${resp.code} $b")
            }
        }
    }

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("'", "\\'")
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun guessMime(name: String): String {
        val n = name.lowercase()
        return when {
            n.endsWith(".mp3") -> "audio/mpeg"
            n.endsWith(".m4a") -> "audio/mp4"
            n.endsWith(".wav") -> "audio/wav"
            n.endsWith(".flac") -> "audio/flac"
            n.endsWith(".mp4") -> "video/mp4"
            n.endsWith(".mkv") -> "video/x-matroska"
            n.endsWith(".webm") -> "video/webm"
            n.endsWith(".jpg") || n.endsWith(".jpeg") -> "image/jpeg"
            n.endsWith(".png") -> "image/png"
            n.endsWith(".json") -> "application/json"
            n.endsWith(".txt") -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    private fun parseRfc3339(s: String?): Long {
        if (s.isNullOrBlank()) return 0L
        return runCatching {
            java.time.Instant.parse(s).toEpochMilli()
        }.getOrElse {
            // fallback rough parse
            runCatching {
                val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
                fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
                fmt.parse(s)?.time ?: 0L
            }.getOrDefault(0L)
        }
    }
}
