package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationShuffleActionsTest {
    @Test fun transportHasExactlyFourActions() {
        assertEquals(4, PlaybackNotificationActions.transport(playing = true).size)
        assertEquals(4, PlaybackNotificationActions.transport(playing = false).size)
    }

    @Test fun transportOrderIsPrevPauseNextStopWhenPlaying() {
        val actions = PlaybackNotificationActions.transport(playing = true)
        assertEquals(ExoPlaybackService.ACTION_PREV, actions[0].action)
        assertEquals(ExoPlaybackService.ACTION_PAUSE, actions[1].action)
        assertEquals(ExoPlaybackService.ACTION_NEXT, actions[2].action)
        assertEquals(ExoPlaybackService.ACTION_STOP, actions[3].action)
    }

    @Test fun transportOrderIsPrevResumeNextStopWhenNotPlaying() {
        val actions = PlaybackNotificationActions.transport(playing = false)
        assertEquals(ExoPlaybackService.ACTION_PREV, actions[0].action)
        assertEquals(ExoPlaybackService.ACTION_RESUME, actions[1].action)
        assertEquals(ExoPlaybackService.ACTION_NEXT, actions[2].action)
        assertEquals(ExoPlaybackService.ACTION_STOP, actions[3].action)
    }
}