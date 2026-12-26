package com.example.uplay.desktop

import java.io.File
import java.util.concurrent.TimeUnit

object DesktopAudioConverter {
    fun convertToMp3(input: File, output: File): File {
        val process = ProcessBuilder(
            "ffmpeg", "-y",
            "-i", input.absolutePath,
            "-codec:a", "libmp3lame",
            "-qscale:a", "2",
            output.absolutePath
        ).redirectErrorStream(true).start()
        val log = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(log) {
                        log.append(line).append('\n')
                        val max = 4000
                        if (log.length > max) log.delete(0, log.length - max)
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(120, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            runCatching { reader.join(1000) }
            val tail = synchronized(log) { log.toString() }.lines().takeLast(10).joinToString("\n")
            throw IllegalStateException("ffmpeg timed out: $tail")
        }
        runCatching { reader.join(1000) }
        val exit = process.exitValue()
        if (exit != 0 || !output.exists() || output.length() <= 0L) {
            val tail = synchronized(log) { log.toString() }.lines().takeLast(20).joinToString("\n")
            throw IllegalStateException("ffmpeg failed (exit=$exit): $tail")
        }
        return output
    }
}
