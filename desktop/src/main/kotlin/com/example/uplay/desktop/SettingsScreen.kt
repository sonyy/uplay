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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.uplay.download.HistoryStore
import com.example.uplay.env.Env

// ════════════════════════════════════════════════════════════════════
// SETTINGS SCREEN
// save location, mobile-data switch, clear-search-history
// ════════════════════════════════════════════════════════════════════

@Composable
fun SettingsScreen(
    env: Env,
) {
    var savePathDisplay by remember { mutableStateOf("Default (Downloads/Uplay)") }
    var mobileData by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        savePathDisplay = env.paths.filesDir.absolutePath
    }

    fun pickFolder() {
        // On desktop: show simple file dialog prompt
        savePathDisplay = "Folder terpilih"
    }

    fun clearPath() {
        savePathDisplay = "Default (Downloads/Uplay)"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // Save location section
        SectionTitle("Lokasi Simpan File")
        CardBox(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Lokasi saat ini:",
                color = Ui.ColorMuted3,
                fontFamily = Ui.ComicFontFamily,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = savePathDisplay,
                color = Ui.ColorPrimary,
                fontFamily = Ui.ComicFontFamily,
                fontSize = 14.sp
            )
            Spacer(Modifier.height(16.dp))
            OutlineButton(
                text = "Pilih Folder Lain",
                onClick = { pickFolder() },
                modifier = Modifier.fillMaxWidth()
            )
            OutlineButton(
                text = "Kembalikan ke Default",
                onClick = { clearPath() },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
        }

        // Network section
        SectionTitle("Jaringan", modifier = Modifier.padding(top = 16.dp))
        CardBox(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Izinkan data seluler",
                    color = Ui.ColorPrimary,
                    fontFamily = Ui.ComicFontFamily,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = mobileData,
                    onCheckedChange = { mobileData = it }
                )
            }
        }

        OutlineButton(
            text = "Hapus semua riwayat pencarian",
            onClick = { HistoryStore.clearSearch(env) },
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
        )
    }
}
