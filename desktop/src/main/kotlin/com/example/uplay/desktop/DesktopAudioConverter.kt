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
        val log = process.inputStream.bufferedReader().use { it.readText() }
        val finished = process.waitFor(30, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            throw IllegalStateException("ffmpeg timed out: ${log.lines().takeLast(10).joinToString("\n")}")
        }
        val exit = process.exitValue()
        if (exit != 0 || !output.exists() || output.length() <= 0L) {
            val tail = log.lines().takeLast(20).joinToString("\n")
            throw IllegalStateException("ffmpeg failed (exit=$exit): $tail")
        }
        return output
    }
}
