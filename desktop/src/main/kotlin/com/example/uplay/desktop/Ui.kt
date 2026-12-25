package com.example.uplay.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Ui {
    // Colors
    val ColorDark = Color(0xFF000000)
    val ColorSurface = Color(0xFF000000)
    val ColorPrimary = Color(0xFFE3E3E3)
    val ColorMuted1 = Color(0xFF8A9099)
    val ColorMuted2 = Color(0xFF8A93A3)
    val ColorMuted3 = Color(0xFFA8B0C0)
    val ColorMuted4 = Color(0xFF9AA3B2)
    val ColorHint = Color(0xFF7A8496)
    val ColorWhite = Color(0xFFFFFFFF)
    val ColorDivider = Color(0xFFE3E3E3)
    val ColorBorder = Color(0xFF2A2A2A)

    // Layout spacing (dp)
    val PaddingScreen = 16.dp
    val PaddingCard = 16.dp
    val Gap8 = 8.dp
    val Gap10 = 10.dp
    val Gap12 = 12.dp
    val Gap16 = 16.dp
    val Gap24 = 24.dp

    // Component sizes (dp)
    val ToolbarHeight = 48.dp
    val InputHeight = 48.dp
    val IconButtonSize = 40.dp
    val IconButtonSmall = 36.dp
    val PlayPauseSize = 40.dp
    val EqBarWidth = 2.dp
    val EqBarHeight1 = 10.dp
    val EqBarHeight2 = 16.dp
    val EqBarHeight3 = 6.dp
    val SeekHeight = 24.dp

    // Typography (sp)
    val TitleSize = 22.sp
    val VideoTitleSize = 14.sp
    val ChannelSize = 12.sp
    val MetaSize = 11.sp
    val PlayerTitleSize = 12.sp
    val PlayerUploaderSize = 10.sp
    val EmptyStateSize = 14.sp

    // ── Comic Neue font family ──
    val FontRegular = Font("fonts/comic_neue_regular.ttf", FontWeight.Normal)
    val FontBold = Font("fonts/comic_neue_bold.ttf", FontWeight.Bold)
    val ComicFontFamily = FontFamily(FontRegular, FontBold)
}

// Convenience aliases
val Muted1 = Ui.ColorMuted1
val Muted2 = Ui.ColorMuted2
val Muted3 = Ui.ColorMuted3
val Muted4 = Ui.ColorMuted4
