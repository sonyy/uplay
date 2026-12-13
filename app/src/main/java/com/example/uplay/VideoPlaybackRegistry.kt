package com.example.uplay

import java.lang.ref.WeakReference

// Tracks the single live VideoPlayerActivity so that a launcher-style resume
// (the way many OEM islands open the app) can bounce straight back into the video
// instead of landing on the home screen.
object VideoPlaybackRegistry {
    private var ref: WeakReference<VideoPlayerActivity>? = null

    fun attach(activity: VideoPlayerActivity) {
        ref = WeakReference(activity)
    }

    fun detach(activity: VideoPlayerActivity) {
        if (ref?.get() === activity) ref = null
    }

    fun hasLiveVideo(): Boolean {
        val activity = ref?.get() ?: return false
        return !activity.isFinishing && !activity.isDestroyed
    }
}
