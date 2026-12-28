package com.example.uplay

data class PostResolvePlan(
    val cacheInBackground: Boolean,
    val playStreamNow: Boolean,
    val downloadThenPlay: Boolean
)

fun postResolvePlaybackPlan(streamUrl: String?, isCurrentGeneration: Boolean): PostResolvePlan {
    val hasStream = !streamUrl.isNullOrBlank()
    return when {
        hasStream -> PostResolvePlan(
            cacheInBackground = true,
            playStreamNow = isCurrentGeneration,
            downloadThenPlay = false
        )
        isCurrentGeneration -> PostResolvePlan(
            cacheInBackground = false,
            playStreamNow = false,
            downloadThenPlay = true
        )
        else -> PostResolvePlan(
            cacheInBackground = true,
            playStreamNow = false,
            downloadThenPlay = false
        )
    }
}
