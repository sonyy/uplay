package com.example.uplay

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.util.Rational
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.uplay.databinding.ActivityVideoBinding
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.SubtitleOption
import com.example.uplay.extractor.VideoOption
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
        const val EXTRA_AUTOPLAY = "autoplay"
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
    private var retriedExpiredStream = false
    private var pendingSeekMs = 0L
    private var seekApplied = false
    private var pendingPlay = true
    private var subtitleOptions: List<SubtitleOption> = emptyList()
    private var selectedSubtitleIndex = -1
    private var currentVideoUrl: String? = null
    private var currentAudioUrl: String? = null
    private var qualityOptions: List<VideoOption> = emptyList()
    private var selectedQualityHeight = -1
    private var audioOptions: List<AudioOption> = emptyList()
    private var selectedAudioUrl: String? = null
    private var reachedReady = false
    private var bufferingSinceMs = 0L
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val statePrefs by lazy { getSharedPreferences("video_state", MODE_PRIVATE) }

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
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusPausedByExternal = false
                // If focus arrived after prepare (or was denied at start), playback may be
                // armed but never started; re-arm it so buffering ends on its own.
                val exo = player
                if (!reachedReady && exo != null && exo.playbackState != androidx.media3.common.Player.STATE_ENDED) {
                    exo.play()
                }
            }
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

        // Restore the exact position/state of this item when the activity is recreated
        // (island tap, task relaunch, process death) — "state terakhir" means continue in place.
        val itemKey = pageUrl ?: localUri
        if (statePrefs.getString("itemKey", null) == itemKey) {
            pendingSeekMs = statePrefs.getLong("position", 0L)
            pendingPlay = statePrefs.getBoolean("playing", true)
        }
        // An explicit open (playlist row, search result, island redirect that carries it)
        // means "play now": do not inherit a paused state left over from an old session.
        if (intent.getBooleanExtra(EXTRA_AUTOPLAY, false)) pendingPlay = true

        binding = ActivityVideoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        supportActionBar?.hide()
        // Fullscreen immediately, in the orientation last chosen (default landscape).
        requestedOrientation = if (statePrefs.getString("orientation", "landscape") == "portrait") {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        VideoPlaybackRegistry.attach(this)
        binding.btnClose.setOnClickListener { exitVideo() }
        // Built-in PlayerView buttons: they hide/show with the rest of the controller,
        // which is exactly the behaviour the custom buttons could not match.
        binding.playerView.setFullscreenButtonClickListener {
            toggleOrientation()
        }
        binding.btnQuality.setOnClickListener { showQualityPicker() }
        binding.btnSubtitle.setOnClickListener { showSubtitlePicker() }
        binding.btnAudio.setOnClickListener { showAudioPicker() }
        // Quality hides/shows with the controller: in fullscreen it auto-hides like
        // play/pause/seek instead of floating over the video.
        // The gear/overflow menu (Sound, speed, ...) is unused here; hide its button so
        // fullscreen stays clean. Audio language lives on the Audio button instead.
        binding.playerView.findViewById<android.view.View>(
            androidx.media3.ui.R.id.exo_overflow_show
        )?.visibility = android.view.View.GONE
        binding.playerView.setControllerVisibilityListener(object : androidx.media3.ui.PlayerView.ControllerVisibilityListener {
            override fun onVisibilityChanged(visibility: Int) {
                val show = visibility == android.view.View.VISIBLE
                binding.btnQuality.visibility =
                    if (show && qualityOptions.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                binding.btnSubtitle.visibility =
                    if (show && subtitleOptions.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                binding.btnAudio.visibility =
                    if (show && audioOptions.size > 1 && pickedQuality()?.isVideoOnly == true)
                        android.view.View.VISIBLE else android.view.View.GONE
            }
        })

        audioManager = getSystemService(AudioManager::class.java)
        val focusGranted = requestAudioFocus()

        // Headphone unplug must pause like it does for the audio path.
        // ponytail: arm playWhenReady BEFORE prepare regardless of focus grant — the old
        // "focusGranted && pendingPlay" left the stream buffering forever when focus was
        // delayed/denied (the #79 stall); the listener below turns it off if focus is lost.
        val exo = ExoPlayer.Builder(this).setHandleAudioBecomingNoisy(true).build()
        player = exo
        binding.playerView.player = exo
        binding.loadingOverlay.visibility = android.view.View.VISIBLE
        setupMediaSession(exo)
        exo.playWhenReady = pendingPlay
        exo.addListener(pipVideoSizeListener)
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onRenderedFirstFrame() {
                hideLoading()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_READY) hideLoading()
                else if (state == androidx.media3.common.Player.STATE_BUFFERING) {
                    showLoading()
                }
            }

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
                // Expired signed YouTube stream URLs often surface as HTTP 403/410.
                // Re-resolve once and retry instead of failing the whole playback.
                if (!retriedExpiredStream && pageUrl != null) {
                    val isExpired = error.errorCodeName.contains("BAD_HTTP_STATUS") ||
                        error.message?.contains("403") == true ||
                        error.message?.contains("410") == true
                    if (isExpired) {
                        retriedExpiredStream = true
                        Toast.makeText(
                            this@VideoPlayerActivity,
                            "Link video kedaluwarsa, memuat ulang...",
                            Toast.LENGTH_SHORT
                        ).show()
                        resolveAndPlay(exo, pageUrl)
                        return
                    }
                }
                reportVideoFailure("player error ${error.errorCodeName}: ${error.message ?: ""}")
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
            ContextCompat.startForegroundService(
                this@VideoPlayerActivity,
                Intent(this@VideoPlayerActivity, VideoPlaybackService::class.java).apply {
                    action = VideoPlaybackService.ACTION_START
                    putExtra(VideoPlaybackService.EXTRA_TOKEN, sessionToken)
                    putExtra(VideoPlaybackService.EXTRA_TITLE, title)
                    intent.getStringExtra(EXTRA_PAGE_URL)?.let { putExtra(VideoPlaybackService.EXTRA_PAGE_URL, it) }
                    intent.getStringExtra(EXTRA_LOCAL_URI)?.let { putExtra(VideoPlaybackService.EXTRA_LOCAL_URI, it) }
                }
            )
        }
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                publishSessionState(exo, isPlaying)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == androidx.media3.common.Player.STATE_READY) {
                    reachedReady = true
                    bufferingSinceMs = 0L
                    if (!seekApplied && pendingSeekMs > 0) {
                        seekApplied = true
                        exo.seekTo(pendingSeekMs.coerceAtMost(exo.duration.coerceAtLeast(0L)))
                    }
                }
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

    private fun exitVideo() {
        player?.pause()
        finish()
    }

    private val pipVideoSizeListener = object : androidx.media3.common.Player.Listener {
        override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
            if (size.width > 0 && size.height > 0 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                pipParams = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(size.width, size.height))
                    .build()
            }
        }
    }

    private var pipParams: PictureInPictureParams? = null

    private fun showLoading() {
        binding.loadingOverlay.visibility = android.view.View.VISIBLE
    }

    private fun hideLoading() {
        binding.loadingOverlay.visibility = android.view.View.GONE
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPipIfPossible()
    }

    private fun enterPipIfPossible() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        if (isInPictureInPictureMode) return
        val exo = player ?: return
        if (!exo.isPlaying) return
        runCatching {
            val params = pipParams ?: PictureInPictureParams.Builder().build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.loadingOverlay.visibility = android.view.View.GONE
            binding.btnClose.visibility = android.view.View.GONE
        } else {
            binding.btnClose.visibility = android.view.View.VISIBLE
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O || !isInPictureInPictureMode) {
            super.onBackPressed()
        }
    }

    private fun toggleOrientation() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        statePrefs.edit().putString("orientation", if (landscape) "portrait" else "landscape").apply()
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
        if (!NetworkPolicy.canUseNetwork(this)) {
            Toast.makeText(this, NetworkPolicy.BLOCKED_MESSAGE, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        lifecycleScope.launch {
            val bundle = withContext(Dispatchers.IO) {
                runCatching { Extractor.getStream(pageUrl) }.getOrNull()
            }
            if (bundle == null) {
                fail("resolve gagal (null bundle)")
                return@launch
            }
            subtitleOptions = bundle.subtitles
            if (subtitleOptions.isNotEmpty()) binding.btnSubtitle.visibility = android.view.View.VISIBLE
            selectedSubtitleIndex = run {
                val savedLang = statePrefs.getString("subtitleLanguage", null)
                val idx = subtitleOptions.indexOfFirst { it.languageCode == savedLang }
                if (idx >= 0) idx else -1
            }
            qualityOptions = buildQualityOptions(bundle)
            selectedQualityHeight = statePrefs.getInt("qualityHeight", -1)
            binding.btnQuality.text = qualityLabel(pickedQuality())
            binding.btnQuality.visibility =
                if (qualityOptions.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE

            val factory = ProgressiveMediaSource.Factory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
            val picked = pickedQuality()
            if (picked == null) {
                fail("tidak ada stream video yang bisa diputar")
                return@launch
            }
            currentVideoUrl = picked.url
            audioOptions = bundle.audios.filter { !it.url.isNullOrBlank() }
            selectedAudioUrl = statePrefs.getString("audioUrl", null)
                ?.takeIf { saved -> audioOptions.any { it.url == saved } }
            currentAudioUrl = if (picked.isVideoOnly) {
                pickedAudio()?.url
                    ?: (pickCompanionAudio(audioOptions, picked.formatSuffix)
                        ?: preferOriginalLanguage(audioOptions))?.url
            } else {
                null
            }
            binding.btnAudio.visibility =
                if (picked.isVideoOnly && audioOptions.size > 1) android.view.View.VISIBLE else android.view.View.GONE
            exo.setMediaSource(buildSource(factory, currentVideoUrl!!, currentAudioUrl))
            exo.prepare()
            // Nothing may clear this between prepare and READY: an unlucky focus/order race
            // left the player buffering forever until a manual +15s seek restarted loading.
            if (pendingPlay) exo.playWhenReady = true
            mainHandler.postDelayed(bufferingWatchdog, 3_000L)
            applySavedSubtitleChoice(exo)
        }
    }

    private fun subtitleMime(sub: SubtitleOption): String {
        sub.mimeType.takeIf { it.isNotBlank() }?.let { return it }
        val url = sub.url.lowercase()
        return when {
            url.contains("fmt=srt") || url.substringBefore('?').endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            url.contains("fmt=ttml") || url.substringBefore('?').endsWith(".ttml") ||
                url.substringBefore('?').endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.TEXT_VTT
        }
    }

    // All tracks go on the item; the built-in dialog can only list what the player
    // actually sees. Selecting one stays a track-selection change, never a rebuild.
    private fun mediaItemWithSubtitles(videoUrl: String): MediaItem {
        val builder = MediaItem.fromUri(videoUrl).buildUpon()
        if (subtitleOptions.isNotEmpty()) {
            builder.setSubtitleConfigurations(
                subtitleOptions.map { sub ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                        .setMimeType(subtitleMime(sub))
                        .setLanguage(sub.languageCode ?: "und")
                        .setLabel(sub.label)
                        .build()
                }
            )
        }
        return builder.build()
    }

    private fun applySavedSubtitleChoice(exo: ExoPlayer) {
        if (subtitleOptions.isEmpty()) return
        val params = exo.trackSelectionParameters.buildUpon()
        val disabled = statePrefs.getBoolean("subtitleDisabled", false)
        if (disabled || selectedSubtitleIndex < 0) {
            // An explicit saved choice of -1/disabled means OFF; a missing pref means the
            // user never picked, in which case leave TEXT enabled for the picker.
            val everPicked = statePrefs.contains("subtitleLanguage") || statePrefs.contains("subtitleDisabled")
            if (disabled || everPicked) {
                params.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                params.setPreferredTextLanguages()
            }
        } else {
            val chosen = subtitleOptions.getOrNull(selectedSubtitleIndex)
            params.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
            val lang = chosen?.languageCode
            if (!lang.isNullOrBlank()) params.setPreferredTextLanguages(lang)
        }
        exo.trackSelectionParameters = params.build()
    }

    private fun buildSource(
        factory: ProgressiveMediaSource.Factory,
        videoUrl: String,
        audioUrl: String?,
    ): androidx.media3.exoplayer.source.MediaSource {
        val videoSource = factory.createMediaSource(mediaItemWithSubtitles(videoUrl))
        if (audioUrl.isNullOrBlank()) return videoSource
        return MergingMediaSource(videoSource, factory.createMediaSource(MediaItem.fromUri(audioUrl)))
    }

    // ponytail: one merged, deduped ladder (progressive wins ties at the same height);
    // quality is a saved target height, so the same choice applies to the next video too.
    // One entry per resolution: the choice offered to the user is quality, not container.
    // MP4 wins ties (hardware decode everywhere); WebM/VP9 stays as the fallback.
    private fun buildQualityOptions(bundle: com.example.uplay.extractor.StreamBundle): List<VideoOption> {
        val all = (bundle.progressiveVideos.filter { !it.url.isNullOrBlank() } +
            bundle.videoOnly.filter { !it.url.isNullOrBlank() })
        fun rank(o: VideoOption): Int = when {
            !o.isVideoOnly && o.formatSuffix.equals("mp4", true) -> 0
            !o.isVideoOnly -> 1
            o.formatSuffix.equals("mp4", true) -> 2
            else -> 3
        }
        return all.sortedWith(
            compareByDescending<VideoOption> { it.height }.thenBy { rank(it) }
        ).distinctBy { it.height }
    }

    private fun pickedQuality(): VideoOption? {
        if (qualityOptions.isEmpty()) return null
        if (selectedQualityHeight < 0) return qualityOptions.first()
        return qualityOptions.firstOrNull { it.height <= selectedQualityHeight } ?: qualityOptions.first()
    }

    private fun qualityLabel(option: VideoOption?): String =
        option?.quality?.takeIf { it.isNotBlank() } ?: "Kualitas"

    private fun showQualityPicker() {
        val exo = player ?: return
        if (qualityOptions.isEmpty()) return
        val videoLabels = qualityOptions.map { it.quality.ifBlank { "${it.height}p" } }.toMutableList()
        videoLabels.add(0, "Otomatis (tertinggi)")
        val target = selectedQualityHeight
        val checkedVideo = if (target < 0) 0 else {
            val idx = qualityOptions.indexOfFirst { it.height == target }
            if (idx >= 0) idx + 1 else 0
        }

        fun applyAndDismiss() {
            val picked = pickedQuality() ?: return
            val factory = ProgressiveMediaSource.Factory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
            pendingSeekMs = exo.currentPosition
            seekApplied = false
            val wasPlaying = exo.playWhenReady
            currentVideoUrl = picked.url
            currentAudioUrl = if (picked.isVideoOnly) pickedAudio()?.url ?: currentAudioUrl else null
            exo.setMediaSource(buildSource(factory, picked.url!!, currentAudioUrl))
            exo.prepare()
            exo.playWhenReady = wasPlaying
            applySavedSubtitleChoice(exo)
            binding.btnQuality.text = qualityLabel(picked)
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Kualitas video")
            .setSingleChoiceItems(videoLabels.toTypedArray(), checkedVideo) { dialog, which ->
                selectedQualityHeight = if (which == 0) -1 else qualityOptions[which - 1].height
                statePrefs.edit().putInt("qualityHeight", selectedQualityHeight).apply()
                applyAndDismiss()
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showAudioLanguagePicker(
        exo: ExoPlayer,
        checked: Int,
        onChosen: () -> Unit
    ) {
        val labels = audioOptions.map { audioLanguageLabel(it) }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Bahasa audio")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val chosen = audioOptions.getOrNull(which) ?: return@setSingleChoiceItems
                selectedAudioUrl = chosen.url
                statePrefs.edit().putString("audioUrl", chosen.url).apply()
                dialog.dismiss()
                onChosen()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showSubtitlePicker() {
        val exo = player ?: return
        if (subtitleOptions.isEmpty()) return
        val labels = (listOf("Mati") + subtitleOptions.map { it.label }).toTypedArray()
        val checked = (selectedSubtitleIndex + 1).coerceIn(0, labels.lastIndex)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Subtitle")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                selectedSubtitleIndex = which - 1
                val chosenLang = subtitleOptions.getOrNull(selectedSubtitleIndex)?.languageCode
                statePrefs.edit()
                    .putBoolean("subtitleDisabled", selectedSubtitleIndex < 0)
                    .apply {
                        if (chosenLang != null) putString("subtitleLanguage", chosenLang)
                        else remove("subtitleLanguage")
                    }
                    .apply()
                applySavedSubtitleChoice(exo)
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showAudioPicker() {
        val exo = player ?: return
        val videoUrl = currentVideoUrl ?: return
        if (audioOptions.size <= 1) return
        val checked = audioOptions.indexOfFirst { it.url == currentAudioUrl }.coerceAtLeast(0)
        showAudioLanguagePicker(exo, checked) {
            val factory = ProgressiveMediaSource.Factory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
            pendingSeekMs = exo.currentPosition
            seekApplied = false
            val wasPlaying = exo.playWhenReady
            currentAudioUrl = pickedAudio()?.url ?: return@showAudioLanguagePicker
            exo.setMediaSource(buildSource(factory, videoUrl, currentAudioUrl))
            exo.prepare()
            exo.playWhenReady = wasPlaying
            applySavedSubtitleChoice(exo)
        }
    }

    private fun reportVideoFailure(reason: String) {
        val sb = StringBuilder()
        sb.appendLine("Uplay crash report")
        sb.appendLine("time   : " + java.util.Date().toString())
        sb.appendLine("note   : video play failed")
        sb.appendLine("reason : " + reason.replace("\n", " "))
        sb.appendLine("pageUrl: " + (intent.getStringExtra(EXTRA_PAGE_URL) ?: intent.getStringExtra(EXTRA_LOCAL_URI) ?: ""))
        sb.appendLine("title  : " + (intent.getStringExtra(EXTRA_TITLE) ?: ""))
        sb.appendLine("device : " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        sb.appendLine("android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
        sb.appendLine("stack  : " + Thread.currentThread().stackTrace.take(14).joinToString("\n"))
        CrashReporter.send(sb.toString())
    }

    private fun pickedAudio(): AudioOption? =
        audioOptions.firstOrNull { it.url == selectedAudioUrl }

    // Language first: what the uploader actually offered (track name / locale),
    // e.g. "English (Original)", not container or bitrate trivia.
    private fun audioLanguageLabel(o: AudioOption): String {
        val lang = o.trackName?.takeIf { it.isNotBlank() }
            ?: o.locale?.let { runCatching { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH) }.getOrNull() }
                ?.takeIf { it.isNotBlank() && !it.equals("und", true) }
        val type = o.trackType?.takeIf { it.isNotBlank() }
        return listOfNotNull(lang, type?.let { "($it)" }).joinToString(" ").ifBlank { "Default" }
    }

    private fun fail(reason: String = "Stream video tidak tersedia") {
        reportVideoFailure(reason)
        Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        finish()
    }

    private val bufferingWatchdog = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val exo = player ?: return
            if (exo.playbackState == androidx.media3.common.Player.STATE_IDLE) return
            if (exo.playbackState == androidx.media3.common.Player.STATE_ENDED) return
            if (exo.playbackState == androidx.media3.common.Player.STATE_BUFFERING) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (bufferingSinceMs == 0L) {
                    bufferingSinceMs = now
                } else if (now - bufferingSinceMs > 6_000L) {
                    bufferingSinceMs = now
                    if (pendingPlay) exo.playWhenReady = true
                    val here = exo.currentPosition
                    if (here > 0L) exo.seekTo((here + 250L).coerceAtMost(exo.duration.coerceAtLeast(0L)))
                }
                mainHandler.postDelayed(this, 6_000L)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        player?.let { exo ->
            statePrefs.edit()
                .putString("itemKey", intent.getStringExtra(EXTRA_PAGE_URL) ?: intent.getStringExtra(EXTRA_LOCAL_URI))
                .putLong("position", exo.currentPosition)
                .putBoolean("playing", exo.playWhenReady)
                .apply()
        }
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
        mainHandler.removeCallbacks(bufferingWatchdog)
        VideoPlaybackRegistry.detach(this)
        stopService(
            Intent(this, VideoPlaybackService::class.java).apply {
                action = VideoPlaybackService.ACTION_STOP
            }
        )
        abandonAudioFocus()
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
