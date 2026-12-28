package com.example.uplay

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

// Facade used by UI: all actual playback happens in ExoPlaybackService (foreground, background-safe).
// Play requests are keyed by video URL so the service resolves the entry itself and an index
// shift (reorder/remove) can never make it play the wrong song.
object AudioStreamPlayerFacade {

    fun playNow(context: Context, entry: PlaylistEntry) {
        val intent = Intent(context, ExoPlaybackService::class.java).apply {
            action = ExoPlaybackService.ACTION_PLAY_URL
            putExtra(ExoPlaybackService.EXTRA_VIDEO_URL, entry.videoUrl)
            putExtra(ExoPlaybackService.EXTRA_TITLE, entry.title)
            putExtra(ExoPlaybackService.EXTRA_UPLOADER, entry.uploader)
            putExtra(ExoPlaybackService.EXTRA_STREAM_URL, entry.streamUrl)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun playIndex(context: Context, index: Int) {
        val intent = Intent(context, ExoPlaybackService::class.java).apply {
            action = ExoPlaybackService.ACTION_PLAY_INDEX
            putExtra(ExoPlaybackService.EXTRA_INDEX, index)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun playFromPlaylist(context: Context, playlistId: String, index: Int, videoUrl: String? = null) {
        val intent = Intent(context, ExoPlaybackService::class.java).apply {
            action = ExoPlaybackService.ACTION_PLAY_INDEX
            putExtra(ExoPlaybackService.EXTRA_PLAYLIST_ID, playlistId)
            putExtra(ExoPlaybackService.EXTRA_INDEX, index)
            if (!videoUrl.isNullOrBlank()) putExtra(ExoPlaybackService.EXTRA_VIDEO_URL, videoUrl)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun toggleCurrent(context: Context) {
        val intent = Intent(context, ExoPlaybackService::class.java).apply {
            action = ExoPlaybackService.ACTION_TOGGLE
        }
        context.startService(intent)
    }

    // Video is about to start: cancel any pending audio load and keep the audio paused so
    // the two players never overlap.
    fun yieldToVideo(context: Context) {
        send(context, Intent(context, ExoPlaybackService::class.java).apply {
            action = ExoPlaybackService.ACTION_YIELD_TO_VIDEO
        })
    }

    fun pause(context: Context) {
        context.startService(Intent(context, ExoPlaybackService::class.java).apply { action = ExoPlaybackService.ACTION_PAUSE })
    }

    fun resume(context: Context) {
        context.startService(Intent(context, ExoPlaybackService::class.java).apply { action = ExoPlaybackService.ACTION_RESUME })
    }

    fun next(context: Context) {
        context.startService(Intent(context, ExoPlaybackService::class.java).apply { action = ExoPlaybackService.ACTION_NEXT })
    }

    fun prev(context: Context) {
        context.startService(Intent(context, ExoPlaybackService::class.java).apply { action = ExoPlaybackService.ACTION_PREV })
    }

    // Drag the playback bar: jump to the given millisecond position of the current track.
    fun seekTo(context: Context, positionMs: Int) {
        context.startService(
            Intent(context, ExoPlaybackService::class.java).apply {
                action = ExoPlaybackService.ACTION_SEEK
                putExtra(ExoPlaybackService.EXTRA_POSITION_MS, positionMs.coerceAtLeast(0))
            }
        )
    }

    fun stop(context: Context) {
        context.startService(Intent(context, ExoPlaybackService::class.java).apply { action = ExoPlaybackService.ACTION_STOP })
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
