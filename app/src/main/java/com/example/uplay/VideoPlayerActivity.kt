package com.example.uplay

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.uplay.databinding.ActivityVideoBinding
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.pickCompanionAudio
import com.example.uplay.extractor.preferOriginalLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Video counterpart of the audio stream player: resolves the same page URL the audio path uses,
// picks the best progressive stream (or merges video-only + companion audio), and plays it in a
// fullscreen PlayerView instead of the background service.
@UnstableApi
class VideoPlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGE_URL = "page_url"
        const val EXTRA_LOCAL_URI = "local_uri"
        const val EXTRA_TITLE = "title"
    }

    // Same browser-style UA/referer as the audio path: googlevideo closes range requests
    // made with the default ExoPlayer UA, which showed up as playback dying after a few seconds.
    private val httpDataSourceFactory by lazy {
        OkHttpDataSource.Factory(
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        ).setDefaultRequestProperties(
            mapOf(
                "User-Agent" to AudioCache.USER_AGENT,
                "Referer" to "https://www.youtube.com/",
                "Origin" to "https://www.youtube.com",
                "Accept" to "*/*"
            )
        )
    }

    private val dataSourceFactory by lazy {
        DefaultDataSource.Factory(this, httpDataSourceFactory)
    }

    private lateinit var binding: ActivityVideoBinding
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var audioManager: AudioManager? = null
    private var focusPausedByExternal = false
    private var playingLocalFile = false
    private var fellBackToStream = false

    // Same yield rule as the audio service: losing focus is a hard pause that never resumes
    // automatically, so a call or another media app always wins while the video is open.
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val exo = player
                if (exo != null && (exo.isPlaying || exo.playWhenReady)) {
                    focusPausedByExternal = true
                    exo.pause()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> focusPausedByExternal = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val localUri = intent.getStringExtra(EXTRA_LOCAL_URI)?.takeIf { it.isNotBlank() }
        val pageUrl = intent.getStringExtra(EXTRA_PAGE_URL)?.takeIf { it.isNotBlank() }
        if (localUri == null && pageUrl == null) {
            finish()
            return
        }

        binding = ActivityVideoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        supportActionBar?.hide()
        VideoPlaybackRegistry.attach(this)
        binding.btnRotate.setOnClickListener { toggleOrientation() }

        audioManager = getSystemService(AudioManager::class.java)
        val focusGranted = requestAudioFocus()

        // Headphone unplug must pause like it does for the audio path.
        val exo = ExoPlayer.Builder(this).setHandleAudioBecomingNoisy(true).build()
        player = exo
        binding.playerView.player = exo
        setupMediaSession(exo)
        exo.playWhenReady = focusGranted
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // A stale/unreadable local copy (scoped storage, deleted file) must not stop
                // playback while the original stream is still reachable.
                if (playingLocalFile && !fellBackToStream && pageUrl != null) {
                    fellBackToStream = true
                    playingLocalFile = false
                    Toast.makeText(
                        this@VideoPlayerActivity,
                        "File lokal tidak bisa diakses, memakai stream.",
                        Toast.LENGTH_SHORT
                    ).show()
                    resolveAndPlay(exo, pageUrl)
                    return
                }
                Toast.makeText(
                    this@VideoPlayerActivity,
                    "Video gagal diputar (${error.errorCodeName}).",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })

        when {
            localUri != null && localReadable(localUri) -> {
                playingLocalFile = true
                exo.setMediaItem(MediaItem.fromUri(Uri.parse(localUri)))
                exo.prepare()
            }
            pageUrl != null -> resolveAndPlay(exo, pageUrl)
            else -> {
                Toast.makeText(this, "File lokal tidak bisa diakses", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private fun setupMediaSession(exo: ExoPlayer) {
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Video"
        mediaSession = MediaSession(this, "uplay-video").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    // A transport command from the island is a user request: it may resume,
                    // but only after we win focus back from whoever took it.
                    if (requestAudioFocus()) {
                        focusPausedByExternal = false
                        exo.play()
                    }
                }
                override fun onPause() { exo.pause() }
                override fun onSeekTo(pos: Long) { exo.seekTo(pos) }
                override fun onStop() { exo.pause(); finish() }
            })
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setSessionActivity(sessionPendingIntent())
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Uplay")
                    .build()
            )
            isActive = true
        }
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                publishSessionState(exo, isPlaying)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                publishSessionState(exo, exo.isPlaying)
            }
        })
        publishSessionState(exo, false)
    }

    private fun publishSessionState(exo: ExoPlayer, playing: Boolean) {
        val state = when (exo.playbackState) {
            androidx.media3.common.Player.STATE_BUFFERING -> PlaybackState.STATE_BUFFERING
            androidx.media3.common.Player.STATE_READY ->
                if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
            androidx.media3.common.Player.STATE_ENDED -> PlaybackState.STATE_STOPPED
            else -> PlaybackState.STATE_NONE
        }
        mediaSession?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO
                )
                .setState(state, exo.currentPosition, if (playing) 1f else 0f)
                .build()
        )
    }

    // Tapping the island/lockscreen card must come back to this video, not the home screen.
    // SINGLE_TOP/CLEAR_TOP reuses the live instance, so playback and position stay untouched.
    private fun sessionPendingIntent(): PendingIntent {
        val relaunch = Intent(this, VideoPlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            intent.getStringExtra(EXTRA_PAGE_URL)?.let { putExtra(EXTRA_PAGE_URL, it) }
            intent.getStringExtra(EXTRA_LOCAL_URI)?.let { putExtra(EXTRA_LOCAL_URI, it) }
            intent.getStringExtra(EXTRA_TITLE)?.let { putExtra(EXTRA_TITLE, it) }
        }
        return PendingIntent.getActivity(
            this, 0, relaunch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildFocusRequest(): AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()

    private fun requestAudioFocus(): Boolean {
        val grant = runCatching { audioManager?.requestAudioFocus(buildFocusRequest()) }
            .getOrNull() ?: AudioManager.AUDIOFOCUS_REQUEST_FAILED
        return grant == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        focusPausedByExternal = false
        runCatching { audioManager?.abandonAudioFocusRequest(buildFocusRequest()) }
    }

    private fun toggleOrientation() {
        requestedOrientation =
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
    }

    private fun localReadable(raw: String): Boolean = runCatching {
        val uri = Uri.parse(raw)
        if (uri.scheme == "file") {
            val path = uri.path ?: return false
            java.io.File(path).canRead()
        } else {
            contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }
    }.getOrDefault(false)

    private fun resolveAndPlay(exo: ExoPlayer, pageUrl: String) {
        lifecycleScope.launch {
            val bundle = withContext(Dispatchers.IO) {
                runCatching { Extractor.getStream(pageUrl) }.getOrNull()
            }
            if (bundle == null) {
                fail()
                return@launch
            }
            val factory = ProgressiveMediaSource.Factory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
            val progressive = bundle.progressiveVideos
                .filter { !it.url.isNullOrBlank() }
                .maxByOrNull { it.height }
            val source = if (progressive != null) {
                factory.createMediaSource(MediaItem.fromUri(progressive.url!!))
            } else {
                val videoOnly = bundle.videoOnly
                    .filter { !it.url.isNullOrBlank() }
                    .maxByOrNull { it.height }
                if (videoOnly == null) {
                    fail()
                    return@launch
                }
                val videoSource = factory.createMediaSource(MediaItem.fromUri(videoOnly.url!!))
                val audioUrl = (pickCompanionAudio(bundle.audios, videoOnly.formatSuffix)
                    ?: preferOriginalLanguage(bundle.audios))?.url
                if (audioUrl.isNullOrBlank()) {
                    videoSource
                } else {
                    MergingMediaSource(videoSource, factory.createMediaSource(MediaItem.fromUri(audioUrl)))
                }
            }
            exo.setMediaSource(source)
            exo.prepare()
        }
    }

    private fun fail() {
        Toast.makeText(this, "Stream video tidak tersedia", Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the island/lockscreen keeps the same instance and player;
        // only the system bars need to be hidden again after the stop/start cycle.
        applyFullscreen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Keep the original intent: it carries the page/local extras a later
        // recreation needs. The redirect intent only asks for focus.
        applyFullscreen()
    }

    private fun applyFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onDestroy() {
        VideoPlaybackRegistry.detach(this)
        abandonAudioFocus()
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
