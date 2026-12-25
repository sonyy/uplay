package com.example.uplay.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.uplay.PlaylistStore
import com.example.uplay.download.HistoryStore
import com.example.uplay.env.Env

// ════════════════════════════════════════════════════════════════════
// MAIN APP WINDOW — header row + screen body + bottom player panel
// (sealed-screen navigation, no nav library)
// ════════════════════════════════════════════════════════════════════

@Composable
fun AppWindow() {
    var currentScreen by remember { mutableStateOf<Screen>(Screen.Home) }
    val env = remember { DesktopEnv.create() }
    val session = remember { PlaybackSession(env) }
    var shuffle by remember { mutableStateOf(false) }

    // Initialize shared engine stores once
    DisposableEffect(Unit) {
        PlaylistStore.load(env)
        HistoryStore.primeDownloadsFlow(env)
        onDispose { session.release() }
    }

    Surface(
        color = Color(0xFF000000),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header row on every screen (title + 4 tab buttons)
            HeaderRow(
                title = ScreenTitle(currentScreen),
                active = currentScreen,
                onNavigate = { currentScreen = it }
            )

            // Screen body
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color(0xFF000000))
            ) {
                when (val screen = currentScreen) {
                    is Screen.Home -> HomeScreen(
                        env = env,
                        session = session,
                        onOpenChannel = { url, name ->
                            currentScreen = Screen.Channel(url, name)
                        }
                    )
                    is Screen.Playlist -> PlaylistScreen(
                        env = env,
                        session = session
                    )
                    is Screen.Channel -> ChannelScreen(
                        env = env,
                        session = session,
                        channelUrl = screen.url,
                        channelName = screen.name,
                        onOpenChannel = { url, name ->
                            currentScreen = Screen.Channel(url, name)
                        }
                    )
                    is Screen.Settings -> SettingsScreen(
                        env = env
                    )
                    is Screen.Downloads -> DownloadHistoryScreen(
                        env = env
                    )
                }
            }

            // Bottom player panel (shared across all screens)
            PlayerPanel(
                isPlaying = session.isPlaying,
                title = session.currentEntry?.title ?: "Belum ada yang diputar",
                uploader = session.uploader,
                positionMs = session.positionMs,
                durationMs = session.durationMs,
                onTogglePlay = { session.toggle() },
                onPrev = { session.prev() },
                onNext = { session.next() },
                onSeek = { fraction -> session.seekTo((fraction * session.durationMs).toLong()) },
                shuffleEnabled = shuffle,
                onToggleShuffle = { shuffle = !shuffle }
            )
        }
    }
}
