package com.example.uplay.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.uplay.R
import com.example.uplay.AudioCache
import com.example.uplay.AudioToMp3Converter
import com.example.uplay.PlaylistEntry
import com.example.uplay.SettingsActivity
import com.example.uplay.extractor.Extractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<String, RunningTask>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_PAUSE -> intent.getStringExtra(EXTRA_ID)?.let { pauseTask(it, "Dijeda") }
            ACTION_RESUME -> intent.getStringExtra(EXTRA_ID)?.let { resumeTask(it) }
            ACTION_CANCEL -> intent.getStringExtra(EXTRA_ID)?.let { cancelTask(it) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun handleStart(intent: Intent) {
        val raw = intent.getStringExtra(EXTRA_TASK_JSON) ?: return
        val task = DownloadTask.fromJson(JSONObject(raw))
        if (running.containsKey(task.id)) return
        val rt = RunningTask(task)
        running[task.id] = rt
        liveIds.add(task.id)
        startForegroundSafe(task)
        scope.launch { runTask(rt) }
    }

    private fun runTask(rt: RunningTask) {
        val task = rt.task
        val appCtx = applicationContext
        val partFile = tempFileFor(appCtx, task)
        var resumeFrom = if (partFile.exists()) partFile.length() else 0L
        val alreadyComplete = partFile.exists() && partFile.length() > 0L &&
            task.totalBytes > 0L && partFile.length() == task.totalBytes
        try {
            task.state = DownloadState.DOWNLOADING
            task.message = "Menyiapkan unduhan..."
            task.updatedAt = System.currentTimeMillis()
            saveAndNotify(task)

            val maxAttempts = 3
            var attempt = 0
            var completedDownload = alreadyComplete

            if (!completedDownload && (task.kind == DownloadKind.AUDIO_ORIGINAL || task.kind == DownloadKind.AUDIO_MP3)) {
                val hasSpecificSelection = task.bitrate > 0 || !task.audioLocale.isNullOrBlank() || !task.audioTrackType.isNullOrBlank()
                if (!hasSpecificSelection) {
                    val playlistEntry = PlaylistEntry(
                        videoUrl = task.videoPageUrl,
                        title = task.title,
                        uploader = task.uploader
                    )
                    AudioCache.existing(appCtx, playlistEntry)?.let { cached ->
                        if (cached.exists() && cached.length() > 0L) {
                            try {
                                cached.copyTo(partFile, overwrite = true)
                                completedDownload = true
                                task.bytesDownloaded = cached.length()
                                task.totalBytes = cached.length()
                                task.message = "Menggunakan cache lokal..."
                                saveAndNotify(task)
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }

            while (attempt < maxAttempts && !completedDownload) {
                attempt++
                val streamUrl = try {
                    resolveSourceUrl(task, attempt)
                } catch (_: Exception) {
                    if (attempt >= maxAttempts) throw IOException("Link unduhan tidak tersedia")
                    continue
                } ?: if (attempt >= maxAttempts) throw IOException("Link unduhan tidak tersedia") else continue
                task.sourceUrl = streamUrl
                saveAndNotify(task)

                if (resumeFrom == 0L) {
                    try {
                        val segmented = SegmentedDownloader(client).download(
                            url = streamUrl,
                            dir = appCtx.cacheDir,
                            baseName = "dl_${task.id}",
                            destPart = partFile,
                            threads = if (Runtime.getRuntime().availableProcessors() >= 6) 8 else 4,
                            isCancelled = { rt.cancelRequested },
                            isPaused = { rt.pauseRequested },
                            onProgress = { dl, tot ->
                                task.bytesDownloaded = dl
                                if (tot > 0) task.totalBytes = tot
                                maybeNotifyProgress(task)
                            }
                        )
                        if (segmented) {
                            task.bytesDownloaded = partFile.length()
                            task.totalBytes = partFile.length()
                            completedDownload = true
                            break
                        }
                    } catch (_: SegmentedDownloader.Paused) {
                        throw PausedDownloadException()
                    } catch (_: SegmentedDownloader.Cancelled) {
                        throw CancelledDownloadException()
                    } catch (_: java.io.IOException) {
                        resumeFrom = if (partFile.exists()) partFile.length() else 0L
                    }
                }

                val requestBuilder = Request.Builder()
                    .url(streamUrl)
                    .header("User-Agent", UA)
                    .header("Accept", "*/*")
                    .header("Accept-Encoding", "identity")
                    .header("Referer", "https://www.youtube.com/")
                    .header("Origin", "https://www.youtube.com")
                if (resumeFrom > 0L) requestBuilder.header("Range", "bytes=$resumeFrom-")
                val request = requestBuilder.build()

                try {
                client.newCall(request).execute().use { response ->
                    if (response.code == 416) {
                        if (task.totalBytes > 0L && partFile.exists() && partFile.length() == task.totalBytes) {
                            completedDownload = true
                        } else {
                            if (partFile.exists()) partFile.delete()
                            resumeFrom = 0L
                            task.message = "Range tidak valid, mencoba ulang..."
                            saveAndNotify(task)
                        }
                        return@use
                    }
                    if (!(response.isSuccessful || response.code == 206)) {
                        throw IOException("HTTP ${response.code} ${response.message}")
                    }
                    val body = response.body ?: throw IOException("Respons kosong")

                    if (response.code == 200 && task.totalBytes > 0L && partFile.exists() && partFile.length() == task.totalBytes) {
                        completedDownload = true
                        return@use
                    }
                    val append = response.code == 206 && resumeFrom > 0L
                    if (!append && partFile.exists()) {
                        partFile.delete()
                        resumeFrom = 0L
                    }
                    if (response.code == 200) {
                        resumeFrom = 0L
                    }
                    val totalFromHeader = body.contentLength()
                    val total = when {
                        response.code == 206 && totalFromHeader > 0 -> resumeFrom + totalFromHeader
                        totalFromHeader > 0 -> totalFromHeader
                        else -> -1L
                    }
                    if (total > 0) task.totalBytes = total
                    task.bytesDownloaded = if (partFile.exists()) partFile.length() else 0L
                    saveAndNotify(task)

                    RandomAccessFile(partFile, "rw").use { raf ->
                        if (append) raf.seek(raf.length()) else raf.setLength(0)
                        body.byteStream().use { input ->
                            val buf = ByteArray(256 * 1024)
                            while (true) {
                                if (rt.cancelRequested) throw CancelledDownloadException()
                                if (rt.pauseRequested) throw PausedDownloadException()
                                val read = input.read(buf)
                                if (read == -1) break
                                raf.write(buf, 0, read)
                                task.bytesDownloaded += read
                                maybeNotifyProgress(task)
                            }
                        }
                    }
                }
                } catch (_: PausedDownloadException) {
                    throw PausedDownloadException()
                } catch (_: CancelledDownloadException) {
                    throw CancelledDownloadException()
                } catch (_: Exception) {
                    resumeFrom = if (partFile.exists()) partFile.length() else 0L
                    task.message = "Koneksi terputus, melanjutkan..."
                    saveAndNotify(task)
                }

                if (completedDownload) break
                if (task.totalBytes > 0 && partFile.length() < task.totalBytes) {
                    resumeFrom = partFile.length()
                    task.message = "Koneksi terputus, melanjutkan..."
                    saveAndNotify(task)
                    continue
                }
                completedDownload = true
            }

            if (!completedDownload) throw IOException("Unduhan tidak selesai")
            if (!partFile.exists() || partFile.length() == 0L) throw IOException("File unduhan kosong")

            val finalFile = if (task.kind == DownloadKind.AUDIO_MP3) {
                task.state = DownloadState.CONVERTING
                task.convertPercent = 0
                task.message = "Mengonversi ke MP3... 0%"
                saveAndNotify(task)
                val out = try {
                    AudioToMp3Converter.convertToMp3(
                        appCtx,
                        partFile,
                        sanitizeBase(task.title),
                        bitrateKbps = 192,
                        onProgress = { p ->
                            if (rt.cancelRequested) throw CancelledDownloadException()
                            if (rt.pauseRequested) throw PausedDownloadException()
                            task.convertPercent = p.percent.coerceIn(0, 100)
                            task.message = p.message
                            val now = System.currentTimeMillis()
                            if (task.convertPercent >= 100 || now - task.updatedAt >= 250) {
                                task.updatedAt = now
                                saveAndNotify(task)
                            }
                        }
                    )
                } catch (e: Exception) {
                    if (e is CancelledDownloadException || e is PausedDownloadException) throw e
                    throw IOException("Konversi gagal, file unduhan utuh. Ketuk Coba lagi untuk melanjutkan konversi tanpa download ulang.", e)
                }
                try { partFile.delete() } catch (_: Exception) {}
                out
            } else if (task.kind == DownloadKind.VIDEO && task.isVideoOnly) {
                task.state = DownloadState.CONVERTING
                task.message = "Mengunduh audio pendamping..."
                saveAndNotify(task)
                val audioPart = companionAudioPartFile(appCtx, task)
                var companionAttempt = 0
                while (true) {
                    companionAttempt++
                    try {
                        ensureCompanionAudio(appCtx, task, audioPart, rt)
                        break
                    } catch (_: PausedDownloadException) {
                        throw PausedDownloadException()
                    } catch (_: CancelledDownloadException) {
                        throw CancelledDownloadException()
                    } catch (_: Exception) {
                        if (companionAttempt >= 3) throw IOException("Mengunduh audio pendamping gagal setelah beberapa kali. File video utuh.")
                        task.companionAudioUrl = ""
                        task.message = "Koneksi terputus, mencoba lagi audio pendamping..."
                        saveAndNotify(task)
                    }
                }
                task.message = "Menggabungkan video dan audio..."
                saveAndNotify(task)
                val muxed = File(appCtx.cacheDir, "mux_${task.id}.${muxOutputSuffix(task)}")
                runCatching { if (muxed.exists()) muxed.delete() }
                try {
                    AvMuxer.muxVideoAudio(partFile, audioPart, muxed, task.formatSuffix)
                } catch (e: Exception) {
                    if (e is CancelledDownloadException) throw e
                    try { if (muxed.exists()) muxed.delete() } catch (_: Exception) {}
                    throw IOException("Menggabungkan audio gagal. File video tidak diubah.", e)
                }
                val out = saveRawToDownloads(appCtx, muxed, task.targetName, task.mimeType)
                try { muxed.delete() } catch (_: Exception) {}
                try { audioPart.delete() } catch (_: Exception) {}
                try { partFile.delete() } catch (_: Exception) {}
                out
            } else {
                val finalName = task.targetName
                val out = saveRawToDownloads(appCtx, partFile, finalName, task.mimeType)
                try { partFile.delete() } catch (_: Exception) {}
                out
            }

            if (!finalFile.exists() || finalFile.length() <= 0L) {
                throw IOException("File hasil tidak ditemukan setelah disimpan")
            }
            task.outputPath = finalFile.absolutePath
            task.message = "Selesai: ${finalFile.absolutePath}"
            task.state = DownloadState.COMPLETED
            task.updatedAt = System.currentTimeMillis()
            saveAndNotify(task, done = true)
            // #7b: downloaded/converted files join MAIN playlist and play like
            // items played straight from search results.
            runCatching {
                com.example.uplay.PlaylistStore.upsertLocalDownload(
                    appCtx,
                    com.example.uplay.PlaylistEntry(
                        videoUrl = task.videoPageUrl,
                        title = task.title,
                        uploader = task.uploader,
                        formatSuffix = task.formatSuffix.ifBlank { null },
                        localPath = finalFile.absolutePath
                    )
                )
            }
        } catch (_: PausedDownloadException) {
            task.state = DownloadState.PAUSED
            task.message = "Dijeda"
            task.updatedAt = System.currentTimeMillis()
            saveAndNotify(task, done = true)
        } catch (_: CancelledDownloadException) {
            cleanupTemp(appCtx, task)
            task.state = DownloadState.CANCELED
            task.message = "Dibatalkan"
            task.bytesDownloaded = 0L
            task.totalBytes = -1L
            task.updatedAt = System.currentTimeMillis()
            saveAndNotify(task, done = true)
        } catch (e: Exception) {
            task.state = DownloadState.FAILED
            task.message = "Gagal: ${e.message?.take(120)}"
            task.updatedAt = System.currentTimeMillis()
            saveAndNotify(task, done = true)
        } finally {
            running.remove(task.id)
            liveIds.remove(task.id)
            if (running.isEmpty()) stopForegroundCompat()
        }
    }

    private fun ensureCompanionAudio(appCtx: Context, task: DownloadTask, dest: File, rt: RunningTask) {
        var url = task.companionAudioUrl
        val destLen = if (dest.exists()) dest.length() else 0L
        if (destLen > 0L && url.isNotBlank() && !com.example.uplay.extractor.isSignedStreamExpired(url, System.currentTimeMillis() / 1000L)) return
        if (destLen > 0L) {
            runCatching { dest.delete() }
        }
        if (url.isBlank() || com.example.uplay.extractor.isSignedStreamExpired(url, System.currentTimeMillis() / 1000L)) {
            val fresh = Extractor.getStream(task.videoPageUrl)
            val pick = com.example.uplay.extractor.pickMuxableCompanionAudio(fresh.audios, task.formatSuffix)
                ?: throw IOException("Tidak ada audio pendamping yang cocok untuk video ini")
            url = pick.url.orEmpty()
            task.companionAudioUrl = url
        }
        if (url.isBlank()) throw IOException("Link audio pendamping tidak tersedia")
        val resumeFromAudio = if (dest.exists()) dest.length() else 0L
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .header("Referer", "https://www.youtube.com/")
            .header("Origin", "https://www.youtube.com")
        if (resumeFromAudio > 0L) requestBuilder.header("Range", "bytes=$resumeFromAudio-")
        val request = requestBuilder.build()
        client.newCall(request).execute().use { response ->
            if (response.code == 416) {
                if (dest.exists() && dest.length() > 0L) return
                throw IOException("HTTP 416 ${response.message}")
            }
            if (!(response.isSuccessful || response.code == 206)) {
                throw IOException("HTTP ${response.code} ${response.message}")
            }
            val body = response.body ?: throw IOException("Respons kosong")
            val expectedTotal = body.contentLength().let { if (it > 0) resumeFromAudio + it else -1L }
            dest.parentFile?.mkdirs()
            val append = response.code == 206 && resumeFromAudio > 0L
            java.io.FileOutputStream(dest, append).use { outFile ->
                body.byteStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (rt.cancelRequested) throw CancelledDownloadException()
                        if (rt.pauseRequested) throw PausedDownloadException()
                        val read = input.read(buf)
                        if (read == -1) break
                        outFile.write(buf, 0, read)
                        val have = resumeFromAudio + outFile.channel.position()
                        task.message = "Mengunduh audio pendamping... ${have / 1024} KB" +
                            if (expectedTotal > 0) " / ${expectedTotal / 1024} KB" else ""
                        val now = System.currentTimeMillis()
                        if (now - task.updatedAt >= 300) {
                            task.updatedAt = now
                            HistoryStore.upsertDownload(appCtx, task)
                        }
                        notifyTask(task)
                    }
                }
            }
            if (expectedTotal > 0 && dest.length() != expectedTotal) {
                throw IOException("File audio pendamping tidak lengkap (${dest.length()}/$expectedTotal)")
            }
        }
        if (!dest.exists() || dest.length() == 0L) throw IOException("File audio pendamping kosong")
    }

    private fun resolveSourceUrl(task: DownloadTask, attempt: Int): String? {
        if (attempt == 1 && task.sourceUrl.isNotBlank()) return task.sourceUrl
        val fresh = Extractor.getStream(task.videoPageUrl)
        return when (task.kind) {
            DownloadKind.VIDEO -> {
                if (task.isVideoOnly && task.companionAudioUrl.isBlank()) {
                    com.example.uplay.extractor.pickMuxableCompanionAudio(fresh.audios, task.formatSuffix)
                        ?.let { task.companionAudioUrl = it.url.orEmpty() }
                }
                val pool = if (task.isVideoOnly) fresh.videoOnly else fresh.progressiveVideos
                pool.firstOrNull {
                    it.quality == task.quality &&
                        it.formatSuffix == task.formatSuffix &&
                        it.height == task.height
                }?.url ?: pool.firstOrNull { it.quality == task.quality }?.url ?: pool.firstOrNull()?.url
            }
            DownloadKind.AUDIO_ORIGINAL, DownloadKind.AUDIO_MP3 -> {
                val all = fresh.audios
                val langPool = all.filter {
                    (task.audioLocale == null || it.locale == task.audioLocale) &&
                        (task.audioTrackType == null || it.trackType == task.audioTrackType)
                }.ifEmpty { all }
                langPool.firstOrNull { it.bitrate == task.bitrate && it.codec == task.codec && it.formatSuffix == task.formatSuffix }?.url
                    ?: langPool.firstOrNull { it.bitrate == task.bitrate && it.codec == task.codec }?.url
                    ?: langPool.firstOrNull { it.bitrate == task.bitrate }?.url
                    ?: langPool.firstOrNull()?.url
            }
        }
    }

    private fun maybeNotifyProgress(task: DownloadTask) {
        val now = System.currentTimeMillis()
        if (now - task.updatedAt < 300) return
        task.updatedAt = now
        task.message = if (task.totalBytes > 0) {
            val pct = ((task.bytesDownloaded * 100) / task.totalBytes).toInt().coerceIn(0, 100)
            "Mengunduh... $pct%"
        } else {
            val mb = task.bytesDownloaded / (1024 * 1024)
            "Mengunduh... ${mb}MB"
        }
        saveAndNotify(task)
    }

    private fun saveAndNotify(task: DownloadTask, done: Boolean = false) {
        HistoryStore.upsertDownload(applicationContext, task)
        notifyTask(task)
        if (done && running.none { it.key != task.id }) {
            // keep service alive only while others run
        }
    }

    private fun notifyTask(task: DownloadTask) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(task.title.take(60))
            .setContentText(task.message.take(120))
            .setOnlyAlertOnce(true)
            .setOngoing(task.state == DownloadState.DOWNLOADING || task.state == DownloadState.CONVERTING || task.state == DownloadState.QUEUED)
            .setContentIntent(mainPendingIntent(task.id))

        val pct = if (task.totalBytes > 0) ((task.bytesDownloaded * 100) / task.totalBytes).toInt().coerceIn(0, 100) else -1
        when (task.state) {
            DownloadState.DOWNLOADING, DownloadState.QUEUED -> {
                if (pct >= 0) builder.setProgress(100, pct, false) else builder.setProgress(0, 0, true)
                builder.addAction(0, "Jeda", actionPending(ACTION_PAUSE, task.id))
                builder.addAction(0, "Batal", actionPending(ACTION_CANCEL, task.id))
            }
            DownloadState.CONVERTING -> {
                if (task.convertPercent >= 0) builder.setProgress(100, task.convertPercent.coerceIn(0, 100), false) else builder.setProgress(0, 0, true)
                builder.addAction(0, "Jeda", actionPending(ACTION_PAUSE, task.id))
                builder.addAction(0, "Batal", actionPending(ACTION_CANCEL, task.id))
            }
            DownloadState.PAUSED -> {
                if (pct >= 0) builder.setProgress(100, pct, false) else builder.setProgress(0, 0, false)
                builder.addAction(0, "Lanjut", actionPending(ACTION_RESUME, task.id))
                builder.addAction(0, "Batal", actionPending(ACTION_CANCEL, task.id))
            }
            DownloadState.FAILED -> {
                builder.setProgress(0, 0, false)
                builder.addAction(0, "Coba lagi", actionPending(ACTION_RESUME, task.id))
            }
            DownloadState.COMPLETED, DownloadState.CANCELED -> builder.setProgress(0, 0, false)
        }
        // Active downloads update the foreground notification itself (id FOREGROUND_ID) so
        // no stale "Menyiapkan..." entry lingers beside the live progress notification.
        // Terminal states post to the task-specific id so stopForegroundCompat() removing
        // FOREGROUND_ID does not erase the final "Selesai"/"Gagal" notification.
        if (task.state == DownloadState.DOWNLOADING || task.state == DownloadState.CONVERTING || task.state == DownloadState.QUEUED) {
            startForeground(FOREGROUND_ID, builder.build())
        } else {
            nm.notify(task.id.hashCode(), builder.build())
        }
    }

    private fun startForegroundSafe(task: DownloadTask) {
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(task.title.take(60))
            .setContentText("Menyiapkan...")
            .setOngoing(true)
            .setContentIntent(mainPendingIntent(task.id))
            .build()
        startForeground(FOREGROUND_ID, notif)
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun pauseTask(id: String, msg: String) {
        val rt = running[id]
        if (rt != null) {
            rt.pauseRequested = true
            rt.task.message = msg
            notifyTask(rt.task)
        } else {
            val task = HistoryStore.getDownloads(applicationContext).firstOrNull { it.id == id } ?: return
            if (task.state == DownloadState.DOWNLOADING || task.state == DownloadState.QUEUED) {
                task.state = DownloadState.PAUSED
                task.message = msg
                task.updatedAt = System.currentTimeMillis()
                HistoryStore.upsertDownload(applicationContext, task)
                notifyTask(task)
            }
        }
    }

    private fun resumeTask(id: String) {
        val existing = running[id]
        if (existing != null) return
        val task = HistoryStore.getDownloads(applicationContext).firstOrNull { it.id == id } ?: return
        if (task.state == DownloadState.COMPLETED || task.state == DownloadState.CANCELED) return
        val pf = tempFileFor(applicationContext, task)
        val complete = pf.exists() && pf.length() > 0L && task.totalBytes > 0L && pf.length() == task.totalBytes
        task.state = if (complete) DownloadState.CONVERTING else DownloadState.QUEUED
        task.convertPercent = if (complete) 0 else -1
        task.message = if (complete) "File utuh, melanjutkan konversi..." else "Menyiapkan ulang..."
        task.updatedAt = System.currentTimeMillis()
        HistoryStore.upsertDownload(applicationContext, task)
        val intent = Intent(this, DownloadService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_TASK_JSON, task.toJson().toString())
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun cancelTask(id: String) {
        val rt = running[id]
        if (rt != null) {
            rt.cancelRequested = true
        } else {
            val task = HistoryStore.getDownloads(applicationContext).firstOrNull { it.id == id } ?: return
            cleanupTemp(applicationContext, task)
            task.state = DownloadState.CANCELED
            task.message = "Dibatalkan"
            task.updatedAt = System.currentTimeMillis()
            HistoryStore.upsertDownload(applicationContext, task)
            notifyTask(task)
        }
    }

    private fun actionPending(action: String, id: String): PendingIntent {
        val intent = Intent(this, DownloadService::class.java).apply {
            this.action = action
            putExtra(EXTRA_ID, id)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getService(this, (action + id).hashCode(), intent, flags)
    }

    private fun mainPendingIntent(taskId: String): PendingIntent {
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            putExtra(EXTRA_ID, taskId)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: Intent()
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(this, taskId.hashCode(), intent, flags)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Download dan konversi media"
            nm.createNotificationChannel(ch)
        }
    }

    private fun cleanupTemp(context: Context, task: DownloadTask) {
        val temp = tempFileFor(context, task)
        val part = File(temp.absolutePath + ".part")
        try { if (part.exists()) part.delete() } catch (_: Exception) {}
        try { if (temp.exists()) temp.delete() } catch (_: Exception) {}
        try { val a = companionAudioPartFile(context, task); if (a.exists()) a.delete() } catch (_: Exception) {}
        try { File(context.cacheDir, "mux_${task.id}.${muxOutputSuffix(task)}").delete() } catch (_: Exception) {}
        try {
            context.cacheDir.listFiles()?.filter { it.name.startsWith("dl_${task.id}.seg") }?.forEach { it.delete() }
        } catch (_: Exception) {}
    }

    private fun companionAudioPartFile(context: Context, task: DownloadTask): File {
        val ext = task.companionAudioFormatSuffix?.takeIf { it.isNotBlank() } ?: "m4a"
        return File(context.cacheDir, "dl_${task.id}_audio.$ext")
    }

    private fun muxOutputSuffix(task: DownloadTask): String =
        if (task.formatSuffix.equals("webm", ignoreCase = true)) "webm" else "mp4"

    companion object {
        private val liveIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
        const val ACTION_START = "com.example.uplay.download.START"
        const val ACTION_PAUSE = "com.example.uplay.download.PAUSE"
        const val ACTION_RESUME = "com.example.uplay.download.RESUME"
        const val ACTION_CANCEL = "com.example.uplay.download.CANCEL"
        const val EXTRA_TASK_JSON = "task_json"
        const val EXTRA_ID = "task_id"
        private const val CHANNEL_ID = "downloads"
        private const val FOREGROUND_ID = 1001
        private val UA = com.example.uplay.AudioCache.USER_AGENT

        private val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        fun isRunning(id: String): Boolean = id in liveIds

        fun start(context: Context, task: DownloadTask) {
            if (!com.example.uplay.NetworkPolicy.canUseNetwork(context)) {
                task.state = DownloadState.FAILED
                task.message = com.example.uplay.NetworkPolicy.BLOCKED_MESSAGE
                HistoryStore.upsertDownload(context, task)
                return
            }
            HistoryStore.upsertDownload(context, task)
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TASK_JSON, task.toJson().toString())
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pause(context: Context, id: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_PAUSE
                putExtra(EXTRA_ID, id)
            }
            context.startService(intent)
        }

        fun resume(context: Context, id: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_RESUME
                putExtra(EXTRA_ID, id)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context, id: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_ID, id)
            }
            context.startService(intent)
        }

        private fun tempFileFor(context: Context, task: DownloadTask): File {
            val ext = when (task.kind) {
                DownloadKind.AUDIO_MP3 -> "source"
                else -> task.formatSuffix.ifBlank { "bin" }
            }
            return File(context.cacheDir, "dl_${task.id}.$ext")
        }

        private fun sanitizeBase(name: String): String {
            return name.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim().take(80).ifBlank { "audio" }
        }

        private fun saveRawToDownloads(context: Context, src: File, displayName: String, mimeType: String): File {
            return SaveFolder.write(context, src, displayName, mimeType)
        }

        private fun resolveDisplayNameFromUri(resolver: android.content.ContentResolver, uri: android.net.Uri): String? {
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

        private fun sanitizeFileName(name: String): String {
            val cleaned = name.replace(Regex("[\\\\/:*?\\\"<>|]"), "_").replace(Regex("\\s+"), " ").trim()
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

    private class RunningTask(val task: DownloadTask) {
        @Volatile var pauseRequested: Boolean = false
        @Volatile var cancelRequested: Boolean = false
    }

    private class PausedDownloadException : RuntimeException()
    private class CancelledDownloadException : RuntimeException()
}
