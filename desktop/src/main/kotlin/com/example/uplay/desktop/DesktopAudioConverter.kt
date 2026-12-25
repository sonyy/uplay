package com.example.uplay.desktop

import java.io.File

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
        val exit = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("ffmpeg interrupted", e)
        }
        if (exit != 0 || !output.exists() || output.length() <= 0L) {
            val tail = log.lines().takeLast(20).joinToString("\n")
            throw IllegalStateException("ffmpeg failed (exit=$exit): $tail")
        }
        return output
    }
}
