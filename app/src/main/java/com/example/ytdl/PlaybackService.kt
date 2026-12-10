package com.example.ytdl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class NotificationAction(val iconRes: Int, val title: String?, val action: String)

object PlaybackNotificationActions {
    fun transport(playing: Boolean): List<NotificationAction> = listOf(
        NotificationAction(R.drawable.ic_skip_previous, null, PlaybackService.ACTION_PREV),
        NotificationAction(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow,
            null,
            if (playing) PlaybackService.ACTION_PAUSE else PlaybackService.ACTION_RESUME
        ),
        NotificationAction(R.drawable.ic_skip_next, null, PlaybackService.ACTION_NEXT),
        NotificationAction(R.drawable.ic_stop, null, PlaybackService.ACTION_STOP)
    )
}

// Background playback from the local audio cache only: a track is played from its downloaded
// file, and if it is not cached yet the full file is downloaded first. Runs as a foreground
// service with a media-style notification + transport actions.
class PlaybackService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var player: MediaPlayer? = null
    private var resolveJob: Job? = null
    // Monotonic token: only the latest play request may start playback or publish errors.
    @Volatile private var playGeneration = 0L
    private var mediaSession: MediaSession? = null
    @Volatile private var paused = false
    private val tickerHandler = Handler(Looper.getMainLooper())
    private var tickerRunning = false
    private var currentEntry: PlaylistEntry? = null
    private val tickerRunnable = object : Runnable {
        override fun run() {
            if (!tickerRunning) return
            val mp = player ?: return
            val (pos, dur) = positionDuration(mp)
            PlaybackStateHolder.progress.value = PlaybackProgress(pos, dur)
            updatePlaybackState(PlaybackState.STATE_PLAYING, pos.toLong(), 1f)
            tickerHandler.postDelayed(this, TICK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        PlaylistStore.load(applicationContext)
        mediaSession = MediaSession(this, "ytdl").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resumePlayback()
                override fun onPause() = pausePlayback()
                override fun onSkipToNext() = playIndex(PlaylistStore.nextIndex(applicationContext))
                override fun onSkipToPrevious() = playIndex(PlaylistStore.prevIndex(applicationContext))
                override fun onSeekTo(pos: Long) = seekToPosition(pos.toInt())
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
            ACTION_PAUSE -> pausePlayback()
            ACTION_RESUME -> resumePlayback()
            ACTION_NEXT -> playIndex(PlaylistStore.nextIndex(applicationContext))
            ACTION_PREV -> playIndex(PlaylistStore.prevIndex(applicationContext))
            ACTION_SEEK -> seekToPosition(intent.getIntExtra(EXTRA_POSITION_MS, 0))
            ACTION_STOP -> {
                stopPlayback()
                stopSelf()
                stopForegroundCompat()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        releasePlayer()
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    private fun playIndex(index: Int, targetUrl: String? = null) {
        val appCtx = applicationContext
        val gen = ++playGeneration
        resolveJob?.cancel()
        resolveJob = null
        releasePlayer()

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
        currentEntry = entry
        PlaybackStateHolder.progress.value = PlaybackProgress(0, 0)

        val local = AudioCache.existing(appCtx, entry)
        startForegroundCompat(buildNotification(entry, loading = local == null, playing = false, pausedNow = false))
        publishState(isLoading = local == null, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl)
        updateMetadata(entry, 0)
        updatePlaybackState(PlaybackState.STATE_BUFFERING, 0L, 0f)

        if (local != null) {
            startStreaming(entry, local.absolutePath, gen)
            return
        }

        AudioPrefetcher.prioritize(appCtx, entry)
        resolveJob = scope.launch {
            var file = withTimeoutOrNull(FOREGROUND_TIMEOUT_MS) {
                AudioPrefetcher.ensureCached(appCtx, entry, foreground = true)
            }
            // A timeout while the download is still in flight is not a failure: wait once more
            // instead of publishing a hard error the user then has to retry by hand.
            if (file == null && gen == playGeneration && AudioPrefetcher.isRunning(entry.videoUrl)) {
                file = withTimeoutOrNull(EXTENDED_WAIT_MS) {
                    AudioPrefetcher.ensureCached(appCtx, entry, foreground = true)
                }
            }
            if (gen != playGeneration) return@launch
            val ready = file ?: AudioCache.existing(appCtx, entry)
            if (ready == null) {
                publishError("Gagal mengunduh audio")
                stopSelf()
                return@launch
            }
            val refreshed = PlaylistStore.entries(appCtx).firstOrNull { it.videoUrl == entry.videoUrl } ?: entry
            val localFile = ready
            withContext(Dispatchers.Main) {
                if (gen == playGeneration) startStreaming(refreshed, localFile.absolutePath, gen)
            }
        }
    }

    private fun startStreaming(entry: PlaylistEntry, source: String, gen: Long) {
        if (gen != playGeneration) return
        releasePlayer()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setDataSource(source)
        } catch (e: Exception) {
            runCatching { mp.release() }
            if (gen == playGeneration) {
                publishError("Gagal memuat audio")
                stopSelf()
            }
            return
        }
        mp.setOnPreparedListener { p ->
            if (gen != playGeneration) {
                if (player === p) player = null
                runCatching { p.release() }
                return@setOnPreparedListener
            }
            currentEntry = entry
            if (paused) {
                publishState(isLoading = false, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl, isPaused = true)
                startForegroundCompat(buildNotification(entry, loading = false, playing = false, pausedNow = true))
                updatePlaybackState(PlaybackState.STATE_PAUSED, 0L, 0f)
                return@setOnPreparedListener
            }
            runCatching { p.start() }
            startTicker()
            publishState(isLoading = false, isPlaying = true, title = entry.title, videoUrl = entry.videoUrl)
            startForegroundCompat(buildNotification(entry, loading = false, playing = true, pausedNow = false))
            updateMetadata(entry, runCatching { p.duration.coerceAtLeast(0) }.getOrDefault(0))
            updatePlaybackState(PlaybackState.STATE_PLAYING, 0L, 1f)
        }
        mp.setOnErrorListener { p, what, extra ->
            if (gen != playGeneration) {
                if (player === p) player = null
                runCatching { p.release() }
                return@setOnErrorListener true
            }
            publishError("Tidak bisa memutar audio ($what/$extra)")
            if (player === p) releasePlayer()
            stopSelf()
            true
        }
        mp.setOnCompletionListener { p ->
            if (gen != playGeneration) return@setOnCompletionListener
            val next = PlaylistStore.nextIndex(applicationContext)
            if (PlaylistStore.entries(applicationContext).size > 1 && next >= 0) {
                playIndex(next)
            } else {
                publishState(isLoading = false, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl)
                releasePlayer()
                stopForegroundCompat()
                stopSelf()
            }
        }
        player = mp
        publishState(isLoading = true, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl)
        updateMetadata(entry, 0)
        updatePlaybackState(PlaybackState.STATE_BUFFERING, 0L, 0f)
        try {
            mp.prepareAsync()
        } catch (e: Exception) {
            if (player === mp) releasePlayer()
            if (gen == playGeneration) {
                publishError("Gagal memuat audio")
                stopSelf()
            }
        }
    }

    private fun seekToPosition(positionMs: Int) {
        val mp = player ?: return
        val (_, dur) = positionDuration(mp)
        val target = if (dur > 0) positionMs.coerceIn(0, dur) else positionMs.coerceAtLeast(0)
        try {
            mp.seekTo(target)
            PlaybackStateHolder.progress.value = PlaybackProgress(target, dur)
            updatePlaybackState(
                if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING,
                target.toLong(),
                if (paused) 0f else 1f
            )
        } catch (_: Exception) {}
    }

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        tickerHandler.post(tickerRunnable)
    }

    private fun stopTicker() {
        tickerRunning = false
        tickerHandler.removeCallbacks(tickerRunnable)
    }

    private fun positionDuration(mp: MediaPlayer): Pair<Int, Int> {
        val pos = try { mp.currentPosition.coerceAtLeast(0) } catch (_: Exception) { 0 }
        val dur = try { mp.duration.coerceAtLeast(0) } catch (_: Exception) { 0 }
        return pos to dur
    }

    private fun pausePlayback() {
        paused = true
        try { player?.pause() } catch (_: Exception) {}
        val entry = PlaylistStore.current(applicationContext)
        if (entry != null) {
            publishState(isLoading = false, isPlaying = false, title = entry.title, videoUrl = entry.videoUrl, isPaused = true)
            startForegroundCompat(buildNotification(entry, loading = false, playing = false, pausedNow = true))
            val pos = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
            updatePlaybackState(PlaybackState.STATE_PAUSED, pos.toLong(), 0f)
        }
    }

    private fun resumePlayback() {
        val mp = player
        if (mp != null) {
            try {
                mp.start()
                startTicker()
                paused = false
                val entry = PlaylistStore.current(applicationContext)
                if (entry != null) {
                    publishState(isLoading = false, isPlaying = true, title = entry.title, videoUrl = entry.videoUrl, isPaused = false)
                    startForegroundCompat(buildNotification(entry, loading = false, playing = true, pausedNow = false))
                    updatePlaybackState(PlaybackState.STATE_PLAYING, mp.currentPosition.toLong(), 1f)
                }
            } catch (_: Exception) {
                playIndex(PlaylistStore.currentIndex(applicationContext))
            }
        } else {
            playIndex(PlaylistStore.currentIndex(applicationContext))
        }
    }

    private fun stopPlayback() {
        playGeneration++
        resolveJob?.cancel()
        resolveJob = null
        releasePlayer()
        paused = false
        currentEntry = null
        PlaybackStateHolder.state.value = PlaybackUiState()
        PlaybackStateHolder.progress.value = PlaybackProgress(0, 0)
        runCatching { PlaylistStore.setCurrent(applicationContext, -1) }
        updatePlaybackState(PlaybackState.STATE_STOPPED, 0L, 0f)
    }

    private fun releasePlayer() {
        stopTicker()
        player?.let { mp ->
            try { if (mp.isPlaying) mp.stop() } catch (_: Exception) {}
            try { mp.release() } catch (_: Exception) {}
        }
        player = null
    }

    private fun updateMetadata(entry: PlaylistEntry, durationMs: Int) {
        val md = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, entry.title.ifBlank { "Audio" })
            .putString(MediaMetadata.METADATA_KEY_ARTIST, entry.uploader.ifBlank { "YouTube" })
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs.toLong())
            .build()
        mediaSession?.setMetadata(md)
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

    private fun publishState(isLoading: Boolean, isPlaying: Boolean, title: String, videoUrl: String?, isPaused: Boolean = false, uploader: String = currentEntry?.uploader.orEmpty()) {
        PlaybackStateHolder.state.value = PlaybackUiState(
            isLoading = isLoading,
            isPlaying = isPlaying,
            isPaused = isPaused,
            title = title,
            videoUrl = videoUrl,
            uploader = uploader
        )
    }

    private fun publishError(message: String) {
        PlaybackStateHolder.state.value = PlaybackUiState(error = message)
        runCatching { PlaylistStore.setCurrent(applicationContext, -1) }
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
                    Icon.createWithResource(this, action.iconRes),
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
        val intent = Intent(this, PlaybackService::class.java).apply { this.action = action }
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

    companion object {
        const val ACTION_PLAY_INDEX = "com.example.ytdl.playback.PLAY_INDEX"
        const val ACTION_PLAY_URL = "com.example.ytdl.playback.PLAY_URL"
        const val ACTION_PAUSE = "com.example.ytdl.playback.PAUSE"
        const val ACTION_RESUME = "com.example.ytdl.playback.RESUME"
        const val ACTION_NEXT = "com.example.ytdl.playback.NEXT"
        const val ACTION_PREV = "com.example.ytdl.playback.PREV"
        const val ACTION_STOP = "com.example.ytdl.playback.STOP"
        const val ACTION_SEEK = "com.example.ytdl.playback.SEEK"
        const val EXTRA_INDEX = "index"
        const val EXTRA_VIDEO_URL = "video_url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_UPLOADER = "uploader"
        const val EXTRA_STREAM_URL = "stream_url"
        const val EXTRA_POSITION_MS = "position_ms"
        private const val CHANNEL_ID = "playback"
        private const val FOREGROUND_ID = 2001
        private const val TICK_MS = 500L
        private const val FOREGROUND_TIMEOUT_MS = 150_000L
        private const val EXTENDED_WAIT_MS = 120_000L

        fun playNow(context: Context, entry: PlaylistEntry) {
            AudioStreamPlayerFacade.playNow(context, entry)
        }
    }
}
