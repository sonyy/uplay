package com.example.uplay.download

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class SegmentedDownloader(private val client: OkHttpClient) {

    class Paused : RuntimeException()
    class Cancelled : RuntimeException()
    class UnsupportedRange : RuntimeException()

    fun download(
        url: String,
        dir: File,
        baseName: String,
        destPart: File,
        threads: Int = 4,
        isCancelled: () -> Boolean,
        isPaused: () -> Boolean,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Boolean {
        val total = probeTotal(url) ?: return false
        if (total < MIN_SEGMENTED_BYTES) return false

        val maxByMinSize = ((total + MIN_SEGMENT_BYTES - 1) / MIN_SEGMENT_BYTES).toInt().coerceAtLeast(1)
        val workerCount = threads.coerceAtLeast(1).coerceAtMost(maxByMinSize)
        val segSize = (total + workerCount - 1) / workerCount
        val segCount = ((total + segSize - 1) / segSize).toInt()
        val segLens = LongArray(segCount) { i -> minOf(segSize, total - i * segSize) }
        val segFiles = Array(segCount) { i -> File(dir, "$baseName.seg$i") }

        var written = LongArray(segCount) { i -> if (segFiles[i].exists()) segFiles[i].length() else 0L }
        if (written.indices.any { written[it] > segLens[it] }) {
            segFiles.forEach { it.delete() }
            written = LongArray(segCount)
        }

        val downloaded = AtomicLong(written.sum())
        val unsupported = AtomicBoolean(false)
        val firstError = AtomicReference<Throwable>()
        val cbLock = Any()
        var lastCb = 0L
        fun callback(force: Boolean = false) {
            synchronized(cbLock) {
                val now = System.currentTimeMillis()
                if (!force && now - lastCb < 250) return
                lastCb = now
                onProgress(downloaded.get(), total)
            }
        }
        callback(force = true)

        val workers = (0 until segCount).filter { written[it] < segLens[it] }.map { i ->
            thread(name = "seg-$i") {
                try {
                    downloadSegment(
                        url, segFiles[i], i * segSize, segLens[i], written[i],
                        isCancelled, isPaused, unsupported, downloaded
                    ) { callback() }
                } catch (t: Throwable) {
                    firstError.compareAndSet(null, t)
                }
            }
        }
        workers.forEach { it.join() }

        when (val err = firstError.get()) {
            is UnsupportedRange -> {
                segFiles.forEach { runCatching { it.delete() } }
                return false
            }
            is Paused -> {
                throw err
            }
            is Cancelled -> {
                segFiles.forEach { runCatching { it.delete() } }
                throw err
            }
            is IOException -> {
                throw err
            }
            null -> Unit
            else -> {
                throw IOException(err.message ?: "download gagal", err)
            }
        }
        if (unsupported.get()) {
            segFiles.forEach { runCatching { it.delete() } }
            return false
        }

        segFiles.indices.forEach { i ->
            check(segFiles[i].length() == segLens[i]) { "segmen $i tidak lengkap" }
        }

        destPart.parentFile?.mkdirs()
        FileOutputStream(destPart).use { out ->
            for (f in segFiles) {
                if (isCancelled()) throw Cancelled()
                if (isPaused()) throw Paused()
                f.inputStream().use { inp -> inp.copyTo(out, 256 * 1024) }
            }
        }
        if (destPart.length() != total) {
            throw IOException("Ukuran hasil tidak cocok (${destPart.length()} != $total)")
        }
        segFiles.forEach { it.delete() }
        callback(force = true)
        return true
    }

    private fun probeTotal(url: String): Long? {
        try {
            val headReq = baseRequest(url).head().build()
            client.newCall(headReq).execute().use { resp ->
                val len = resp.header("Content-Length")?.trim()?.toLongOrNull()
                if (resp.isSuccessful && len != null && len > 0L) return len
            }
        } catch (_: IOException) {
        }

        val req = baseRequest(url).header("Range", "bytes=0-0").build()
        return try {
            client.newCall(req).execute().use { resp ->
                when {
                    resp.code == 206 -> {
                        val cr = resp.header("Content-Range") ?: return null
                        cr.substringAfter("/").trim().toLongOrNull()?.takeIf { it > 0L }
                    }
                    resp.code == 200 -> {
                        resp.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                    }
                    else -> null
                }
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun downloadSegment(
        url: String,
        file: File,
        segStart: Long,
        segLen: Long,
        initialWritten: Long,
        isCancelled: () -> Boolean,
        isPaused: () -> Boolean,
        unsupported: AtomicBoolean,
        downloaded: AtomicLong,
        onChunk: () -> Unit
    ) {
        val to = segStart + segLen - 1
        var written = initialWritten
        var attempt = 0
        while (written < segLen) {
            if (isCancelled()) throw Cancelled()
            if (isPaused()) throw Paused()
            if (unsupported.get()) throw UnsupportedRange()
            attempt++
            try {
                val from = segStart + written
                val req = baseRequest(url).header("Range", "bytes=$from-$to").build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 200) {
                        unsupported.set(true)
                        throw UnsupportedRange()
                    }
                    if (resp.code != 206) throw IOException("HTTP ${resp.code}")
                    val rangeStart = resp.header("Content-Range")?.substringAfter("bytes ")?.substringBefore("-")?.trim()?.toLongOrNull()
                    if (rangeStart != null && rangeStart != from) throw IOException("Range tidak cocok ($rangeStart != $from)")
                    val body = resp.body ?: throw IOException("respons kosong")
                    FileOutputStream(file, true).use { fos ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(128 * 1024)
                            while (written < segLen) {
                                if (isCancelled()) throw Cancelled()
                                if (isPaused()) throw Paused()
                                if (unsupported.get()) throw UnsupportedRange()
                                val read = input.read(buf)
                                if (read == -1) break
                                val n = minOf(read.toLong(), segLen - written).toInt()
                                fos.write(buf, 0, n)
                                written += n
                                downloaded.addAndGet(n.toLong())
                                onChunk()
                            }
                        }
                        fos.flush()
                    }
                }
                if (written < segLen) throw IOException("segmen terputus ($written/$segLen)")
            } catch (e: Paused) {
                throw e
            } catch (e: Cancelled) {
                throw e
            } catch (e: UnsupportedRange) {
                throw e
            } catch (e: IOException) {
                if (attempt >= MAX_SEGMENT_ATTEMPTS || isCancelled() || isPaused()) throw e
                try {
                    Thread.sleep(300L * attempt)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
            }
        }
    }

    private fun baseRequest(url: String): Request.Builder = Request.Builder()
        .url(url)
        .header("User-Agent", UA)
        .header("Accept", "*/*")
        .header("Accept-Encoding", "identity")
        .header("Referer", REFERER)
        .header("Origin", ORIGIN)

    companion object {
        private const val MIN_SEGMENTED_BYTES = 1L * 1024 * 1024
        private const val MIN_SEGMENT_BYTES = 512L * 1024
        private const val MAX_SEGMENT_ATTEMPTS = 4
        private val UA = com.example.uplay.USER_AGENT
        private const val REFERER = "https://www.youtube.com/"
        private const val ORIGIN = "https://www.youtube.com"
    }
}
