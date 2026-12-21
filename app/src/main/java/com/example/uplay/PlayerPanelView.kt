package com.example.uplay

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView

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
    private val shuffleButton: ImageButton
    private val eqBars: View
    private val eqBar1: View
    private val eqBar2: View
    private val eqBar3: View

    private var userSeeking = false
    private var lastDurationMs = 0
    private val eqAnimators = ArrayList<ValueAnimator>()

    init {
        LayoutInflater.from(context).inflate(R.layout.view_player_panel, this, true)
        titleView = findViewById(R.id.tvPlayerTitle)
        uploaderView = findViewById(R.id.tvPlayerUploader)
        seek = findViewById(R.id.playerSeek)
        positionView = findViewById(R.id.tvPlayerPosition)
        durationView = findViewById(R.id.tvPlayerDuration)
        playPauseButton = findViewById(R.id.btnPlayerPlayPause)
        shuffleButton = findViewById(R.id.btnPlayerShuffle)
        eqBars = findViewById(R.id.panelEqBars)
        eqBar1 = findViewById(R.id.panelEqBar1)
        eqBar2 = findViewById(R.id.panelEqBar2)
        eqBar3 = findViewById(R.id.panelEqBar3)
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
        applyIcon(st)
        applyShuffleIcon(st)
    }

    private fun applyShuffleIcon(st: PlaybackUiState) {
        val enabled = st.shuffle
        shuffleButton.setColorFilter(
            if (enabled) 0xFFE3E3E3.toInt() else 0xFF8A9099.toInt(),
            android.graphics.PorterDuff.Mode.SRC_IN
        )
        shuffleButton.contentDescription = if (enabled) "Shuffle aktif" else "Shuffle nonaktif"
    }

    private fun applyIcon(st: PlaybackUiState) {
        val paused = st.isPaused || st.error != null
        val showPause = !paused && (st.isPlaying || st.isLoading)
        playPauseButton.setImageResource(
            if (showPause) R.drawable.ic_pause2 else R.drawable.ic_play
        )
        playPauseButton.contentDescription = when {
            st.isPlaying -> "Jeda"
            st.isLoading -> "Memuat, ketuk untuk jeda"
            paused -> "Lanjutkan"
            else -> "Putar"
        }
        if (st.isPlaying && st.videoUrl != null) {
            eqBars.visibility = View.VISIBLE
            startPanelEq()
        } else {
            stopPanelEq()
            eqBars.visibility = View.GONE
        }
    }

    private fun startPanelEq() {
        if (eqAnimators.isNotEmpty()) return
        eqAnimators += panelEqAnimator(eqBar1, 0.35f, 1f, 900L, 0L)
        eqAnimators += panelEqAnimator(eqBar2, 0.5f, 1f, 700L, 240L)
        eqAnimators += panelEqAnimator(eqBar3, 0.3f, 1f, 1100L, 120L)
    }

    private fun panelEqAnimator(bar: View, base: Float, top: Float, durationMs: Long, offsetMs: Long): ValueAnimator =
        ValueAnimator.ofFloat(base, top, base).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            startDelay = offsetMs % durationMs
            addUpdateListener { a ->
                bar.scaleY = a.animatedValue as Float
                bar.pivotY = bar.height.toFloat()
            }
            start()
        }

    private fun stopPanelEq() {
        eqAnimators.forEach { it.cancel() }
        eqAnimators.clear()
        eqBar1.scaleY = 1f
        eqBar2.scaleY = 1f
        eqBar3.scaleY = 1f
    }

    override fun onDetachedFromWindow() {
        stopPanelEq()
        super.onDetachedFromWindow()
    }

    fun bindProgress(p: PlaybackProgress) {
        val duration = p.durationMs.coerceAtLeast(0)
        lastDurationMs = duration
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
            if (st.isPlaying) AudioStreamPlayerFacade.pause(context)
            else if (st.isPaused && st.error == null) AudioStreamPlayerFacade.resume(context)
            else retryCurrent()
        }
        shuffleButton.setOnClickListener {
            PlaylistStore.setShuffle(context, !PlaylistStore.shuffleEnabled())
            val current = PlaybackStateHolder.state.value
            applyShuffleIcon(current.copy(shuffle = PlaylistStore.shuffleEnabled()))
            if (current.videoUrl != null) {
                context.startService(
                    android.content.Intent(context, ExoPlaybackService::class.java).apply {
                        action = ExoPlaybackService.ACTION_SYNC_SHUFFLE
                    }
                )
            }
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
