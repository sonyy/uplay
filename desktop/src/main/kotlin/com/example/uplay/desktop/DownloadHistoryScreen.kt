package com.example.uplay.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.uplay.download.HistoryStore
import com.example.uplay.env.Env

// ════════════════════════════════════════════════════════════════════
// DOWNLOAD HISTORY SCREEN (activity_download_history.xml)
// list of past conversions, "Hapus yang selesai" button
// ════════════════════════════════════════════════════════════════════

@Composable
fun DownloadHistoryScreen(
    env: Env,
) {
    val downloads by HistoryStore.downloadsFlow.collectAsState()

    Column(modifier = Modifier.fillMaxWidth()) {
        if (downloads.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Belum ada hasil convert",
                    color = Ui.ColorMuted4,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 14.sp
                )
            }
        } else {
            downloads.forEach { task ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.title,
                            color = Ui.ColorPrimary,
                            fontFamily = Ui.ComicFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1
                        )
                        Text(
                            text = task.state.name,
                            color = Ui.ColorMuted2,
                            fontFamily = Ui.ComicFontFamily,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                    IconAction(
                        icon = Icons.Default.Delete,
                        contentDescription = "Hapus",
                        onClick = { HistoryStore.removeDownload(env, task.id) },
                        size = 36.dp,
                        iconSize = 18.dp
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
