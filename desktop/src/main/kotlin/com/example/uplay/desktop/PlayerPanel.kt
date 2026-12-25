package com.example.uplay.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ════════════════════════════════════════════════════════════════════
// BOTTOM PLAYER PANEL (replicates view_player_panel.xml)
// Layout: divider (1.5dp #E3E3E3) → row (EQ bars + title/uploader + shuffle/prev/play-pause/next) → seek row (0:00 labels 10sp + seek bar)
// ════════════════════════════════════════════════════════════════════

@Composable
fun PlayerPanel(
    isPlaying: Boolean,
    title: String,
    uploader: String,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
    shuffleEnabled: Boolean = false,
    onToggleShuffle: () -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ui.ColorDark)
            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 2.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)
        ) {
            // 1.5dp top divider (bg #E3E3E3)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.5f.dp)
                    .background(Ui.ColorPrimary)
            )

            // Top row: EQ bars (if playing) + title/uploader (flex) + transport buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // EQ bars when playing
                if (isPlaying) {
                    Row(modifier = Modifier.width(14.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) {
                        Box(Modifier.width(Ui.EqBarWidth).height(Ui.EqBarHeight1).background(Ui.ColorPrimary))
                        Box(Modifier.width(Ui.EqBarWidth).height(Ui.EqBarHeight2).background(Ui.ColorPrimary))
                        Box(Modifier.width(Ui.EqBarWidth).height(Ui.EqBarHeight3).background(Ui.ColorPrimary))
                    }
                    Spacer(Modifier.width(8.dp))
                }

                // Title (12sp bold) + uploader (10sp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = Ui.ColorPrimary,
                        fontFamily = Ui.ComicFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = Ui.PlayerTitleSize,
                        maxLines = 1
                    )
                    Text(
                        text = uploader,
                        color = Ui.ColorMuted2,
                        fontFamily = Ui.ComicFontFamily,
                        fontSize = Ui.PlayerUploaderSize,
                        maxLines = 1
                    )
                }

                // Transport buttons: shuffle/prev/play-pause/next (36-40dp)
                IconAction(
                    icon = Icons.Default.Shuffle,
                    contentDescription = "Shuffle",
                    onClick = onToggleShuffle,
                    tint = if (shuffleEnabled) Ui.ColorWhite else Ui.ColorMuted1,
                    size = 36.dp,
                    iconSize = 24.dp
                )
                IconAction(
                    icon = Icons.Default.SkipPrevious,
                    contentDescription = "Sebelumnya",
                    onClick = onPrev,
                    tint = Ui.ColorPrimary,
                    size = 36.dp,
                    iconSize = 24.dp
                )
                IconAction(
                    icon = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Jeda" else "Putar",
                    onClick = onTogglePlay,
                    tint = Ui.ColorPrimary,
                    size = 40.dp,
                    iconSize = 24.dp
                )
                IconAction(
                    icon = Icons.Default.SkipNext,
                    contentDescription = "Berikutnya",
                    onClick = onNext,
                    tint = Ui.ColorPrimary,
                    size = 36.dp,
                    iconSize = 24.dp
                )
            }

            // Seek bar row: position label (10sp) + seek + duration label (10sp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatTimeMs(positionMs),
                    color = Ui.ColorMuted3,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 10.sp
                )
                androidx.compose.material3.Slider(
                    value = if (durationMs > 0)
                        positionMs.coerceIn(0L, durationMs).toFloat() / durationMs.toFloat()
                    else 0f,
                    onValueChange = onSeek,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (durationMs > 0) formatTimeMs(durationMs) else "0:00",
                    color = Ui.ColorMuted3,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 10.sp
                )
            }
        }
    }
}
