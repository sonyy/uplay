package com.example.uplay

data class PlaybackFlags(val isPlaying: Boolean, val isLoading: Boolean, val isPaused: Boolean)

// Baris list hanya perlu di-rebind kalau url/posisi/flag playback berubah.
// Flag wajib ikut: play<->pause tidak mengubah url maupun posisi, tapi ikon aksi berubah.
fun playbackRowsNeedRefresh(
    prevUrl: String?,
    nextUrl: String?,
    prevFlags: PlaybackFlags?,
    nextFlags: PlaybackFlags,
    positionsChanged: Boolean
): Boolean = positionsChanged || prevUrl != nextUrl || prevFlags != nextFlags
