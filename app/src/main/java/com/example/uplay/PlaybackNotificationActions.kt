package com.example.uplay

data class NotificationAction(val iconRes: Int, val title: String?, val action: String)

object PlaybackNotificationActions {
    fun transport(playing: Boolean): List<NotificationAction> = listOf(
        NotificationAction(R.drawable.ic_skip_previous, null, ExoPlaybackService.ACTION_PREV),
        NotificationAction(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow,
            null,
            if (playing) ExoPlaybackService.ACTION_PAUSE else ExoPlaybackService.ACTION_RESUME
        ),
        NotificationAction(R.drawable.ic_skip_next, null, ExoPlaybackService.ACTION_NEXT),
        NotificationAction(R.drawable.ic_stop, null, ExoPlaybackService.ACTION_STOP)
    )
}
