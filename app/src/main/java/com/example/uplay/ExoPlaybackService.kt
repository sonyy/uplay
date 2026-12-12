package com.example.uplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
        const val ACTION_RESUME = "com.example.uplay.playback.RESUME"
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
    private var retriedGeneration: Long = -1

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

        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
            .also { player ->
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        onExoPlayerStateChanged(state)
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        syncSession(
                            if (isPlaying) PlaybackState.STATE_PLAYING
                            else if (playbackStateOrNull() == Player.STATE_BUFFERING) PlaybackState.STATE_BUFFERING
                            else PlaybackState.STATE_PAUSED
                        )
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
        scope.cancel()
        tickerHandler.removeCallbacks(tickerRunnable)
        exoPlayer?.release()
        exoPlayer = null
        mediaSession?.release()
        mediaSession = null
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun onExoPlayerStateChanged(state: Int) {
        if (state == Player.STATE_BUFFERING) {
            publishState(isLoading = true, isPlaying = false)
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

    private fun pausePlaybackInternal() {
        exoPlayer?.pause()
        paused = true
        publishState(isLoading = false, isPlaying = false, isPaused = true)
        syncSession(PlaybackState.STATE_PAUSED)
    }

    private fun resumePlaybackInternal() {
        paused = false
        exoPlayer?.playWhenReady = true
        startTicker()
        publishState(isLoading = false, isPlaying = true)
        syncSession(PlaybackState.STATE_PLAYING)
    }

    private fun playbackStateOrNull(): Int? = exoPlayer?.playbackState

    private fun syncSession(state: Int) {
        val player = exoPlayer ?: return
        val entry = PlaylistStore.current(applicationContext)
            ?: PlaylistStore.entries(applicationContext).firstOrNull { it.videoUrl == PlaybackStateHolder.state.value.videoUrl }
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

    private fun onExoPlayerError(error: PlaybackException) {
        if (currentGen != playGeneration) return
        CrashLogger.log(applicationContext, error, "exoplayer error")
        val msg = error.message ?: "Unknown error"

        // A 403 from googlevideo almost always means the resolved signed URL expired.
        // Re-resolve once and retry instead of killing playback on the first transient failure.
        val http403 = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
            ?.responseCode == 403
        if (http403 && retriedGeneration != currentGen) {
            retriedGeneration = currentGen
            val entry = PlaylistStore.current(applicationContext)
            if (entry != null) {
                publishState(
                    isLoading = true,
                    isPlaying = false,
                    title = entry.title,
                    videoUrl = entry.videoUrl,
                    isPaused = false
                )
                scope.launch {
                    val fresh = runCatching {
                        withTimeoutOrNull(20_000L) {
                            kotlinx.coroutines.withContext(Dispatchers.IO) {
                                AudioPrefetcher.resolveUrlForStreaming(
                                    applicationContext,
                                    entry,
                                    forceRefresh = true
                                )
                            }
                        }
                    }.getOrNull()
                    if (currentGen != playGeneration) return@launch
                    if (!fresh.isNullOrBlank()) {
                        withContext(Dispatchers.Main) {
                            if (currentGen == playGeneration) {
                                runCatching {
                                    exoPlayer?.setMediaItem(MediaItem.fromUri(fresh))
                                    exoPlayer?.prepare()
                                    exoPlayer?.playWhenReady = true
                                }.onFailure { t ->
                                    CrashLogger.log(applicationContext, t, "retry play")
                                }
                            }
                        }
                        return@launch
                    }
                    withContext(Dispatchers.Main) {
                        if (currentGen == playGeneration) {
                            publishError("Gagal memutar audio: $msg")
                            stopSelf()
                        }
                    }
                }
                return
            }
        }

        publishError("Gagal memutar audio: $msg")
        stopSelf()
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
        val next = PlaylistStore.nextIndex(applicationContext)
        if (PlaylistStore.entries(applicationContext).size > 1 && next >= 0) {
            playIndex(next)
        } else {
            publishState(isLoading = false, isPlaying = false)
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun playPrev() {
        val prev = PlaylistStore.prevIndex(applicationContext)
        if (PlaylistStore.entries(applicationContext).size > 1 && prev >= 0) {
            playIndex(prev)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_INDEX -> {
                val idx = intent.getIntExtra(EXTRA_INDEX, PlaylistStore.currentIndex(applicationContext))
                val url = intent.getStringExtra(EXTRA_VIDEO_URL)
                playIndex(idx, url)
            }
            ACTION_PLAY_URL -> {
                val url = intent.getStringExtra(EXTRA_VIDEO_URL).orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                val uploader = intent.getStringExtra(EXTRA_UPLOADER).orEmpty()
                val stream = intent.getStringExtra(EXTRA_STREAM_URL)
                val entry = PlaylistEntry(url, title, uploader, stream)
                val idx = PlaylistStore.addOrReplace(applicationContext, entry)
                playIndex(idx, url)
            }
            ACTION_PAUSE -> pausePlaybackInternal()
            ACTION_RESUME -> resumePlaybackInternal()
            ACTION_NEXT -> {
                val next = PlaylistStore.nextIndex(applicationContext)
                if (PlaylistStore.entries(applicationContext).size > 1 && next >= 0) {
                    playIndex(next)
                }
            }
            ACTION_PREV -> {
                val prev = PlaylistStore.prevIndex(applicationContext)
                if (PlaylistStore.entries(applicationContext).size > 1 && prev >= 0) {
                    playIndex(prev)
                }
            }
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
        retriedGeneration = -1
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()

        PlaylistStore.load(appCtx)
        val list = PlaylistStore.entries(appCtx)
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
        PlaylistStore.setCurrent(appCtx, resolvedIndex)
        val entry = list[resolvedIndex]
        paused = false

        val local = AudioCache.existing(appCtx, entry)
        startForegroundCompat(buildNotification(entry, loading = local == null, playing = false, pausedNow = false))
        publishState(isLoading = local == null, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl)
        updateMetadata(entry, 0)

        if (local != null) {
            try {
                val mediaItem = MediaItem.fromUri(Uri.fromFile(local))
                    .buildUpon()
                    .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(entry.title)
                        .setArtist(entry.uploader)
                        .build())
                    .build()
                exoPlayer?.setMediaItem(mediaItem)
                exoPlayer?.prepare()
                exoPlayer?.playWhenReady = true
            } catch (t: Exception) {
                CrashLogger.log(appCtx, t, "local playback")
                publishError("Gagal memuat audio: ${t.message ?: t.javaClass.simpleName}")
                stopSelf()
            }
            return
        }

        AudioPrefetcher.prioritize(appCtx, entry)
        // Streaming path: play from URL immediately (progressive), download to cache in parallel.
        scope.launch {
            try {
                val streamUrl = withTimeoutOrNull(30_000L) {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        AudioPrefetcher.resolveUrlForStreaming(appCtx, entry)
                    }
                }
                if (currentGen != playGeneration) return@launch
                // Refresh entry after possible resolve (streamUrl may have been updated)
                val refreshedEntry = PlaylistStore.entries(appCtx).firstOrNull { it.videoUrl == entry.videoUrl } ?: entry
                val uriToPlay = streamUrl
                if (!uriToPlay.isNullOrBlank()) {
                    val mediaItem = MediaItem.fromUri(uriToPlay)
                        .buildUpon()
                        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                            .setTitle(refreshedEntry.title)
                            .setArtist(refreshedEntry.uploader)
                            .build())
                        .build()
                    withContext(Dispatchers.Main) {
                        if (currentGen == playGeneration) {
                            try {
                                exoPlayer?.setMediaItem(mediaItem)
                                exoPlayer?.prepare()
                                exoPlayer?.playWhenReady = true
                            } catch (t: Exception) {
                                CrashLogger.log(appCtx, t, "stream setMediaItem")
                                publishError("Gagal memuat audio: ${t.message ?: t.javaClass.simpleName}")
                                stopSelf()
                            }
                        }
                    }
                    // Cache in background without blocking playback
                    scope.launch { runCatching { AudioPrefetcher.ensureCached(appCtx, refreshedEntry, foreground = false) } }
                    return@launch
                }
            } catch (t: Exception) {
                if (t is CancellationException) throw t
                if (currentGen == playGeneration) {
                    CrashLogger.log(appCtx, t, "resolve/stream")
                    publishError("Gagal memuat audio: ${t.message ?: t.javaClass.simpleName}")
                    stopSelf()
                }
                return@launch
            }
            // Fallback: download fully then play local file
            var file = withTimeoutOrNull(FOREGROUND_TIMEOUT_MS) {
                AudioPrefetcher.ensureCached(appCtx, entry, foreground = true)
            }
            if (file == null && currentGen == playGeneration && AudioPrefetcher.isRunning(entry.videoUrl)) {
                file = withTimeoutOrNull(EXTENDED_WAIT_MS) {
                    AudioPrefetcher.ensureCached(appCtx, entry, foreground = true)
                }
            }
            if (currentGen != playGeneration) return@launch
            val ready = file ?: AudioCache.existing(appCtx, entry)
            if (ready == null) {
                CrashLogger.log(appCtx, IllegalStateException("Audio download failed: ${entry.videoUrl}"), "download failed")
                publishError("Gagal mengunduh audio")
                stopSelf()
                return@launch
            }
            val refreshed = PlaylistStore.entries(appCtx).firstOrNull { it.videoUrl == entry.videoUrl } ?: entry
            val mediaItem = try {
                MediaItem.fromUri(Uri.fromFile(ready))
                    .buildUpon()
                    .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(refreshed.title)
                        .setArtist(refreshed.uploader)
                        .build())
                    .build()
            } catch (e: Exception) {
                if (currentGen == playGeneration) {
                    CrashLogger.log(appCtx, e, "local media item")
                    publishError("Gagal memuat audio: ${e.message}")
                    stopSelf()
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (currentGen == playGeneration) {
                    try {
                        exoPlayer?.setMediaItem(mediaItem)
                        exoPlayer?.prepare()
                        exoPlayer?.playWhenReady = true
                    } catch (e: Exception) {
                        CrashLogger.log(appCtx, e, "setMediaItem")
                        publishError("Gagal memuat audio: ${e.message}")
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun stopPlayback() {
        currentGen = ++playGeneration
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
        val entry = PlaylistStore.current(applicationContext)
        val prev = PlaybackStateHolder.state.value
        // Callers (BUFFERING/READY) often pass no title/videoUrl; keep the values already
        // published (or fall back to the current playlist entry) so the home player panel
        // stays visible instead of vanishing whenever buffering/ready fires.
        val resolvedVideoUrl = videoUrl ?: prev.videoUrl ?: entry?.videoUrl
        val resolvedTitle = title.ifBlank { prev.title.ifBlank { entry?.title.orEmpty() } }
        PlaybackStateHolder.state.value = PlaybackUiState(
            isLoading = isLoading,
            isPlaying = isPlaying,
            isPaused = isPaused,
            title = resolvedTitle.ifBlank { "Audio" },
            videoUrl = resolvedVideoUrl,
            uploader = entry?.uploader.orEmpty().ifBlank { prev.uploader }
        )
    }

    private fun publishError(message: String) {
        val entry = PlaylistStore.current(applicationContext)
        val prev = PlaybackStateHolder.state.value
        PlaybackStateHolder.state.value = PlaybackUiState(
            isLoading = false,
            isPlaying = false,
            isPaused = false,
            title = prev.title.ifBlank { entry?.title ?: "Audio" },
            videoUrl = prev.videoUrl ?: entry?.videoUrl,
            uploader = prev.uploader.ifBlank { entry?.uploader.orEmpty() },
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
                    .setShowActionsInCompactView(0, 1, 2)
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
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: Intent()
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
