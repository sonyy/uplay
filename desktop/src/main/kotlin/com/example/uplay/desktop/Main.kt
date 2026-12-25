package com.example.uplay.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.example.uplay.desktop.DesktopAudioConverter
import com.example.uplay.desktop.DesktopEnv
import com.example.uplay.desktop.DesktopPlayer
import com.example.uplay.env.Env
import com.example.uplay.extractor.Extractor
import java.awt.GraphicsEnvironment
import java.io.File
import kotlin.system.exitProcess

fun main() {
    // ---- Slice 4 smoke (search + DesktopEnv + MP3 + VLCJ; kept intact) ----
    var smokeOk = runSlice4Smoke()
    if (!smokeOk) {
        exitProcess(1)
    }

    // ---- Headless guard (VPS / CI: no display server) ----
    if (GraphicsEnvironment.isHeadless()) {
        println("HEADLESS MODE — UI not launched, compile-only verification")
        exitProcess(0)
    }

    // ---- Compose Desktop UI ----
    application {
        Window(
            title = "Uplay",
            state = rememberWindowState(width = 1280.dp, height = 800.dp),
            onCloseRequest = ::exitApplication
        ) {
            AppWindow()
        }
    }
}

/** Original Slice-4 smoke steps, extracted so the headless path can reuse it. */
private fun runSlice4Smoke(): Boolean {
    var slice4Ok = true

    // 1) Extractor search + stream (network; failure is not a hard stop — printed only).
    try {
        Extractor.init()
        val result = Extractor.search("never gonna give you up")
        println("Search results: ${result.items.size}")
        val first = result.items.firstOrNull()
        if (first != null) {
            println("First title: ${first.name}")
            println("First url: ${first.url}")
            val firstUrl = first.url
            if (firstUrl != null) {
                val stream = Extractor.getStream(firstUrl)
                println("Audio stream count: ${stream.audios.size}")
            }
        }
    } catch (t: Throwable) {
        t.printStackTrace()
    }

    // 2) DesktopEnv prefs round-trip
    try {
        val env = DesktopEnv.create()
        val store = env.prefs("desktop-smoke-scratch")
        store.putString("k1", "v1")
        store.putInt("k2", 42)
        store.putBoolean("k3", true)
        val r1 = store.getString("k1", null) == "v1"
        val r2 = store.getInt("k2", -1) == 42
        val r3 = store.getBoolean("k3", false) == true
        if (!(r1 && r2 && r3)) throw IllegalStateException("prefs round-trip mismatch: $r1 $r2 $r3")
        println("DesktopEnv OK")
    } catch (t: Throwable) {
        slice4Ok = false
        System.err.println("DesktopEnv FAILED: ${t.stackTraceToString()}")
    }

    // 3) ffmpeg sine WAV -> MP3 conversion + validation
    try {
        val testDir = File("/tmp/opencode/uplay-slice4-test")
        testDir.mkdirs()
        val wavFile = File(testDir, "sine.wav")
        val wavProcess = ProcessBuilder(
            "ffmpeg", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
            wavFile.absolutePath
        ).redirectErrorStream(true).start()
        wavProcess.inputStream.bufferedReader().use { it.readText() }
        val wavFinished = wavProcess.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
        if (!wavFinished) {
            wavProcess.destroyForcibly()
            throw IllegalStateException("ffmpeg wav generation timed out")
        }
        val mp3Path = File(testDir, "sine.mp3")
        DesktopAudioConverter.convertToMp3(wavFile, mp3Path)
        val mp3Size = mp3Path.length()
        val header = mp3Path.inputStream().use { it.readBytes() }
        val ok = mp3Size > 0L && (
            (header.size >= 3 && header.copyOfRange(0, 3).contentEquals("ID3".toByteArray())) ||
                (header.size >= 2 && (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xFF) == 0xFB)
            )
        if (!ok) throw IllegalStateException("Bad MP3 header or zero size ($mp3Size bytes)")
        println("MP3 convert OK ($mp3Size bytes)")
    } catch (t: Throwable) {
        slice4Ok = false
        System.err.println("MP3 convert FAILED: ${t.stackTraceToString()}")
    }

    if (GraphicsEnvironment.isHeadless()) {
        println("VLCJ skipped (headless)")
    } else {
        try {
            val player = DesktopPlayer()
            println("VLCJ available: ${player.isAvailable}")
            player.release()
        } catch (t: Throwable) {
            System.err.println("DesktopPlayer construction threw: ${t.stackTraceToString()}")
        }
    }

    return slice4Ok
}
