package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationShuffleActionsTest {
    @Test fun transportHasExactlyFiveActions() {
        assertEquals(5, PlaybackNotificationActions.transport(playing = true, shuffleEnabled = false).size)
        assertEquals(5, PlaybackNotificationActions.transport(playing = false, shuffleEnabled = true).size)
    }

    @Test fun transportOrderIsPrevPauseNextShuffleStopWhenPlaying() {
        val actions = PlaybackNotificationActions.transport(playing = true, shuffleEnabled = false)
        assertEquals(ExoPlaybackService.ACTION_PREV, actions[0].action)
        assertEquals(ExoPlaybackService.ACTION_PAUSE, actions[1].action)
        assertEquals(ExoPlaybackService.ACTION_NEXT, actions[2].action)
        assertEquals(ExoPlaybackService.ACTION_SHUFFLE, actions[3].action)
        assertEquals(ExoPlaybackService.ACTION_STOP, actions[4].action)
    }

    @Test fun transportOrderIsPrevResumeNextShuffleStopWhenNotPlaying() {
        val actions = PlaybackNotificationActions.transport(playing = false, shuffleEnabled = true)
        assertEquals(ExoPlaybackService.ACTION_PREV, actions[0].action)
        assertEquals(ExoPlaybackService.ACTION_RESUME, actions[1].action)
        assertEquals(ExoPlaybackService.ACTION_NEXT, actions[2].action)
        assertEquals(ExoPlaybackService.ACTION_SHUFFLE, actions[3].action)
        assertEquals(ExoPlaybackService.ACTION_STOP, actions[4].action)
    }

    @Test fun shuffleActionIsAtIndexThree() {
        assertEquals(3, PlaybackNotificationActions.transport(playing = true, shuffleEnabled = false).indexOfFirst { it.action == ExoPlaybackService.ACTION_SHUFFLE })
        assertEquals(3, PlaybackNotificationActions.transport(playing = false, shuffleEnabled = true).indexOfFirst { it.action == ExoPlaybackService.ACTION_SHUFFLE })
    }

    @Test fun shuffleTitleIsMatiWhenDisabledAndAktifWhenEnabled() {
        assertEquals("Shuffle mati", PlaybackNotificationActions.transport(playing = true, shuffleEnabled = false)[3].title)
        assertEquals("Shuffle aktif", PlaybackNotificationActions.transport(playing = false, shuffleEnabled = true)[3].title)
    }

    @Test fun shuffleIconIsIcShuffleForBothStates() {
        assertEquals(R.drawable.ic_shuffle, PlaybackNotificationActions.transport(playing = true, shuffleEnabled = false)[3].iconRes)
        assertEquals(R.drawable.ic_shuffle, PlaybackNotificationActions.transport(playing = false, shuffleEnabled = true)[3].iconRes)
    }
}
