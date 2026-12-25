package com.example.uplay.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.uplay.AudioPrefetcher
import com.example.uplay.env.Env
import com.example.uplay.PlaylistEntry
import com.example.uplay.PlaylistStore
import com.example.uplay.desktop.DesktopPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ════════════════════════════════════════════════════════════════════
// PLAYBACK SESSION — wraps DesktopPlayer + PlaylistStore queue
// ════════════════════════════════════════════════════════════════════

class PlaybackSession(private val env: Env) {
    val player = DesktopPlayer()
    var currentEntry: PlaylistEntry? by mutableStateOf(null)
    var isPlaying: Boolean by mutableStateOf(false)
    var positionMs: Long by mutableStateOf(0L)
    var durationMs: Long by mutableStateOf(0L)
    var uploader: String by mutableStateOf("")

    private var pollJob: kotlinx.coroutines.Job? = null

    fun play(entry: PlaylistEntry) {
        currentEntry = entry
        uploader = entry.uploader
        // Ensure audio is cached (offline-safe): use AudioPrefetcher.ensureCached
        GlobalScope.launch(Dispatchers.IO) {
            val file = AudioPrefetcher.ensureCached(env, entry)
            if (file != null && file.exists()) {
                player.play(file.absolutePath)
                isPlaying = true
                startPoll()
            } else {
                // Fallback: resolve streaming URL and play it
                val url = AudioPrefetcher.resolveUrlForStreaming(env, entry)
                if (url != null) {
                    player.play(url)
                    isPlaying = true
                    startPoll()
                } else {
                    isPlaying = false
                }
            }
        }
    }

    fun toggle() {
        if (isPlaying) {
            player.pause()
            isPlaying = false
        } else {
            currentEntry?.let { play(it) }
        }
    }

    fun next() {
        val entries = PlaylistStore.queueEntries(env)
        if (entries.isEmpty()) return
        val idx = PlaylistStore.queueNext(env)
        val entry = entries.getOrNull(idx) ?: return
        play(entry)
    }

    fun prev() {
        val entries = PlaylistStore.queueEntries(env)
        if (entries.isEmpty()) return
        val idx = PlaylistStore.queuePrev(env)
        val entry = entries.getOrNull(idx) ?: return
        play(entry)
    }

    fun seekTo(ms: Long) {
        val dur = durationMs
        if (dur <= 0) return
        val fraction = ms.coerceIn(0, dur) / dur.toFloat()
        player.seekFraction(fraction)
    }

    fun stop() {
        stopPoll()
        currentEntry = null
        isPlaying = false
        player.stop()
    }

    private fun startPoll() {
        stopPoll()
        pollJob = GlobalScope.launch {
            while (isPlaying) {
                val t = player.time()
                val l = player.length()
                withContext(Dispatchers.Main) {
                    positionMs = t.coerceAtLeast(0L)
                    durationMs = l.coerceAtLeast(0L)
                }
                delay(250L)
            }
        }
    }

    private fun stopPoll() {
        pollJob?.cancel()
        pollJob = null
    }

    fun release() {
        stopPoll()
        player.release()
    }
}
