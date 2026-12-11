package com.example.uplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class MediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val serviceIntent = Intent(context, ExoPlaybackService::class.java)
        serviceIntent.action = intent.action
        serviceIntent.putExtras(intent)
        ContextCompat.startForegroundService(context, serviceIntent)
    }
}
