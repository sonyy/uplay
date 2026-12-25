package com.example.uplay.desktop

// ════════════════════════════════════════════════════════════════════
// NAVIGATION SEAM
// ════════════════════════════════════════════════════════════════════

sealed class Screen {
    object Home : Screen()
    object Playlist : Screen()
    data class Channel(val url: String = "", val name: String = "Channel") : Screen()
    object Settings : Screen()
    object Downloads : Screen()
}

fun ScreenTitle(screen: Screen): String = when (screen) {
    is Screen.Home -> "Uplay"
    is Screen.Playlist -> "Playlist"
    is Screen.Channel -> screen.name
    is Screen.Settings -> "Pengaturan"
    is Screen.Downloads -> "Daftar Convert"
}

// ════════════════════════════════════════════════════════════════════
// SHARED FORMAT HELPERS (mirror Android logic)
// ════════════════════════════════════════════════════════════════════

fun formatTimeMs(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSec = ms / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return "0:00"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatCount(v: Long): String {
    return when {
        v >= 1_000_000_000 -> String.format("%.1fB", v / 1_000_000_000.0)
        v >= 1_000_000 -> String.format("%.1fM", v / 1_000_000.0)
        v >= 1_000 -> String.format("%.1fK", v / 1_000.0)
        else -> v.toString()
    }
}
