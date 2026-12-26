package com.example.uplay.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.uplay.PlaylistEntry
import com.example.uplay.PlaylistStore
import com.example.uplay.env.Env
import com.example.uplay.extractor.ChannelBundle
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page

// ════════════════════════════════════════════════════════════════════
// CHANNEL SCREEN (replicates activity_channel.xml)
// banner (120dp) + avatar (56dp) + name (18sp bold) + meta (12sp) + video list + load more
// ════════════════════════════════════════════════════════════════════

@Composable
fun ChannelScreen(
    env: Env,
    session: PlaybackSession,
    channelUrl: String,
    channelName: String,
    onOpenChannel: (url: String, name: String) -> Unit = { _, _ -> },
) {
    var name by remember(channelUrl) { mutableStateOf(channelName.ifBlank { "Channel" }) }
    var meta by remember(channelUrl) { mutableStateOf("") }
    var items by remember(channelUrl) { mutableStateOf<List<VideoItem>>(emptyList()) }
    var loading by remember(channelUrl) { mutableStateOf(false) }
    var nextPage: Page? by remember(channelUrl) { mutableStateOf(null) }
    var videosTabUrl by remember(channelUrl) { mutableStateOf<String?>(null) }
    var loaded by remember(channelUrl) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(channelUrl) {
        if (loaded || channelUrl.isBlank()) return@LaunchedEffect
        loaded = true
        loading = true
        try {
            val bundle = withContext(Dispatchers.IO) { Extractor.getChannel(channelUrl) }
            name = bundle.name.ifBlank { name }
            meta = buildString {
                if (bundle.subscriberCount >= 0) append("${formatCount(bundle.subscriberCount)} subscribers")
                bundle.description?.takeIf { it.isNotBlank() }?.let {
                    if (isNotEmpty()) append(" • ")
                    append(it.take(120))
                }
            }
            items = bundle.items
            nextPage = bundle.nextPage
            videosTabUrl = bundle.videosTabUrl
        } catch (_: Exception) {
        } finally {
            loading = false
        }
    }

    fun loadMore() {
        val page = nextPage ?: return
        if (loading) return
        loading = true
        scope.launch {
            try {
                val bundle = withContext(Dispatchers.IO) {
                    Extractor.getChannelMore(channelUrl, videosTabUrl, page)
                }
                items = items + bundle.items
                nextPage = bundle.nextPage
            } catch (_: Exception) {
            } finally {
                loading = false
            }
        }
    }

    fun playItem(item: VideoItem) {
        val entry = PlaylistEntry(
            videoUrl = item.url,
            title = item.name,
            uploader = item.uploaderName
        )
        PlaylistStore.addOrReplace(env, entry)
        session.play(entry)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // Banner (120dp, black bg)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .background(Color(0xFF101114))
        )

        // Avatar (56dp) + name/meta row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Avatar placeholder (56dp circle-ish)
            Box(
                modifier = Modifier
                    .height(56.dp)
                    .fillMaxWidth(0.08f)
                    .background(Color(0xFF1A1A1A))
            ) {}
            Spacer(Modifier.padding(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    color = Ui.ColorPrimary,
                    fontFamily = Ui.ComicFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                Text(
                    text = meta,
                    color = Ui.ColorMuted3,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 12.sp,
                    maxLines = 2
                )
            }
        }

        // Progress
        if (loading) {
            UplayProgressBar(null)
        }

        // Video list (scrollable)
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            if (items.isEmpty() && !loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Belum ada video di channel ini.",
                        color = Ui.ColorMuted4,
                        fontFamily = Ui.ComicFontFamily,
                        fontSize = 14.sp
                    )
                }
            } else {
                items.forEach { item ->
                    VideoItemRow(
                        item = item,
                        onVideoClick = { playItem(item) },
                        onChannelClick = { if (item.uploaderUrl.isNotBlank()) onOpenChannel(item.uploaderUrl, item.uploaderName) },
                        onAddToPlaylist = {
                            PlaylistStore.addOrReplace(
                                env,
                                PlaylistEntry(
                                    videoUrl = item.url,
                                    title = item.name,
                                    uploader = item.uploaderName
                                )
                            )
                        },
                        onPlayAudio = { playItem(item) }
                    )
                    Spacer(Modifier.height(4.dp))
                }
                if (nextPage != null) {
                    OutlineButton(
                        text = "Muat lebih banyak",
                        onClick = { loadMore() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                    )
                }
            }
        }
    }
}
