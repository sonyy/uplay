package com.example.uplay.download

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SegmentedDownloaderTest {
    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun byteAt(pos: Long): Byte = ((pos * 31 + 7) % 251).toByte()

    private fun expectedBytes(total: Int): ByteArray = ByteArray(total) { i -> byteAt(i.toLong()) }

    private fun writeRange(ex: HttpExchange, from: Long, to: Long, total: Long) {
        val len = (to - from + 1).toInt()
        val body = ByteArray(len) { i -> byteAt(from + i) }
        ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
        ex.sendResponseHeaders(206, len.toLong())
        ex.responseBody.use { it.write(body) }
    }

    private fun startServer(handler: (HttpExchange) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/audio") { ex -> handler(ex) }
        server.start()
        return server
    }

    private fun parseRange(ex: HttpExchange): Pair<Long, Long>? {
        val header = ex.requestHeaders.getFirst("Range") ?: return null
        val spec = header.removePrefix("bytes=")
        return spec.substringBefore("-").toLong() to spec.substringAfter("-").toLong()
    }

    @Test
    fun `segmented download works when range probe returns 200 but HEAD has content-length`() {
        val total = 9 * 1024 * 1024
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/audio") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            val method = ex.requestMethod
            if (method == "HEAD") {
                ex.responseHeaders.add("Content-Length", total.toString())
                ex.sendResponseHeaders(200, -1)
                ex.close()
                return@createContext
            }
            if (range != null && range.startsWith("bytes=") && range != "bytes=0-0") {
                val spec = range.removePrefix("bytes=")
                val from = spec.substringBefore("-").toLong()
                val to = spec.substringAfter("-").toLong().coerceAtMost((total - 1).toLong())
                val len = (to - from + 1).toInt()
                val body = ByteArray(len) { i -> ((from + i) % 251).toByte() }
                ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
                ex.sendResponseHeaders(206, len.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                val body = ByteArray(total) { i -> (i % 251).toByte() }
                ex.sendResponseHeaders(200, total.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        server.start()
        val dir = java.nio.file.Files.createTempDirectory("segdl").toFile()
        try {
            val dest = File(dir, "out.part")
            val ok = SegmentedDownloader(client()).download(
                url = "http://127.0.0.1:${server.address.port}/audio",
                dir = dir,
                baseName = "dl_test",
                destPart = dest,
                threads = 4,
                isCancelled = { false },
                isPaused = { false },
                onProgress = { _, _ -> }
            )
            assertTrue("expected segmented download to be used", ok)
            assertEquals(total.toLong(), dest.length())
            val bytes = dest.readBytes()
            for (i in 0 until total step 4096) {
                assertEquals("byte $i", ((i % 251).toByte()), bytes[i])
            }
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `3MB audio below old 8MB threshold downloads in parallel segments`() {
        val total = 3 * 1024 * 1024
        val requestedFroms = Collections.synchronizedList(mutableListOf<Long>())
        val server = startServer { ex ->
            if (ex.requestMethod == "HEAD") {
                ex.responseHeaders.add("Content-Length", total.toString())
                ex.sendResponseHeaders(200, -1)
                ex.close()
                return@startServer
            }
            val r = parseRange(ex)
            if (r != null) {
                requestedFroms.add(r.first)
                val from = r.first
                val to = r.second.coerceAtMost(total - 1L)
                writeRange(ex, from, to, total.toLong())
            } else {
                ex.responseHeaders.add("Content-Length", total.toString())
                ex.sendResponseHeaders(200, total.toLong())
                ex.responseBody.use { it.write(expectedBytes(total)) }
            }
        }
        val dir = java.nio.file.Files.createTempDirectory("segsmall").toFile()
        try {
            val dest = File(dir, "out.part")
            val ok = SegmentedDownloader(client()).download(
                url = "http://127.0.0.1:${server.address.port}/audio",
                dir = dir,
                baseName = "dl_small",
                destPart = dest,
                threads = 6,
                isCancelled = { false },
                isPaused = { false },
                onProgress = { _, _ -> }
            )
            assertTrue("expected 3MB audio to use segmented download", ok)
            assertEquals(expectedBytes(total).toList(), dest.readBytes().toList())
            assertTrue("expected multiple segment start offsets, got $requestedFroms", requestedFroms.count { it > 0L } >= 2)
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `segment resumes partial bytes after mid-stream disconnect without restarting download`() {
        val total = 9 * 1024 * 1024
        val threads = 4
        val segSize = (total + threads - 1) / threads
        val seg1Start = segSize.toLong()
        val seg1End = seg1Start + segSize - 1
        val partialPrefix = 65536
        val failedOnce = AtomicBoolean(false)
        val seg1Froms = Collections.synchronizedList(mutableListOf<Long>())
        val server = startServer { ex ->
            if (ex.requestMethod == "HEAD") {
                ex.responseHeaders.add("Content-Length", total.toString())
                ex.sendResponseHeaders(200, -1)
                ex.close()
                return@startServer
            }
            val r = parseRange(ex)
            if (r == null) {
                ex.sendResponseHeaders(200, total.toLong())
                ex.responseBody.use { it.write(expectedBytes(total)) }
                return@startServer
            }
            val from = r.first
            val to = r.second.coerceAtMost(total - 1L)
            if (from in seg1Start..seg1End) {
                seg1Froms.add(from)
                if (failedOnce.compareAndSet(false, true)) {
                    val prefix = ByteArray(partialPrefix) { i -> byteAt(from + i) }
                    ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
                    ex.sendResponseHeaders(206, 0)
                    ex.responseBody.use { it.write(prefix); it.flush() }
                    ex.close()
                    return@startServer
                }
            }
            writeRange(ex, from, to, total.toLong())
        }
        val dir = java.nio.file.Files.createTempDirectory("segresume").toFile()
        try {
            val dest = File(dir, "out.part")
            val ok = SegmentedDownloader(client()).download(
                url = "http://127.0.0.1:${server.address.port}/audio",
                dir = dir,
                baseName = "dl_resume",
                destPart = dest,
                threads = threads,
                isCancelled = { false },
                isPaused = { false },
                onProgress = { _, _ -> }
            )
            assertTrue("expected download to succeed after retry", ok)
            assertEquals(expectedBytes(total).toList(), dest.readBytes().toList())
            assertEquals("segment 1 should not restart from its beginning: $seg1Froms", 1, seg1Froms.count { it == seg1Start })
            assertTrue("expected resume request at offset ${seg1Start + partialPrefix}, got $seg1Froms", seg1Froms.contains(seg1Start + partialPrefix))
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `tiny file below 1MB falls back to single stream`() {
        val total = 512 * 1024
        val server = startServer { ex ->
            if (ex.requestMethod == "HEAD") {
                ex.responseHeaders.add("Content-Length", total.toString())
                ex.sendResponseHeaders(200, -1)
                ex.close()
                return@startServer
            }
            val r = parseRange(ex)
            if (r != null) writeRange(ex, r.first, r.second.coerceAtMost(total - 1L), total.toLong())
            else {
                ex.sendResponseHeaders(200, total.toLong())
                ex.responseBody.use { it.write(expectedBytes(total)) }
            }
        }
        val dir = java.nio.file.Files.createTempDirectory("segtiny").toFile()
        try {
            val ok = SegmentedDownloader(client()).download(
                url = "http://127.0.0.1:${server.address.port}/audio",
                dir = dir,
                baseName = "dl_tiny",
                destPart = File(dir, "out.part"),
                threads = 4,
                isCancelled = { false },
                isPaused = { false },
                onProgress = { _, _ -> }
            )
            assertFalse(ok)
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }
}
