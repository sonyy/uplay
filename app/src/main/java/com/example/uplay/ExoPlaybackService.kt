package com.example.uplay

import com.example.uplay.PlaylistActivity
import com.example.uplay.PlaylistStore

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

@UnstableApi
class ExoPlaybackService : Service() {

    private val crashHandler = CoroutineExceptionHandler { _, t ->
        CrashLogger.log(applicationContext, t, "playback coroutine")
        runCatching { publishError("Gagal memutar: ${t.message ?: t.javaClass.simpleName}") }
        runCatching { stopSelf() }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + crashHandler)
    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private val tickerHandler = Handler(Looper.getMainLooper())
    private var tickerRunning = false
    private val tickerRunnable = object : Runnable {
        override fun run() {
            if (!tickerRunning) return
            val player = exoPlayer ?: return
            val (pos, dur) = positionDuration(player)
            PlaybackStateHolder.progress.value = PlaybackProgress(pos, dur)
            updatePlaybackState(
                if (player.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                pos.toLong(),
                if (player.isPlaying) 1f else 0f
            )
            tickerHandler.postDelayed(this, TICK_MS)
        }
    }

    companion object {
        @Volatile var playGeneration = 0L
        @Volatile var paused = false
        const val ACTION_PLAY_INDEX = "com.example.uplay.playback.PLAY_INDEX"
        const val ACTION_PLAY_URL = "com.example.uplay.playback.PLAY_URL"
        const val ACTION_PAUSE = "com.example.uplay.playback.PAUSE"
        const val ACTION_YIELD_TO_VIDEO = "com.example.uplay.playback.YIELD_TO_VIDEO"
        const val ACTION_RESUME = "com.example.uplay.playback.RESUME"
        const val ACTION_TOGGLE = "com.example.uplay.playback.TOGGLE"
        const val ACTION_NEXT = "com.example.uplay.playback.NEXT"
        const val ACTION_PREV = "com.example.uplay.playback.PREV"
        const val ACTION_STOP = "com.example.uplay.playback.STOP"
        const val ACTION_SEEK = "com.example.uplay.playback.SEEK"
        const val EXTRA_INDEX = "index"
        const val EXTRA_VIDEO_URL = "video_url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_UPLOADER = "uploader"
        const val EXTRA_STREAM_URL = "stream_url"
        const val EXTRA_POSITION_MS = "position_ms"
        const val EXTRA_PLAYLIST_ID = "playlist_id"
        const val CHANNEL_ID = "playback"
        const val FOREGROUND_ID = 2001
        const val TICK_MS = 500L
        const val FOREGROUND_TIMEOUT_MS = 150_000L
        const val EXTENDED_WAIT_MS = 120_000L

        fun playNow(context: Context, entry: PlaylistEntry) {
            AudioStreamPlayerFacade.playNow(context, entry)
        }
    }

    private var currentGen: Long = 0

    @Volatile
    private var advanceScheduled = false

    @Volatile
    private var suppressPlayerCallbacks = false
    @Volatile
    private var navDirection: Int = 1
    private var errorSkipCount: Int = 0

    private var activeEntry: PlaylistEntry? = null
    private var activeIsLocalPlayback = false
    private var activeStreamUrl: String? = null
    private var activeLocalPath: String? = null
    private var freshRetryTried = false
    private var localFallbackTried = false
    private var recoveryInFlight = false
    private var lastTerminalCrashLoggedAt = 0L
    private val rejectedStreamUrls: MutableSet<String> = mutableSetOf()
    private val badLocalPaths: MutableSet<String> = mutableSetOf()

    // #3: uplay always yields audio to other apps/calls. Manual AudioManager focus
    // (not ExoPlayer handleAudioFocus) so loss = hard pause and we never auto-resume;
    // ExoPlayer's built-in path would duck/resume on its own. ponytail: one listener,
    // one request/paused flag — no focus stack needed for a single player.
    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                if (exoPlayer?.isPlaying == true || exoPlayer?.playWhenReady == true) {
                    pausePlaybackInternal()
                }
            }
        }
    }

    private var audioManager: AudioManager? = null
    @Volatile private var focusPausedByExternal = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (exoPlayer?.isPlaying == true || exoPlayer?.playWhenReady == true) {
                    focusPausedByExternal = true
                    pausePlaybackInternal()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (focusPausedByExternal) {
                    focusPausedByExternal = false
                }
            }
        }
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        runCatching { am.requestAudioFocus(focusRequest) }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        focusPausedByExternal = false
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        runCatching { am.abandonAudioFocusRequest(focusRequest) }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()

        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        // googlevideo returns HTTP 403 when the request carries OkHttp's default
        // "okhttp/x" User-Agent. Send a browser-style UA + referer/origin so
        // progressive audio streaming is accepted (matches AudioCache's download UA).
        val httpDataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
            .setDefaultRequestProperties(
                mapOf(
                    "User-Agent" to AudioCache.USER_AGENT,
                    "Referer" to "https://www.youtube.com/",
                    "Origin" to "https://www.youtube.com",
                    "Accept" to "*/*"
                )
            )
        // DefaultDataSource routes by scheme: file/content -> local, http(s) -> our OkHttp.
        // This prevents "Malformed URL" when a cached local path/URI is ever played.
        val dataSourceFactory = DefaultDataSource.Factory(this, httpDataSourceFactory)

        val mediaSourceFactory = ProgressiveMediaSource.Factory(dataSourceFactory)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        runCatching {
            registerReceiver(
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            )
        }

        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false
            )
            .build()
            .also { player ->
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        onExoPlayerStateChanged(state)
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (suppressPlayerCallbacks) return
                        val state = if (isPlaying) PlaybackState.STATE_PLAYING
                            else if (playbackStateOrNull() == Player.STATE_BUFFERING) PlaybackState.STATE_BUFFERING
                            else PlaybackState.STATE_PAUSED
                        syncSession(state)
                        if (isPlaying) {
                            startTicker()
                            publishState(isLoading = false, isPlaying = true)
                        } else if (state == PlaybackState.STATE_PAUSED && !paused) {
                            publishState(isLoading = false, isPlaying = false, isPaused = true)
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        onExoPlayerError(error)
                    }
                })
            }

        mediaSession = MediaSession(this, "uplay").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { resumePlaybackInternal() }
                override fun onPause() { pausePlaybackInternal() }
                override fun onSkipToNext() { playNext() }
                override fun onSkipToPrevious() { playPrev() }
                override fun onSeekTo(pos: Long) { exoPlayer?.seekTo(pos) }
                override fun onCustomAction(action: String, extras: android.os.Bundle?) {
                    @Suppress("DEPRECATION")
                    super.onCustomAction(action, extras)
                }

                override fun onStop() {
                    stopPlayback()
                    stopForegroundCompat()
                    stopSelf()
                }
            })
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setSessionActivity(mainPendingIntent())
            isActive = true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        tickerRunning = false
        scope.cancel()
        tickerHandler.removeCallbacks(tickerRunnable)
        abandonAudioFocus()
        exoPlayer?.release()
        exoPlayer = null
        mediaSession?.release()
        mediaSession = null
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun onExoPlayerStateChanged(state: Int) {
        if (suppressPlayerCallbacks) return
        if (state == Player.STATE_BUFFERING) {
            val shouldPlay = exoPlayer?.playWhenReady == true
            publishState(isLoading = !shouldPlay, isPlaying = shouldPlay)
            syncSession(PlaybackState.STATE_BUFFERING)
        } else if (state == Player.STATE_READY) {
            if (paused) {
                publishState(isLoading = false, isPlaying = false, isPaused = true)
                syncSession(PlaybackState.STATE_PAUSED)
            } else {
                startTicker()
                publishState(isLoading = false, isPlaying = true)
                syncSession(PlaybackState.STATE_PLAYING)
            }
        } else if (state == Player.STATE_ENDED) {
            scheduleAdvance()
        }
    }

    // The video player is taking over all media. Cancel in-flight resolves/advances so a
    // pending audio load cannot start under the video, pause the loaded track, and do not
    // resume on our own. The queue/entry stays intact for a later manual play.
    private fun yieldForVideo() {
        currentGen = ++playGeneration
        advanceScheduled = false
        abandonAudioFocus()
        val player = exoPlayer
        if (player == null || player.mediaItemCount == 0) {
            paused = false
            stopForegroundCompat()
            stopSelf()
            return
        }
        player.pause()
        paused = true
        publishState(isLoading = false, isPlaying = false, isPaused = true)
        // The video session owns the island/lockscreen while a video is up. An active audio
        // session here is what made island "play" resume audio instead of the paused video.
        mediaSession?.isActive = false
        stopForegroundCompat()
        stopSelf()
    }

    private fun pausePlaybackInternal() {
        exoPlayer?.pause()
        paused = true
        publishState(isLoading = false, isPlaying = false, isPaused = true)
        syncSession(PlaybackState.STATE_PAUSED)
    }

    private fun resumePlaybackInternal() {
        requestAudioFocus()
        paused = false
        val player = exoPlayer
        if (player == null || player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) {
            playIndex(PlaylistStore.queueIndex(applicationContext))
            return
        }
        player.playWhenReady = true
        startTicker()
        publishState(isLoading = false, isPlaying = true)
        syncSession(PlaybackState.STATE_PLAYING)
    }

    private fun togglePlaybackInternal() {
        val player = exoPlayer
        val playing = player != null && (player.isPlaying || (player.playWhenReady && !paused))
        if (playing) pausePlaybackInternal() else resumePlaybackInternal()
    }

    private fun playbackStateOrNull(): Int? = exoPlayer?.playbackState

    private fun syncSession(state: Int) {
        val player = exoPlayer ?: return
        val entry = entryForPlayback()
            ?: return
        updateMetadata(entry, player.duration.coerceAtLeast(0L).toInt())
        updatePlaybackState(
            state,
            player.currentPosition.coerceAtLeast(0L),
            if (state == PlaybackState.STATE_PLAYING) 1f else 0f
        )
        val nowPlaying = state == PlaybackState.STATE_PLAYING
        val nowPaused = state == PlaybackState.STATE_PAUSED
        startForegroundCompat(
            buildNotification(
                entry,
                loading = state == PlaybackState.STATE_BUFFERING,
                playing = nowPlaying,
                pausedNow = nowPaused
            )
        )
    }

    private fun entryForPlayback(): PlaylistEntry? {
        activeEntry?.let { return it }
        val appCtx = applicationContext
        PlaylistStore.queueCurrent(appCtx)?.let { return it }
        val url = PlaybackStateHolder.state.value.videoUrl ?: return null
        PlaylistStore.queueEntries(appCtx).firstOrNull { it.videoUrl == url }?.let { return it }
        return PlaylistStore.playlists(appCtx)
            .flatMap { it.entries }
            .firstOrNull { it.videoUrl == url }
    }

    private fun resetItemPlaybackState() {
        activeEntry = null
        activeIsLocalPlayback = false
        activeStreamUrl = null
        activeLocalPath = null
        freshRetryTried = false
        localFallbackTried = false
        recoveryInFlight = false
        rejectedStreamUrls.clear()
    }

    private fun buildAudioMediaItem(uri: Uri, entry: PlaylistEntry): MediaItem =
        MediaItem.fromUri(uri)
            .buildUpon()
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(entry.title)
                    .setArtist(entry.uploader)
                    .build()
            )
            .build()

    private fun findUsableLocalCandidate(entry: PlaylistEntry, excludePath: String? = null): java.io.File? {
        val candidate = AudioCache.existing(applicationContext, entry) ?: return null
        if (!AudioCache.isCompleteAudioFile(candidate)) return null
        if (candidate.absolutePath in badLocalPaths) return null
        if (excludePath != null && candidate.absolutePath == excludePath) return null
        return candidate
    }

    private fun playLocalUriOnPlayer(uri: Uri, entry: PlaylistEntry, key: String) {
        activeEntry = entry
        activeIsLocalPlayback = true
        activeLocalPath = key
        activeStreamUrl = null
        startForegroundCompat(buildNotification(entry, loading = true, playing = false, pausedNow = false))
        publishState(isLoading = true, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl)
        updateMetadata(entry, 0)
        try {
            exoPlayer?.setMediaItem(buildAudioMediaItem(uri, entry))
            exoPlayer?.prepare()
            exoPlayer?.playWhenReady = true
        } catch (t: Exception) {
            handlePlaybackFailure(t)
        }
    }

    private fun onExoPlayerError(error: PlaybackException) {
        if (suppressPlayerCallbacks) return
        if (currentGen != playGeneration) return
        handlePlaybackFailure(error)
    }

    private fun handlePlaybackFailure(cause: Throwable) {
        if (suppressPlayerCallbacks) return
        if (currentGen != playGeneration) return
        if (recoveryInFlight) return
        val appCtx = applicationContext
        val entry = entryForPlayback()
        if (entry == null) {
            publishError("Gagal memutar")
            stopSelf()
            return
        }
        activeEntry = entry

        if (activeIsLocalPlayback) {
            activeLocalPath?.let { failedPath ->
                badLocalPaths.add(failedPath)
                val stored = entry.localPath
                if (!stored.isNullOrBlank() && stored == failedPath) {
                    runCatching { PlaylistStore.updateLocalPath(appCtx, entry.videoUrl, "") }
                }
            }
        }
        activeStreamUrl?.takeIf { it.isNotBlank() }?.let { rejectedStreamUrls.add(it) }

        val httpCode = causeChainOf(cause)
            .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode
        android.util.Log.w(
            "ExoPlayback",
            "playback failure http=$httpCode local=$activeIsLocalPlayback msg=${cause.message}"
        )

        val localCandidate = findUsableLocalCandidate(entry, if (activeIsLocalPlayback) activeLocalPath else null)
        val isRemoteEntry = entry.videoUrl.startsWith("http://") || entry.videoUrl.startsWith("https://")
        val action = decidePlaybackRecovery(
            PlaybackRecoveryInput(
                wasLocalPlayback = activeIsLocalPlayback,
                canUseNetwork = NetworkPolicy.canUseNetwork(appCtx),
                isRemoteEntry = isRemoteEntry,
                localFallbackAvailable = localCandidate != null,
                freshRetryTried = freshRetryTried,
                localFallbackTried = localFallbackTried
            )
        )
        android.util.Log.w("ExoPlayback", "recovery action=$action for ${entry.videoUrl}")

        when (action) {
            PlaybackRecoveryAction.PLAY_LOCAL_CACHE -> {
                localFallbackTried = true
                if (localCandidate != null) {
                    playLocalUriOnPlayer(Uri.fromFile(localCandidate), entry, localCandidate.absolutePath)
                } else {
                    skipToNextOnError(cause)
                }
            }
            PlaybackRecoveryAction.REFRESH_STREAM -> {
                freshRetryTried = true
                recoveryInFlight = true
                val excluded = rejectedStreamUrls.toSet()
                publishState(isLoading = true, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl, isPaused = false)
                startForegroundCompat(buildNotification(entry, loading = true, playing = false, pausedNow = false))
                scope.launch {
                    val resolved = runCatching {
                        withTimeoutOrNull(20_000L) {
                            AudioPrefetcher.resolveUrlForStreaming(
                                appCtx,
                                entry,
                                forceRefresh = true,
                                excludeUrls = excluded
                            )
                        }
                    }.getOrNull()
                    val fresh = resolved?.takeIf {
                        isFreshStreamUrlUsable(it, excluded, System.currentTimeMillis() / 1000L)
                    }
                    withContext(Dispatchers.Main) {
                        if (currentGen != playGeneration) return@withContext
                        recoveryInFlight = false
                        if (fresh != null) {
                            activeStreamUrl = fresh
                            activeIsLocalPlayback = false
                            activeLocalPath = null
                            scope.launch { runCatching { AudioPrefetcher.ensureCached(appCtx, entry, foreground = false) } }
                            try {
                                exoPlayer?.setMediaItem(buildAudioMediaItem(Uri.parse(fresh), entry))
                                exoPlayer?.prepare()
                                exoPlayer?.playWhenReady = true
                            } catch (t: Exception) {
                                handlePlaybackFailure(t)
                            }
                        } else {
                            handlePlaybackFailure(cause)
                        }
                    }
                }
            }
            PlaybackRecoveryAction.SKIP_NEXT -> {
                skipToNextOnError(cause)
            }
        }
    }

    private fun skipToNextOnError(cause: Throwable? = null) {
        val ctx = applicationContext
        val queue = PlaylistStore.queueEntries(ctx)
        val maxSkips = queue.size.coerceAtLeast(1)
        if (queue.isEmpty() || errorSkipCount >= maxSkips) {
            logTerminalPlaybackError(ctx, cause)
            publishError("Tidak bisa memutar item berikutnya")
            stopSelf()
            return
        }
        errorSkipCount += 1
        val nextIdx = when (navDirection) {
            -1 -> if (PlaylistStore.shuffleEnabled()) PlaylistStore.queuePrevShuffled(ctx) else PlaylistStore.queuePrev(ctx)
            else -> if (PlaylistStore.shuffleEnabled()) PlaylistStore.queueNextShuffled(ctx) else PlaylistStore.queueNext(ctx)
        }
        if (nextIdx >= 0) {
            playIndex(nextIdx)
        } else {
            logTerminalPlaybackError(ctx, cause)
            publishError("Tidak bisa memutar item berikutnya")
            stopSelf()
        }
    }

    private fun logTerminalPlaybackError(ctx: Context, cause: Throwable?) {
        val now = System.currentTimeMillis()
        if (now - lastTerminalCrashLoggedAt < 10_000L) return
        lastTerminalCrashLoggedAt = now
        CrashLogger.log(ctx, cause ?: IllegalStateException("Playback terminated"), "exoplayer error")
    }

    // Expected YouTube failures should read as guidance, not as a raw extractor stack message.
    private fun playbackErrorMessage(msg: String): String = when {
        msg.contains("Sign in to confirm", true) ->
            "YouTube minta verifikasi (bukan bot). Coba lagi nanti."
        msg.contains("UNPLAYABLE", true) || msg.contains("not available", true) ->
            "Video tidak tersedia untuk akun/IP ini."
        msg.contains("403", true) ->
            "Stream kedaluwarsa. Coba putar lagi."
        else -> "Gagal memutar audio: $msg"
    }

    private fun scheduleAdvance() {
        if (advanceScheduled) return
        advanceScheduled = true
        val gen = playGeneration
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (gen != playGeneration) {
                advanceScheduled = false
                return@post
            }
            val player = exoPlayer
            if (player == null || player.playbackState != Player.STATE_ENDED) {
                advanceScheduled = false
                return@post
            }
            advanceScheduled = false
            playNext()
        }
    }

    private fun playNext() {
        navDirection = 1
        errorSkipCount = 0
        val queue = PlaylistStore.queueEntries(applicationContext)
        val next = if (PlaylistStore.shuffleEnabled()) {
            PlaylistStore.queueNextShuffled(applicationContext)
        } else {
            PlaylistStore.queueNext(applicationContext)
        }
        if (queue.isNotEmpty() && next >= 0) {
            playIndex(next)
        } else {
            publishState(isLoading = false, isPlaying = false)
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun playPrev() {
        navDirection = -1
        errorSkipCount = 0
        val queue = PlaylistStore.queueEntries(applicationContext)
        val prev = if (PlaylistStore.shuffleEnabled()) {
            PlaylistStore.queuePrevShuffled(applicationContext)
        } else {
            PlaylistStore.queuePrev(applicationContext)
        }
        if (queue.isNotEmpty() && prev >= 0) {
            playIndex(prev)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android kills a startForegroundService() caller that does not reach startForeground()
        // within ~5s. Enter the foreground before any store read or network resolution.
        startForegroundCompat(buildStartupNotification())
        when (intent?.action) {
            ACTION_PLAY_INDEX -> {
                navDirection = 0
                errorSkipCount = 0
                val playlistId = intent.getStringExtra(EXTRA_PLAYLIST_ID)
                val idx = intent.getIntExtra(EXTRA_INDEX, PlaylistStore.queueIndex(applicationContext))
                val url = intent.getStringExtra(EXTRA_VIDEO_URL)
                if (!playlistId.isNullOrBlank()) {
                    val entry = PlaylistStore.playUrlFromPlaylist(applicationContext, playlistId, url.orEmpty())
                        ?: PlaylistStore.playFromPlaylist(applicationContext, playlistId, idx)
                    if (entry == null) {
                        publishError("Playlist kosong")
                        stopSelf()
                    } else {
                        playIndex(PlaylistStore.queueIndexOfUrl(applicationContext, entry.videoUrl), entry.videoUrl)
                    }
                } else {
                    playIndex(idx, url)
                }
            }
            ACTION_PLAY_URL -> {
                navDirection = 0
                errorSkipCount = 0
                val url = intent.getStringExtra(EXTRA_VIDEO_URL).orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                val uploader = intent.getStringExtra(EXTRA_UPLOADER).orEmpty()
                val stream = intent.getStringExtra(EXTRA_STREAM_URL)
                val entry = PlaylistEntry(url, title, uploader, stream)
                val idx = PlaylistStore.addOrReplace(applicationContext, entry)
                playIndex(idx, url)
            }
            ACTION_PAUSE -> pausePlaybackInternal()
            ACTION_YIELD_TO_VIDEO -> yieldForVideo()
            ACTION_RESUME -> resumePlaybackInternal()
            ACTION_TOGGLE -> togglePlaybackInternal()
            ACTION_NEXT -> playNext()
            ACTION_PREV -> playPrev()
            ACTION_SEEK -> {
                val pos = intent.getIntExtra(EXTRA_POSITION_MS, 0)
                exoPlayer?.seekTo(pos.toLong())
            }
            ACTION_STOP -> {
                stopPlayback()
                stopSelf()
                stopForegroundCompat()
            }
        }
        return START_STICKY
    }

    private fun playIndex(index: Int, targetUrl: String? = null) {
        val appCtx = applicationContext
        currentGen = ++playGeneration
        advanceScheduled = false
        resetItemPlaybackState()
        suppressPlayerCallbacks = true
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        suppressPlayerCallbacks = false

        PlaylistStore.load(appCtx)
        val list = PlaylistStore.queueEntries(appCtx)
        val resolvedIndex = if (!targetUrl.isNullOrBlank()) {
            list.indexOfFirst { it.videoUrl == targetUrl }
        } else {
            index
        }
        if (list.isEmpty() || resolvedIndex !in list.indices) {
            publishError("Playlist kosong")
            stopSelf()
            return
        }
        val target = list[resolvedIndex]
        val targetUriPlayable = LocalFolderImporter.localUriOf(target) != null || target.videoUrl.startsWith("content://")
        val targetFilePlayable = target.localPath?.takeIf { it.isNotBlank() }
            ?.let { AudioCache.isCompleteAudioFile(java.io.File(it)) } == true ||
            AudioCache.existing(appCtx, target) != null
        if (!targetUriPlayable && !targetFilePlayable && !NetworkPolicy.canUseNetwork(appCtx)) {
            publishError(NetworkPolicy.BLOCKED_MESSAGE)
            stopSelf()
            return
        }
        requestAudioFocus()
        PlaylistStore.queueSetCurrent(appCtx, resolvedIndex)
        val currentList = PlaylistStore.queueEntries(appCtx)
        val entry = currentList.firstOrNull { it.videoUrl == target.videoUrl } ?: target
        activeEntry = entry
        paused = false

        val localUri = LocalFolderImporter.localUriOf(entry)
        if (localUri != null) {
            playLocalUriOnPlayer(localUri, entry, localUri.toString())
            return
        }

        if (entry.videoUrl.startsWith("content://")) {
            val contentUri = Uri.parse(entry.videoUrl)
            playLocalUriOnPlayer(contentUri, entry, contentUri.toString())
            return
        }

        val localPath = entry.localPath?.takeIf { it.isNotBlank() }
        if (localPath != null) {
            val localFile = java.io.File(localPath)
            if (!AudioCache.isCompleteAudioFile(localFile)) {
                runCatching { PlaylistStore.updateLocalPath(appCtx, entry.videoUrl, "") }
            }
        }
        val localPointerFile = localPath
            ?.takeIf { it.isNotBlank() }
            ?.let { java.io.File(it) }
            ?.takeIf { AudioCache.isCompleteAudioFile(it) && it.absolutePath !in badLocalPaths }
        if (localPointerFile != null) {
            playLocalUriOnPlayer(Uri.fromFile(localPointerFile), entry, localPointerFile.absolutePath)
            return
        }

        startForegroundCompat(buildNotification(entry, loading = true, playing = false, pausedNow = false))
        publishState(isLoading = true, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl)
        updateMetadata(entry, 0)

        val local = AudioCache.existing(appCtx, entry.copy(localPath = null))?.takeIf { it.absolutePath !in badLocalPaths }
        if (local != null) {
            playLocalUriOnPlayer(Uri.fromFile(local), entry, local.absolutePath)
            return
        }

        scope.launch {
            val excluded = rejectedStreamUrls.toSet()
            val streamUrl: String?
            val plan: PostResolvePlan
            try {
                streamUrl = withTimeoutOrNull(30_000L) {
                    AudioPrefetcher.resolveUrlForStreaming(appCtx, entry, excludeUrls = excluded)
                }
                plan = postResolvePlaybackPlan(streamUrl, currentGen == playGeneration)
            } catch (t: Exception) {
                if (t is CancellationException) throw t
                withContext(Dispatchers.Main) {
                    if (currentGen == playGeneration) {
                        handlePlaybackFailure(t)
                    }
                }
                return@launch
            }
            if (streamUrl != null && !isFreshStreamUrlUsable(streamUrl, rejectedStreamUrls.toSet(), System.currentTimeMillis() / 1000L)) {
                withContext(Dispatchers.Main) {
                    if (currentGen == playGeneration) {
                        handlePlaybackFailure(IllegalStateException("Stream URL rejected"))
                    }
                }
                return@launch
            }
            val refreshed = PlaylistStore.queueEntries(appCtx).firstOrNull { it.videoUrl == entry.videoUrl }
                ?: PlaylistStore.playlists(appCtx).flatMap { it.entries }.firstOrNull { it.videoUrl == entry.videoUrl }
                ?: entry
            if (plan.cacheInBackground) {
                scope.launch { runCatching { AudioPrefetcher.ensureCached(appCtx, refreshed, foreground = false) } }
            }
            if (plan.playStreamNow && streamUrl != null) {
                withContext(Dispatchers.Main) {
                    if (currentGen == playGeneration) {
                        activeStreamUrl = streamUrl
                        activeIsLocalPlayback = false
                        activeLocalPath = null
                        activeEntry = refreshed
                        startForegroundCompat(buildNotification(refreshed, loading = true, playing = false, pausedNow = false))
                        try {
                            exoPlayer?.setMediaItem(buildAudioMediaItem(Uri.parse(streamUrl), refreshed))
                            exoPlayer?.prepare()
                            exoPlayer?.playWhenReady = true
                        } catch (t: Exception) {
                            handlePlaybackFailure(t)
                        }
                    }
                }
                return@launch
            }
            if (!plan.downloadThenPlay) return@launch
            var file = withTimeoutOrNull(FOREGROUND_TIMEOUT_MS) {
                AudioPrefetcher.ensureCached(appCtx, entry, foreground = true)
            }?.takeIf { AudioCache.isCompleteAudioFile(it) }
            if (file == null && currentGen == playGeneration && AudioPrefetcher.isRunning(entry.videoUrl)) {
                file = withTimeoutOrNull(EXTENDED_WAIT_MS) {
                    AudioPrefetcher.ensureCached(appCtx, entry, foreground = true)
                }?.takeIf { AudioCache.isCompleteAudioFile(it) }
            }
            if (currentGen != playGeneration) return@launch
            val ready = file ?: findUsableLocalCandidate(entry)
            if (ready == null) {
                withContext(Dispatchers.Main) {
                    if (currentGen == playGeneration) {
                        handlePlaybackFailure(IllegalStateException("Audio download failed: ${entry.videoUrl}"))
                    }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (currentGen == playGeneration) {
                    activeEntry = refreshed
                    activeIsLocalPlayback = true
                    activeLocalPath = ready.absolutePath
                    activeStreamUrl = null
                    startForegroundCompat(buildNotification(refreshed, loading = true, playing = false, pausedNow = false))
                    try {
                        exoPlayer?.setMediaItem(buildAudioMediaItem(Uri.fromFile(ready), refreshed))
                        exoPlayer?.prepare()
                        exoPlayer?.playWhenReady = true
                    } catch (e: Exception) {
                        handlePlaybackFailure(e)
                    }
                }
            }
        }
    }

    private fun stopPlayback() {
        currentGen = ++playGeneration
        resetItemPlaybackState()
        abandonAudioFocus()
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        paused = false
        PlaybackStateHolder.state.value = PlaybackUiState()
        PlaybackStateHolder.progress.value = PlaybackProgress(0, 0)
        updatePlaybackState(PlaybackState.STATE_STOPPED, 0L, 0f)
        stopForegroundCompat()
    }

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        tickerHandler.post(tickerRunnable)
    }

    private fun positionDuration(player: ExoPlayer): Pair<Int, Int> {
        val pos = player.currentPosition.coerceAtLeast(0).toInt()
        val dur = player.duration.coerceAtLeast(0).toInt()
        return pos to dur
    }

    private fun publishState(
        isLoading: Boolean,
        isPlaying: Boolean,
        title: String = "",
        videoUrl: String? = null,
        isPaused: Boolean = false
    ) {
        val entry = entryForPlayback()
        val prev = PlaybackStateHolder.state.value
        val resolvedVideoUrl = videoUrl ?: entry?.videoUrl ?: prev.videoUrl
        val resolvedTitle = title.ifBlank { entry?.title?.ifBlank { prev.title } ?: prev.title }
        PlaybackStateHolder.state.value = PlaybackUiState(
            isLoading = if (isPlaying) false else isLoading,
            isPlaying = isPlaying,
            isPaused = isPaused,
            title = resolvedTitle.ifBlank { "Audio" },
            videoUrl = resolvedVideoUrl,
            uploader = entry?.uploader.orEmpty().ifBlank { prev.uploader }
        )
    }

    private fun publishError(message: String) {
        val entry = entryForPlayback()
        val prev = PlaybackStateHolder.state.value
        val resolvedVideoUrl = entry?.videoUrl ?: prev.videoUrl
        val resolvedTitle = entry?.title?.ifBlank { prev.title } ?: prev.title
        PlaybackStateHolder.state.value = PlaybackUiState(
            isLoading = false,
            isPlaying = false,
            isPaused = false,
            title = resolvedTitle.ifBlank { "Audio" },
            videoUrl = resolvedVideoUrl,
            uploader = entry?.uploader.orEmpty().ifBlank { prev.uploader },
            error = message
        )
    }

    private fun updateMetadata(entry: PlaylistEntry, durationMs: Int) {
        mediaSession?.setMetadata(
            android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, entry.title.ifBlank { "Audio" })
                .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, entry.uploader.ifBlank { "YouTube" })
                .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, durationMs.toLong())
                .build()
        )
    }

    private fun updatePlaybackState(state: Int, positionMs: Long, speed: Float) {
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        val ps = PlaybackState.Builder()
            .setActions(actions)
            .setState(state, positionMs.coerceAtLeast(0L), speed)
            .build()
        mediaSession?.setPlaybackState(ps)
    }

    private fun buildStartupNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Uplay")
            .setContentText("Menyiapkan pemutaran…")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(mainPendingIntent())
            .build()

    private fun buildNotification(entry: PlaylistEntry, loading: Boolean, playing: Boolean, pausedNow: Boolean): Notification {
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(entry.title.ifBlank { "Audio" }.take(80))
            .setContentText(entry.uploader.ifBlank { if (loading) "Memuat..." else "" })
            .setOnlyAlertOnce(true)
            .setOngoing(playing || loading)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(mainPendingIntent())

        for (action in PlaybackNotificationActions.transport(playing)) {
            builder.addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, action.iconRes),
                    action.title,
                    actionPending(action.action)
                ).build()
            )
        }
        mediaSession?.let { session ->
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2, 3)
            )
        }
        return builder.build()
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(FOREGROUND_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(FOREGROUND_ID, notification)
            }
        } catch (_: Exception) {
            try { startForeground(FOREGROUND_ID, notification) } catch (_: Exception) {}
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun actionPending(action: String): PendingIntent {
        val intent = Intent(this, ExoPlaybackService::class.java).apply { this.action = action }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getService(this, action.hashCode(), intent, flags)
    }

    private fun mainPendingIntent(): PendingIntent {
        val activeId = PlaylistStore.activePlaylistId(this)
        val intent: Intent = if (activeId != PlaylistStore.MAIN_ID && activeId.isNotBlank()) {
            Intent(this, PlaylistActivity::class.java).apply {
                putExtra(PlaylistActivity.EXTRA_PLAYLIST_ID, activeId)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        } else {
            packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            } ?: Intent()
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(this, 7001, intent, flags)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, "Pemutar Audio", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Streaming audio di background"
            nm.createNotificationChannel(ch)
        }
    }
}
