package com.example.uplay.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import com.example.uplay.download.HistoryStore
import com.example.uplay.PlaylistEntry
import com.example.uplay.PlaylistStore
import com.example.uplay.env.Env
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.YoutubeLinks
import com.example.uplay.extractor.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page

// ════════════════════════════════════════════════════════════════════
// HOME SCREEN — search bar, results list, load more, empty state
// (replicates activity_main.xml + item_video.xml)
// ════════════════════════════════════════════════════════════════════

@Composable
fun VideoItemRow(
    item: VideoItem,
    onVideoClick: () -> Unit,
    onChannelClick: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onPlayAudio: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .padding(top = 4.dp, bottom = 4.dp)
    ) {
        // Thumbnail frame 140x79 with duration badge + overlay buttons
        Box(
            modifier = Modifier
                .width(140.dp)
                .height(79.dp)
                .background(Color(0xFF101114))
        ) {
            // Duration badge (bottom|end)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(Color(0xAA000000))
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Text(
                    text = formatTimeMs(item.durationSeconds * 1000L),
                    color = Color(0xFFE3E3E3),
                    fontSize = 10.sp
                )
            }
            // Add-to-playlist (start)
            Row(modifier = Modifier.align(Alignment.CenterStart).padding(start = 2.dp)) {
                IconAction(
                    icon = Icons.Default.Add,
                    contentDescription = "Tambah ke playlist",
                    onClick = onAddToPlaylist,
                    size = 36.dp,
                    iconSize = 18.dp
                )
            }
            // Play video + play audio (end)
            Row(modifier = Modifier.align(Alignment.CenterEnd).padding(end = 2.dp)) {
                IconAction(
                    icon = Icons.Default.VideoLibrary,
                    contentDescription = "Putar video",
                    onClick = onVideoClick,
                    size = 36.dp,
                    iconSize = 18.dp
                )
                IconAction(
                    icon = Icons.Default.PlayArrow,
                    contentDescription = "Putar audio",
                    onClick = onPlayAudio,
                    size = 36.dp,
                    iconSize = 18.dp
                )
            }
        }

        Spacer(Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                color = Ui.ColorPrimary,
                fontFamily = Ui.ComicFontFamily,
                fontSize = Ui.VideoTitleSize,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                modifier = Modifier.clickable(onClick = onVideoClick)
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.VideoLibrary,
                    contentDescription = null,
                    tint = Ui.ColorMuted3,
                    modifier = Modifier.width(18.dp).height(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = item.uploaderName,
                    color = Color(0xFFB8C1D1),
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = Ui.ChannelSize,
                    maxLines = 1,
                    modifier = Modifier.clickable(onClick = onChannelClick)
                )
            }
            Spacer(Modifier.height(4.dp))
            val meta = buildString {
                append(formatCount(item.viewCount))
                append(" views")
                item.textualUploadDate?.let { append(" • $it") }
            }
            Text(
                text = meta,
                color = Ui.ColorMuted2,
                fontFamily = Ui.ComicFontFamily,
                fontSize = Ui.MetaSize,
                maxLines = 1
            )
        }
    }
}

@Composable
fun HomeScreen(
    env: Env,
    session: PlaybackSession,
    onOpenChannel: (url: String, name: String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var nextPage: Page? by remember { mutableStateOf(null) }
    var currentQuery by remember { mutableStateOf("") }
    var emptyText by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun entryFor(item: VideoItem) = PlaylistEntry(
        videoUrl = item.url,
        title = item.name,
        uploader = item.uploaderName
    )

    fun submitSearch() {
        val q = query.trim()
        if (q.isEmpty()) return
        HistoryStore.addSearch(env, q)
        currentQuery = q
        loading = true
        emptyText = ""
        scope.launch {
            try {
                val watchUrl = YoutubeLinks.watchUrl(q)
                val result = withContext(Dispatchers.IO) {
                    if (watchUrl != null) {
                        val v = Extractor.resolveVideo(watchUrl)
                        com.example.uplay.extractor.SearchResultBundle(listOf(v), null, null)
                    } else {
                        Extractor.search(q, null)
                    }
                }
                items = result.items
                nextPage = result.nextPage
                emptyText = if (items.isEmpty()) "Tidak ada hasil pencarian" else ""
            } catch (e: Exception) {
                emptyText = "Gagal: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    fun loadMore() {
        val q = currentQuery
        val page = nextPage ?: return
        if (q.isBlank()) return
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Extractor.search(q, page) }
                items = items + result.items
                nextPage = result.nextPage
            } catch (_: Exception) {
            }
        }
    }

    fun playItem(item: VideoItem) {
        val entry = entryFor(item)
        PlaylistStore.addOrReplace(env, entry)
        session.play(entry)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InputBox(
                value = query,
                onValueChange = { query = it },
                placeholder = "Cari video / channel...",
                modifier = Modifier.weight(1f),
                trailing = if (query.isNotEmpty()) {
                    { ClearButton { query = "" } }
                } else null,
                onSubmit = { submitSearch() }
            )
        }

        if (loading) {
            UplayProgressBar(null)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            if (items.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = emptyText.ifEmpty { "Belum ada video.\nCari video atau channel di atas." },
                        color = Ui.ColorMuted4,
                        fontFamily = Ui.ComicFontFamily,
                        fontSize = Ui.EmptyStateSize
                    )
                }
            } else {
                items.forEach { item ->
                    VideoItemRow(
                        item = item,
                        onVideoClick = { playItem(item) },
                        onChannelClick = {
                            if (item.uploaderUrl.isNotBlank()) onOpenChannel(item.uploaderUrl, item.uploaderName)
                        },
                        onAddToPlaylist = { PlaylistStore.addOrReplace(env, entryFor(item)) },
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
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    )
                }
            }
        }
    }
}
