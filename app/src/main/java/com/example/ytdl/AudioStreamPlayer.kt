package com.example.ytdl

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

// Facade used by UI: all actual playback happens in PlaybackService (foreground, background-safe).
// Play requests are keyed by video URL so the service resolves the entry itself and an index
// shift (reorder/remove) can never make it play the wrong song.
object AudioStreamPlayerFacade {

    fun playNow(context: Context, entry: PlaylistEntry) {
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_PLAY_URL
            putExtra(PlaybackService.EXTRA_VIDEO_URL, entry.videoUrl)
            putExtra(PlaybackService.EXTRA_TITLE, entry.title)
            putExtra(PlaybackService.EXTRA_UPLOADER, entry.uploader)
            putExtra(PlaybackService.EXTRA_STREAM_URL, entry.streamUrl)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun playIndex(context: Context, index: Int) {
        PlaylistStore.setCurrent(context, index)
        val url = PlaylistStore.entries(context).getOrNull(index)?.videoUrl
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_PLAY_INDEX
            putExtra(PlaybackService.EXTRA_INDEX, index)
            if (url != null) putExtra(PlaybackService.EXTRA_VIDEO_URL, url)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun toggleCurrent(context: Context) {
        val state = PlaybackStateHolder.state.value
        send(
            context,
            Intent(context, PlaybackService::class.java).apply {
                action = if (state.isPlaying) PlaybackService.ACTION_PAUSE else PlaybackService.ACTION_RESUME
            }
        )
    }

    fun pause(context: Context) {
        send(context, Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_PAUSE })
    }

    fun next(context: Context) {
        send(context, Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_NEXT })
    }

    fun prev(context: Context) {
        send(context, Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_PREV })
    }

    // Drag the playback bar: jump to the given millisecond position of the current track.
    fun seekTo(context: Context, positionMs: Int) {
        send(
            context,
            Intent(context, PlaybackService::class.java).apply {
                action = PlaybackService.ACTION_SEEK
                putExtra(PlaybackService.EXTRA_POSITION_MS, positionMs.coerceAtLeast(0))
            }
        )
    }

    fun stop(context: Context) {
        send(context, Intent(context, PlaybackService::class.java).apply { action = PlaybackService.ACTION_STOP })
    }

    // Control actions target an already-running foreground service; startService delivers the
    // command without the startForegroundService 5-second contract that caused crashes.
    private fun send(context: Context, intent: Intent) {
        runCatching { context.startService(intent) }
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
