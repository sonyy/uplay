package com.example.uplay.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.BasicTextField

// ════════════════════════════════════════════════════════════════════
// REUSABLE UPLAY COMPOSABLES (Widget.Uplay.* equivalents)
// ════════════════════════════════════════════════════════════════════

// ── Header row: title left + 4 header nav icon buttons ──
@Composable
fun HeaderRow(
    title: String,
    active: Screen,
    onNavigate: (Screen) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ui.ColorDark)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = Ui.ColorPrimary,
            fontFamily = Ui.ComicFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = Ui.TitleSize,
            modifier = Modifier.weight(1f)
        )
        HeaderTab(Icons.Default.Home, "Home", active is Screen.Home) { onNavigate(Screen.Home) }
        HeaderTab(Icons.AutoMirrored.Filled.PlaylistPlay, "Playlist", active is Screen.Playlist) { onNavigate(Screen.Playlist) }
        HeaderTab(Icons.Default.Autorenew, "Convert", active is Screen.Downloads) { onNavigate(Screen.Downloads) }
        HeaderTab(Icons.Default.Settings, "Pengaturan", active is Screen.Settings) { onNavigate(Screen.Settings) }
    }
}

@Composable
private fun HeaderTab(icon: ImageVector, desc: String, active: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(Ui.IconButtonSize)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = desc,
            tint = if (active) Ui.ColorWhite else Ui.ColorMuted1,
            modifier = Modifier.size(24.dp)
        )
    }
}

// ── Widget.Uplay.Button: black fill, 1.5dp #E3E3E3 stroke, 10dp radius ──
@Composable
fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fontSizeSp: Int = 14,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Ui.ColorDark)
            .border(1.5.dp, if (enabled) Ui.ColorPrimary else Ui.ColorMuted1, shape)
            .clickable(onClick = { if (enabled) onClick() })
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) Ui.ColorPrimary else Ui.ColorMuted1,
            fontFamily = Ui.ComicFontFamily,
            fontSize = fontSizeSp.sp
        )
    }
}

// ── Icon action button: 36-40dp, tint-aware ──
@Composable
fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = Ui.ColorPrimary,
    size: Dp = Ui.IconButtonSmall,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(size)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) tint else Ui.ColorMuted1.copy(alpha = 0.4f),
            modifier = Modifier.size(iconSize)
        )
    }
}

// ── bg_input style text field ──
@Composable
fun InputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    onSubmit: () -> Unit = {},
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .height(Ui.InputHeight)
            .clip(shape)
            .background(Ui.ColorDark)
            .border(1.dp, Ui.ColorPrimary, shape)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = Ui.ColorHint,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 14.sp
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = Ui.ColorPrimary,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(Ui.ColorPrimary),
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() })
            )
        }
        if (trailing != null) trailing()
    }
}

// ── Clear (X) button ──
@Composable
fun ClearButton(onClear: () -> Unit) {
    IconButton(onClick = onClear, modifier = Modifier.size(34.dp)) {
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Hapus",
            tint = Ui.ColorMuted3,
            modifier = Modifier.size(18.dp)
        )
    }
}

// ── EQ bars: 3 vertical bars 2dp wide, heights 10/16/6dp ──
@Composable
fun EqBars(playing: Boolean, modifier: Modifier = Modifier) {
    if (!playing) return
    Row(
        modifier = modifier.height(16.dp).width(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Box(Modifier.width(Ui.EqBarWidth).height(Ui.EqBarHeight1).background(Ui.ColorPrimary))
        Box(Modifier.width(Ui.EqBarWidth).height(Ui.EqBarHeight2).background(Ui.ColorPrimary))
        Box(Modifier.width(Ui.EqBarWidth).height(Ui.EqBarHeight3).background(Ui.ColorPrimary))
    }
}

// ── Section title (18sp bold) ──
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = Ui.ColorPrimary,
        fontFamily = Ui.ComicFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        modifier = modifier
    )
}

// ── Empty state text ──
@Composable
fun EmptyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = Ui.ColorMuted4,
        fontFamily = Ui.ComicFontFamily,
        fontSize = Ui.EmptyStateSize,
        modifier = modifier.padding(24.dp)
    )
}

// ── Thin horizontal divider (#2A2A2A) ──
@Composable
fun ThinDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Ui.ColorBorder)
    )
}

// ── bg_card container: black fill, 1.5dp #E3E3E3 stroke, 10dp radius ──
@Composable
fun CardBox(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Ui.ColorDark)
            .border(1.5.dp, Ui.ColorPrimary, shape)
            .padding(16.dp)
    ) {
        content()
    }
}

// ── Thin 4dp progress bar ──
@Composable
fun UplayProgressBar(
    progress: Float? = null, // null = indeterminate
    modifier: Modifier = Modifier,
) {
    if (progress == null) {
        LinearProgressIndicator(
            modifier = modifier.fillMaxWidth().height(4.dp),
            color = Ui.ColorPrimary,
            trackColor = Ui.ColorDark
        )
    } else {
        LinearProgressIndicator(
            progress = { progress },
            modifier = modifier.fillMaxWidth().height(4.dp),
            color = Ui.ColorPrimary,
            trackColor = Ui.ColorDark
        )
    }
}

@Composable
fun VSpace(dp: Int) {
    Spacer(Modifier.height(dp.dp))
}
