package com.example.ytdl

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

// Facade used by UI: all actual playback happens in PlaybackService (foreground, background-safe).
// Kept name/shape for minimal churn in MainActivity; state is driven by PlaybackService via flow/listener bridge.
object AudioStreamPlayerFacade {

    fun playNow(context: Context, entry: PlaylistEntry) {
        val idx = PlaylistStore.addOrReplace(context, entry)
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_PLAY_INDEX
            putExtra(PlaybackService.EXTRA_INDEX, idx)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun playIndex(context: Context, index: Int) {
        PlaylistStore.setCurrent(context, index)
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_PLAY_INDEX
            putExtra(PlaybackService.EXTRA_INDEX, index)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun toggleCurrent(context: Context) {
        val state = PlaybackStateHolder.state.value
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = if (state.isPlaying) PlaybackService.ACTION_PAUSE else PlaybackService.ACTION_RESUME
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun pause(context: Context) {
        val intent = Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_PAUSE }
        ContextCompat.startForegroundService(context, intent)
    }

    fun next(context: Context) {
        val intent = Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_NEXT }
        ContextCompat.startForegroundService(context, intent)
    }

    fun prev(context: Context) {
        val intent = Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_PREV }
        ContextCompat.startForegroundService(context, intent)
    }

    // Drag the playback bar: jump to the given millisecond position of the current track.
    fun seekTo(context: Context, positionMs: Int) {
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_SEEK
            putExtra(PlaybackService.EXTRA_POSITION_MS, positionMs.coerceAtLeast(0))
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        val intent = Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_STOP }
        ContextCompat.startForegroundService(context, intent)
    }
}

data class PlaybackUiState(
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val title: String = "",
    val videoUrl: String? = null,
    val error: String? = null,
    val uploader: String = ""
)

// Current playback position/duration (ms). Emitted by the service ticker so the seek bar
// can move without forcing the whole UI/list to re-render on every tick.
data class PlaybackProgress(
    val positionMs: Int = 0,
    val durationMs: Int = 0
)

object PlaybackStateHolder {
    val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackUiState())
    val progress = kotlinx.coroutines.flow.MutableStateFlow(PlaybackProgress())
}
