package com.example.uplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.core.content.ContextCompat

class MediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val serviceAction = mapMediaKey(intent) ?: return
        val serviceIntent = Intent(context, ExoPlaybackService::class.java).apply {
            action = serviceAction
        }
        ContextCompat.startForegroundService(context, serviceIntent)
    }

    companion object {
        fun mapMediaKey(intent: Intent): String? {
            val event = intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_KEY_EVENT) as? KeyEvent ?: return null
            if (event.action != KeyEvent.ACTION_DOWN) return null
            return when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY -> ExoPlaybackService.ACTION_RESUME
                KeyEvent.KEYCODE_MEDIA_PAUSE -> ExoPlaybackService.ACTION_PAUSE
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (PlaybackStateHolder.state.value.isPlaying) {
                    ExoPlaybackService.ACTION_PAUSE
                } else {
                    ExoPlaybackService.ACTION_RESUME
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> ExoPlaybackService.ACTION_NEXT
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> ExoPlaybackService.ACTION_PREV
                KeyEvent.KEYCODE_MEDIA_STOP -> ExoPlaybackService.ACTION_STOP
                else -> null
            }
        }
    }
}
