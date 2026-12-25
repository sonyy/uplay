package com.example.uplay.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.uplay.NamedPlaylist
import com.example.uplay.PlaylistEntry
import com.example.uplay.PlaylistStore
import com.example.uplay.env.Env
import kotlinx.coroutines.launch

// ════════════════════════════════════════════════════════════════════
// PLAYLIST SCREEN (replicates activity_playlist.xml + item_playlist.xml)
// ════════════════════════════════════════════════════════════════════

@Composable
fun PlaylistScreen(
    env: Env,
    session: PlaybackSession,
) {
    // Collect shared state flows
    val playlists by PlaylistStore.playlistsFlow.collectAsState()
    val activePlaylistId by PlaylistStore.activePlaylistIdFlow.collectAsState()
    val shuffle by PlaylistStore.shuffleFlow.collectAsState()

    var selectedPlaylistId by remember { mutableStateOf(activePlaylistId.ifBlank { PlaylistStore.MAIN_ID }) }
    var searchQuery by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var renameDialog by remember { mutableStateOf(false) }
    var newPlaylistDialog by remember { mutableStateOf(false) }
    var dialogInput by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()
    val currentPlaylist: NamedPlaylist = playlists.firstOrNull { it.id == selectedPlaylistId }
        ?: playlists.firstOrNull { it.id == PlaylistStore.MAIN_ID }
        ?: NamedPlaylist(PlaylistStore.MAIN_ID, PlaylistStore.MAIN_DEFAULT_NAME, emptyList())

    // ── Playlist item row (item_playlist.xml) ──
    @Composable
    fun PlaylistItemRow(
        entry: PlaylistEntry,
        isCurrent: Boolean,
        onPlayPause: () -> Unit,
        onDownload: () -> Unit,
        onAddToOther: () -> Unit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .padding(top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    color = if (isCurrent) Ui.ColorWhite else Ui.ColorPrimary,
                    fontFamily = Ui.ComicFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 1
                )
                Text(
                    text = entry.uploader,
                    color = Ui.ColorMuted2,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
            IconAction(
                icon = if (isCurrent && session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (isCurrent && session.isPlaying) "Jeda" else "Putar",
                onClick = onPlayPause,
                size = 36.dp,
                iconSize = 18.dp
            )
            IconAction(
                icon = Icons.Default.Download,
                contentDescription = "Download",
                onClick = onDownload,
                size = 36.dp,
                iconSize = 18.dp
            )
            IconAction(
                icon = Icons.Default.Add,
                contentDescription = "Tambah ke playlist lain",
                onClick = onAddToOther,
                size = 36.dp,
                iconSize = 18.dp
            )
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // ── Playlist search row ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InputBox(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = "Cari playlist / media...",
                modifier = Modifier.weight(1f),
                trailing = if (searchQuery.isNotEmpty()) {
                    { ClearButton { searchQuery = "" } }
                } else null
            )
        }

        // ── Controls row: new / import / rename / delete + playlist selector ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconAction(
                icon = Icons.Default.Add,
                contentDescription = "Playlist baru",
                onClick = { newPlaylistDialog = true; dialogInput = "" },
                size = 36.dp
            )
            IconAction(
                icon = Icons.Default.DriveFileMove,
                contentDescription = "Import playlist dari folder",
                onClick = { /* import from folder — desktop file dialog */ },
                size = 36.dp
            )
            IconAction(
                icon = Icons.Default.Edit,
                contentDescription = "Rename playlist",
                onClick = {
                    dialogInput = currentPlaylist.name
                    renameDialog = true
                },
                size = 36.dp
            )
            IconAction(
                icon = Icons.Default.Delete,
                contentDescription = "Hapus playlist",
                onClick = {
                    if (currentPlaylist.id != PlaylistStore.MAIN_ID) {
                        PlaylistStore.deletePlaylist(env, currentPlaylist.id)
                        selectedPlaylistId = PlaylistStore.MAIN_ID
                    }
                },
                size = 36.dp
            )
            // Playlist selector (dropdown)
            Box {
                Text(
                    text = currentPlaylist.name,
                    color = Ui.ColorPrimary,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clickable { menuOpen = true }
                        .padding(horizontal = 8.dp)
                )
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false }
                ) {
                    playlists.forEach { pl ->
                        DropdownMenuItem(
                            text = { Text(pl.name, color = Ui.ColorPrimary) },
                            onClick = {
                                selectedPlaylistId = pl.id
                                PlaylistStore.setActivePlaylistId(env, pl.id)
                                menuOpen = false
                            }
                        )
                    }
                }
            }
        }

        // ── Actions row: count + play-all + clear-all ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (currentPlaylist.entries.isEmpty()) "" else "${currentPlaylist.entries.size} lagu",
                color = Ui.ColorMuted2,
                fontFamily = Ui.ComicFontFamily,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            IconAction(
                icon = Icons.Default.PlaylistPlay,
                contentDescription = "Putar playlist",
                onClick = {
                    val start = PlaylistStore.startPlayAll(env)
                    if (start >= 0) {
                        val entry = PlaylistStore.queueEntries(env).getOrNull(start)
                        if (entry != null) session.play(entry)
                    }
                },
                size = 36.dp
            )
            IconAction(
                icon = Icons.Default.ClearAll,
                contentDescription = "Hapus semua",
                onClick = {
                    if (currentPlaylist.id == PlaylistStore.MAIN_ID) {
                        PlaylistStore.clear(env)
                    } else {
                        currentPlaylist.entries.indices.reversed().forEach { idx ->
                            PlaylistStore.removeFromPlaylist(env, currentPlaylist.id, idx)
                        }
                    }
                },
                size = 36.dp
            )
        }

        // ── Items list / search results / empty state ──
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            if (searchQuery.isNotBlank()) {
                // Search across all playlists: filter by title/uploader
                val q = searchQuery.lowercase()
                val hits = playlists.flatMap { pl ->
                    pl.entries.mapIndexed { idx, e -> Triple(pl, e, idx) }
                }.filter { (_, e, _) ->
                    e.title.lowercase().contains(q) || e.uploader.lowercase().contains(q)
                }
                if (hits.isEmpty()) {
                    EmptyText("Tidak ada playlist atau media yang cocok.")
                } else {
                    hits.forEach { (pl, entry, idx) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedPlaylistId = pl.id
                                    session.play(entry)
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlaylistPlay,
                                contentDescription = null,
                                tint = Ui.ColorMuted3,
                                modifier = Modifier.width(26.dp).height(26.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(entry.title, color = Ui.ColorPrimary, fontFamily = Ui.ComicFontFamily, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                                Text(pl.name, color = Ui.ColorMuted2, fontFamily = Ui.ComicFontFamily, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                }
            } else if (currentPlaylist.entries.isEmpty()) {
                EmptyText("Playlist masih kosong.\nTambahkan lagu dari hasil pencarian pakai tombol +.")
            } else {
                currentPlaylist.entries.forEachIndexed { idx, entry ->
                    val isCurrent = session.currentEntry?.videoUrl == entry.videoUrl
                    PlaylistItemRow(
                        entry = entry,
                        isCurrent = isCurrent,
                        onPlayPause = {
                            PlaylistStore.playFromPlaylist(env, currentPlaylist.id, idx)
                            session.play(entry)
                        },
                        onDownload = { /* open download sheet */ },
                        onAddToOther = { /* add to other playlist dialog */ }
                    )
                }
            }
        }
    }

    // ── New playlist dialog ──
    if (newPlaylistDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { newPlaylistDialog = false },
            title = { Text("Playlist baru", color = Ui.ColorPrimary) },
            text = {
                InputBox(
                    value = dialogInput,
                    onValueChange = { dialogInput = it },
                    placeholder = "Nama playlist",
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                OutlineButton(
                    text = "Simpan",
                    onClick = {
                        val name = dialogInput.trim()
                        if (name.isNotBlank()) {
                            val created = PlaylistStore.createPlaylist(env, name)
                            selectedPlaylistId = created.id
                        }
                        newPlaylistDialog = false
                    }
                )
            },
            dismissButton = {
                OutlineButton(text = "Batal", onClick = { newPlaylistDialog = false })
            }
        )
    }

    // ── Rename playlist dialog ──
    if (renameDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { renameDialog = false },
            title = { Text("Rename playlist", color = Ui.ColorPrimary) },
            text = {
                InputBox(
                    value = dialogInput,
                    onValueChange = { dialogInput = it },
                    placeholder = "Nama playlist",
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                OutlineButton(
                    text = "Simpan",
                    onClick = {
                        val name = dialogInput.trim()
                        if (name.isNotBlank()) {
                            PlaylistStore.renamePlaylist(env, currentPlaylist.id, name)
                        }
                        renameDialog = false
                    }
                )
            },
            dismissButton = {
                OutlineButton(text = "Batal", onClick = { renameDialog = false })
            }
        )
    }
}
