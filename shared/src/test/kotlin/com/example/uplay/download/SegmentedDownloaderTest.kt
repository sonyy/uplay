package com.example.uplay.download

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SegmentedDownloaderTest {
    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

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
}
