package com.example.uplay.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.uplay.AudioPrefetcher
import com.example.uplay.env.Env
import com.example.uplay.PlaylistEntry
import com.example.uplay.PlaylistStore
import com.example.uplay.desktop.DesktopPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pollJob: Job? = null
    private var playJob: Job? = null
    @Volatile private var released = false

    fun play(entry: PlaylistEntry) {
        if (released) return
        currentEntry = entry
        uploader = entry.uploader
        playJob?.cancel()
        playJob = scope.launch {
            val target = entry
            val file = try {
                withContext(Dispatchers.IO) { AudioPrefetcher.ensureCached(env, target) }
            } catch (_: CancellationException) {
                return@launch
            } catch (_: Exception) {
                null
            }
            if (released || currentEntry?.videoUrl != target.videoUrl) return@launch
            val playable = if (file != null && file.exists()) {
                file.absolutePath
            } else {
                val url = try {
                    withContext(Dispatchers.IO) { AudioPrefetcher.resolveUrlForStreaming(env, target) }
                } catch (_: CancellationException) {
                    return@launch
                } catch (_: Exception) {
                    null
                }
                if (released || currentEntry?.videoUrl != target.videoUrl) return@launch
                url
            }
            if (playable.isNullOrBlank() || !player.isAvailable) {
                isPlaying = false
                return@launch
            }
            player.play(playable)
            isPlaying = true
            startPoll()
        }
    }

    fun toggle() {
        if (isPlaying) {
            player.pause()
            isPlaying = false
        } else {
            if (player.isAvailable && (player.time() > 0L || durationMs > 0L)) {
                player.resume()
                isPlaying = true
                startPoll()
            } else {
                currentEntry?.let { play(it) }
            }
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
        positionMs = ms.coerceIn(0, dur)
    }

    fun stop() {
        playJob?.cancel()
        playJob = null
        stopPoll()
        currentEntry = null
        isPlaying = false
        positionMs = 0L
        durationMs = 0L
        player.stop()
    }

    private fun startPoll() {
        stopPoll()
        pollJob = scope.launch {
            while (isPlaying && !released) {
                val t = player.time()
                val l = player.length()
                positionMs = t.coerceAtLeast(0L)
                durationMs = l.coerceAtLeast(0L)
                delay(250L)
            }
        }
    }

    private fun stopPoll() {
        pollJob?.cancel()
        pollJob = null
    }

    fun release() {
        released = true
        playJob?.cancel()
        playJob = null
        stopPoll()
        scope.coroutineContext[Job]?.cancel()
        player.stop()
        player.release()
    }
}
