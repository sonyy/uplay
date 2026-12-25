package com.example.uplay

// Shared with SegmentedDownloader / ExoPlaybackService so streaming and download requests
// present the same browser-style User-Agent (googlevideo 403s the default OkHttp UA).
const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"