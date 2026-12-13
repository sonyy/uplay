package com.example.uplay

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView

/**
 * Reusable bottom audio player: title + uploader + draggable seek bar + transport controls.
 *
 * Self-contained: it inflates [R.layout.view_player_panel] and wires its buttons to
 * [AudioStreamPlayerFacade], so any screen can show identical playback controls by simply
 * depending on [PlaybackStateHolder] and calling [bind] / [bindProgress].
 */
class PlayerPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val titleView: TextView
    private val uploaderView: TextView
    private val seek: SeekBar
    private val positionView: TextView
    private val durationView: TextView
    private val playPauseButton: ImageButton

    private var userSeeking = false

    init {
        LayoutInflater.from(context).inflate(R.layout.view_player_panel, this, true)
        titleView = findViewById(R.id.tvPlayerTitle)
        uploaderView = findViewById(R.id.tvPlayerUploader)
        seek = findViewById(R.id.playerSeek)
        positionView = findViewById(R.id.tvPlayerPosition)
        durationView = findViewById(R.id.tvPlayerDuration)
        playPauseButton = findViewById(R.id.btnPlayerPlayPause)
        setupControls()
        // Tapping the panel body (not a control): back to the video if one is live in the
        // background, otherwise open the playlist that is currently playing.
        setOnClickListener {
            if (context is PlaylistActivity) return@setOnClickListener
            if (PlaybackStateHolder.state.value.videoUrl == null &&
                !VideoPlaybackRegistry.hasLiveVideo()
            ) return@setOnClickListener
            if (VideoPlaybackRegistry.hasLiveVideo()) {
                context.startActivity(
                    android.content.Intent(context, VideoPlayerActivity::class.java).apply {
                        addFlags(
                            android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                    }
                )
            } else {
                context.startActivity(
                    android.content.Intent(context, PlaylistActivity::class.java).putExtra(
                        PlaylistActivity.EXTRA_PLAYLIST_ID,
                        PlaylistStore.activePlaylistId(context)
                    )
                )
            }
        }
    }

    fun bind(st: PlaybackUiState) {
        titleView.text = when {
            st.isLoading -> "Memuat audio..."
            st.title.isNotBlank() -> st.title
            else -> "Belum ada yang diputar"
        }
        uploaderView.text = st.uploader
        val active = st.isPlaying || st.isLoading
        playPauseButton.setImageResource(
            if (active) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        playPauseButton.contentDescription = if (active) "Jeda" else "Putar"
    }

    fun bindProgress(p: PlaybackProgress) {
        val duration = p.durationMs.coerceAtLeast(0)
        seek.max = duration
        seek.isEnabled = duration > 0
        val position = if (duration > 0) p.positionMs.coerceIn(0, duration) else 0
        if (!userSeeking) seek.progress = position
        durationView.text = formatTime(duration)
        if (!userSeeking) positionView.text = formatTime(position)
    }

    private fun setupControls() {
        playPauseButton.setOnClickListener {
            val st = PlaybackStateHolder.state.value
            if (st.videoUrl == null) {
                retryCurrent()
                return@setOnClickListener
            }
            // After an error the service has stopped; tapping play should restart the
            // track instead of sending a resume to a dead service.
            if (st.error != null && !st.isPlaying && !st.isLoading) {
                retryCurrent()
                return@setOnClickListener
            }
            if (st.isPlaying) AudioStreamPlayerFacade.pause(context)
            else AudioStreamPlayerFacade.toggleCurrent(context)
        }
        findViewById<ImageButton>(R.id.btnPlayerPrev).setOnClickListener {
            AudioStreamPlayerFacade.prev(context)
        }
        findViewById<ImageButton>(R.id.btnPlayerNext).setOnClickListener {
            AudioStreamPlayerFacade.next(context)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) positionView.text = formatTime(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                userSeeking = false
                seekBar?.let { AudioStreamPlayerFacade.seekTo(context, it.progress) }
            }
        })
    }

    private fun retryCurrent() {
        val queue = PlaylistStore.queueEntries(context)
        if (queue.isEmpty()) return
        val idx = PlaylistStore.queueIndex(context).takeIf { it >= 0 } ?: 0
        AudioStreamPlayerFacade.playFromPlaylist(context, PlaylistStore.activePlaylistId(context), idx)
    }

    private fun formatTime(ms: Int): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }
}
