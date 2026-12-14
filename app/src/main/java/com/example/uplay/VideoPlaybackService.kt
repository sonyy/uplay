package com.example.uplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Keeps the video MediaSession alive and visible on the island/lockscreen.
 *
 * SystemUI builds the media card from a MediaStyle notification that carries the
 * session token; without a foreground service the card disappears as soon as the
 * player activity goes to the background.
 */
class VideoPlaybackService : Service() {

    companion object {
        const val ACTION_START = "com.example.uplay.video.START"
        const val ACTION_STOP = "com.example.uplay.video.STOP"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_TITLE = "title"
        const val EXTRA_PAGE_URL = "pageUrl"
        const val EXTRA_LOCAL_URI = "localUri"

        private const val CHANNEL_ID = "video_player"
        private const val FOREGROUND_ID = 43
    }

    private var token: MediaSession.Token? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        token = intent?.getParcelableExtra(EXTRA_TOKEN) as? MediaSession.Token ?: token
        val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Video"
        startForegroundCompat(buildNotification(title, intent))
        return START_NOT_STICKY
    }

    private fun buildNotification(title: String, source: Intent?): Notification {
        val open = Intent(this, VideoPlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(VideoPlayerActivity.EXTRA_AUTOPLAY, true)
            source?.getStringExtra(EXTRA_PAGE_URL)
                ?.let { putExtra(VideoPlayerActivity.EXTRA_PAGE_URL, it) }
            source?.getStringExtra(EXTRA_LOCAL_URI)
                ?.let { putExtra(VideoPlayerActivity.EXTRA_LOCAL_URI, it) }
            putExtra(VideoPlayerActivity.EXTRA_TITLE, title)
        }
        val contentIntent = PendingIntent.getActivity(
            this, 1, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title.take(80))
            .setContentText("Uplay video")
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
        token?.let { builder.setStyle(Notification.MediaStyle().setMediaSession(it)) }
        return builder.build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Pemutar Video", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
            )
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(FOREGROUND_ID, notification)
            }
        } catch (_: Exception) {
            // Some OEMs reject mediaPlayback type when the app has no notification permission.
        }
    }

    private fun stopForegroundCompat() {
        try {
            androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }
}
