package com.example.uplay

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.uplay.download.SaveFolder
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.preferOriginalLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.max

object TxtBatchImporter {
    data class Status(
        val running: Boolean = false,
        val total: Int = 0,
        val done: Int = 0,
        val current: String = "",
        val message: String = "Idle",
        val errors: List<String> = emptyList()
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var cancelRequested = false

    fun cancel() { cancelRequested = true }

    fun start(context: Context, txtUri: Uri, destTreeUri: Uri?) {
        if (_status.value.running) return
        cancelRequested = false
        val app = context.applicationContext
        scope.launch {
            _status.value = Status(running = true, message = "Membaca file TXT...")
            val errors = mutableListOf<String>()
            try {
                val items = parseTxt(app, txtUri)
                if (items.isEmpty()) {
                    _status.value = Status(running = false, message = "File TXT kosong / tidak terbaca")
                    return@launch
                }
                var done = 0
                for ((index, item) in items.withIndex()) {
                    if (cancelRequested) {
                        errors.add("Dibatalkan oleh pengguna pada item ${index + 1}/${items.size}")
                        break
                    }
                    _status.value = Status(running = true, total = items.size, done = done, current = item.title, message = "(${index + 1}/${items.size}) Cari: ${item.title}", errors = errors.toList())
                    try {
                        processOne(app, item, destTreeUri)
                    } catch (e: Exception) {
                        val msg = "${item.relativePath}: ${e.message ?: e.toString()}"
                        errors.add(msg)
                        CrashLogger.log(app, e, "txt-batch-import ${item.relativePath}")
                    }
                    done++
                    _status.value = Status(running = true, total = items.size, done = done, current = item.title, message = "(${done}/${items.size}) Selesai: ${item.title}", errors = errors.toList())
                }
                val finalMsg = if (cancelRequested) "Dibatalkan. Berhasil ${done - errors.count { !it.startsWith("Dibatalkan") }}/${items.size}."
                    else "Selesai. Berhasil ${items.size - errors.size}/${items.size}, gagal ${errors.size}."
                _status.value = Status(running = false, total = items.size, done = done, current = "", message = finalMsg, errors = errors.toList())
            } catch (e: Exception) {
                CrashLogger.log(app, e, "txt-batch-import")
                _status.value = Status(running = false, message = "Gagal: ${e.message ?: e}", errors = listOf(e.message ?: e.toString()))
            }
        }
    }

    data class Item(val relativeDir: String, val fileName: String, val title: String, val relativePath: String)

    private fun parseTxt(context: Context, uri: Uri): List<Item> {
        val out = mutableListOf<Item>()
        val seen = HashSet<String>()
        context.contentResolver.openInputStream(uri)?.use { ins ->
            BufferedReader(InputStreamReader(ins, Charsets.UTF_8)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    var raw = line ?: continue
                    raw = raw.trim().trim('\uFEFF', '\u200B')
                    if (raw.isBlank()) continue
                    val normalized = raw.replace('\\', '/')
                    if (!seen.add(normalized.lowercase(Locale.ROOT))) continue
                    val slash = normalized.lastIndexOf('/')
                    val dir = if (slash >= 0) normalized.substring(0, slash).trim('/') else ""
                    val fileName = if (slash >= 0) normalized.substring(slash + 1) else normalized
                    if (fileName.isBlank()) continue
                    val title = stripAudioExt(fileName).trim()
                    if (title.isBlank()) continue
                    out.add(Item(relativeDir = dir, fileName = fileName, title = title, relativePath = normalized))
                }
            }
        }
        return out
    }

    private fun stripAudioExt(name: String): String {
        val lower = name.lowercase(Locale.ROOT)
        val exts = listOf(".mp3", ".m4a", ".webm", ".opus", ".ogg", ".wav", ".flac", ".aac")
        for (ext in exts) if (lower.endsWith(ext)) return name.substring(0, name.length - ext.length)
        return name
    }

    private fun processOne(app: Context, item: Item, destTreeUri: Uri?) {
        // Skip if already exists at destination (best-effort)
        if (destTreeUri != null && existsInDest(app, destTreeUri, item.relativeDir, ensureMp3Name(item.fileName))) {
            return
        }

        Extractor.init(app)
        val chosen = findBestMatch(item.title)
            ?: throw IllegalStateException("Tidak ditemukan hasil YouTube untuk '${item.title}'")
        val stream = Extractor.getStream(chosen.url)
        val audio = preferOriginalLanguage(stream.audios)
            ?: stream.audios.maxByOrNull { it.bitrate }
            ?: throw IllegalStateException("Tidak ada stream audio untuk '${item.title}'")

        val url = audio.url ?: throw IllegalStateException("URL audio kosong")
        val tmp = downloadToTemp(app, url, item.title)
        try {
            val outNameBase = stripAudioExt(item.fileName).ifBlank { item.title }.trim()
            val saved = convertAndSave(app, tmp, outNameBase, item.relativeDir, destTreeUri)
            // best-effort: also make a local file discoverable by MediaScanner? not necessary.
            if (!saved.exists() || saved.length() <= 0L) throw IllegalStateException("File hasil kosong")
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun existsInDest(context: Context, treeUri: Uri, relativeDir: String, fileName: String): Boolean {
        return try {
            val base = SaveFolder.folderFor(context, treeUri, null) ?: return false
            var cur = base
            val rel = relativeDir.replace('\\', '/').trim('/').takeIf { it.isNotBlank() }
            if (rel != null) {
                for (part in rel.split('/')) {
                    val name = part.trim().takeIf { it.isNotEmpty() } ?: continue
                    val next = cur.findFile(name) ?: return false
                    if (!next.isDirectory) return false
                    cur = next
                }
            }
            val f = cur.findFile(fileName) ?: return false
            f.exists() && f.length() > 0L
        } catch (_: Exception) { false }
    }

    private fun ensureMp3Name(name: String): String {
        val base = stripAudioExt(name).trim().ifBlank { name.trim() }
        return "$base.mp3"
    }

    private fun findBestMatch(targetTitle: String): com.example.uplay.extractor.VideoItem? {
        val normTarget = norm(targetTitle)
        // Try a few query variants; exact filename (without ext) is primary.
        val queries = listOf(targetTitle, "$targetTitle audio", "$targetTitle lyrics").distinct()
        val candidates = mutableListOf<com.example.uplay.extractor.VideoItem>()
        for (q in queries) {
            val res = runCatching { Extractor.search(q, null).items }.getOrNull().orEmpty()
            for (it in res) {
                if (candidates.none { c -> c.url == it.url }) candidates.add(it)
            }
            // if exact found, stop early
            if (candidates.any { norm(it.name) == normTarget }) break
        }
        if (candidates.isEmpty()) return null
        // 1) exact normalized title match
        val exact = candidates.firstOrNull { norm(it.name) == normTarget }
        if (exact != null) return exact
        // 2) exact-ish: target contained as full phrase or vice versa with strong score
        val scored = candidates.map { it to similarity(normTarget, norm(it.name)) }.sortedByDescending { it.second }
        val best = scored.firstOrNull() ?: return null
        // require a minimal similarity to avoid random picks
        return if (best.second >= 0.35) best.first else candidates.firstOrNull()
    }

    private fun norm(s: String): String {
        var x = s.lowercase(Locale.ROOT).trim()
        x = x.replace('\u3000', ' ')
        x = x.replace(Regex("\\[[^\\]]*\\]"), " ")
        x = x.replace(Regex("\\([^)]*\\)"), " ")
        x = x.replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        x = x.replace(Regex("\\s+"), " ").trim()
        return x
    }

    private fun similarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        if (a.contains(b) || b.contains(a)) return 0.92
        val ta = a.split(' ').filter { it.length > 1 }.toSet()
        val tb = b.split(' ').filter { it.length > 1 }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.intersect(tb).size.toDouble()
        val union = ta.union(tb).size.toDouble()
        val jaccard = if (union == 0.0) 0.0 else inter / union
        val bonus = if (ta.firstOrNull() != null && tb.firstOrNull() != null && ta.first() == tb.first()) 0.05 else 0.0
        return (jaccard + bonus).coerceIn(0.0, 1.0)
    }

    private fun downloadToTemp(app: Context, url: String, title: String): File {
        val safe = title.replace(Regex("[^a-zA-Z0-9._-]+"), "_").take(60).ifBlank { "audio" }
        val tmp = File(app.cacheDir, "batch_${System.currentTimeMillis()}_$safe.bin")
        val req = okhttp3.Request.Builder()
            .url(url)
            .header("User-Agent", AudioCache.USER_AGENT)
            .header("Referer", "https://www.youtube.com/")
            .header("Origin", "https://www.youtube.com")
            .header("Accept", "*/*")
            .build()
        AudioCache.httpClient().newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("Body kosong")
            tmp.outputStream().use { out ->
                body.byteStream().use { inp -> inp.copyTo(out) }
            }
        }
        if (!tmp.exists() || tmp.length() <= 0L) throw IllegalStateException("Download kosong")
        return tmp
    }

    private fun convertAndSave(app: Context, src: File, outBase: String, relativeDir: String, destTreeUri: Uri?): File {
        val display = "$outBase.mp3"
        val save: (File, String) -> File = { tmpMp3, base ->
            if (destTreeUri != null) {
                SaveFolder.writeToTreeRelative(app, destTreeUri, relativeDir, tmpMp3, "$base.mp3", "audio/mpeg")
            } else {
                // fallback to global SaveFolder; respect relativeDir by creating subdir under legacy path when possible
                val custom = SettingsActivity.getSavePathUri(app)
                if (custom != null) {
                    SaveFolder.writeToTreeRelative(app, custom, relativeDir, tmpMp3, "$base.mp3", "audio/mpeg")
                } else {
                    // no SAF: write to default Downloads/Uplay/<relativeDir>
                    val root = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Uplay")
                    val dir = if (relativeDir.isBlank()) root else File(root, relativeDir)
                    if (!dir.exists()) dir.mkdirs()
                    val dest = uniqueFile(dir, "$base.mp3")
                    tmpMp3.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }
                    dest
                }
            }
        }
        return AudioToMp3Converter.convertToMp3(app, src, display, 192, onProgress = { /* no-op */ }, save = save)
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists() && i < 5000) { candidate = File(dir, "$base ($i)$ext"); i++ }
        return candidate
    }
}
