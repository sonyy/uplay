package com.example.uplay

import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.isSignedStreamExpired
import com.example.uplay.extractor.preferOriginalLanguage

data class PlaybackRecoveryInput(
    val wasLocalPlayback: Boolean,
    val canUseNetwork: Boolean,
    val isRemoteEntry: Boolean,
    val localFallbackAvailable: Boolean,
    val freshRetryTried: Boolean,
    val localFallbackTried: Boolean
)

enum class PlaybackRecoveryAction {
    PLAY_LOCAL_CACHE,
    REFRESH_STREAM,
    SKIP_NEXT
}

fun decidePlaybackRecovery(input: PlaybackRecoveryInput): PlaybackRecoveryAction {
    val canRefresh = input.canUseNetwork && input.isRemoteEntry && !input.freshRetryTried
    val canTryLocal = input.localFallbackAvailable && !input.localFallbackTried
    if (input.wasLocalPlayback) {
        return when {
            canRefresh -> PlaybackRecoveryAction.REFRESH_STREAM
            canTryLocal -> PlaybackRecoveryAction.PLAY_LOCAL_CACHE
            else -> PlaybackRecoveryAction.SKIP_NEXT
        }
    }
    return when {
        !input.canUseNetwork && canTryLocal -> PlaybackRecoveryAction.PLAY_LOCAL_CACHE
        canRefresh -> PlaybackRecoveryAction.REFRESH_STREAM
        canTryLocal -> PlaybackRecoveryAction.PLAY_LOCAL_CACHE
        else -> PlaybackRecoveryAction.SKIP_NEXT
    }
}

fun causeChainOf(error: Throwable?): List<Throwable> {
    val result = ArrayList<Throwable>()
    val seen = HashSet<Throwable>()
    var current = error
    while (current != null && result.size < 32 && seen.add(current)) {
        result.add(current)
        current = current.cause
    }
    return result
}

fun isFreshStreamUrlUsable(url: String?, rejectedUrls: Set<String>, nowSec: Long): Boolean {
    if (url.isNullOrBlank() || url in rejectedUrls) return false
    val parsed = runCatching { java.net.URL(url) }.getOrNull() ?: return false
    if (parsed.protocol != "http" && parsed.protocol != "https") return false
    if (Regex("[?&]expire=").containsMatchIn(url)) return !isSignedStreamExpired(url, nowSec)
    val host = parsed.host.orEmpty().lowercase()
    val isGooglevideo = host == "googlevideo.com" || host.endsWith(".googlevideo.com")
    return !isGooglevideo
}

fun pickAudioOptionExcluding(audios: List<AudioOption>, rejectedUrls: Set<String>, nowSec: Long): AudioOption? {
    val usable = audios.filter { isFreshStreamUrlUsable(it.url, rejectedUrls, nowSec) }
    return preferOriginalLanguage(usable)
}
