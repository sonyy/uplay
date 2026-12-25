package com.example.uplay.download

import android.content.Context
import com.example.uplay.AndroidEnv
import com.example.uplay.AudioCache
import com.example.uplay.NetworkPolicy
import com.example.uplay.PlaylistStore
import com.example.uplay.PlaylistEntry
import java.io.File

// Context-taking overloads for functions that moved to :shared, visible inside
// package com.example.uplay.download (DownloadService.kt) without imports.

fun AudioCache.existing(context: Context, entry: PlaylistEntry): File? =
    existing(AndroidEnv.forContext(context), entry)

fun HistoryStore.getDownloads(context: Context): List<DownloadTask> =
    getDownloads(AndroidEnv.forContext(context))

fun HistoryStore.upsertDownload(context: Context, task: DownloadTask) =
    upsertDownload(AndroidEnv.forContext(context), task)

fun PlaylistStore.upsertLocalDownload(context: Context, entry: PlaylistEntry) =
    upsertLocalDownload(AndroidEnv.forContext(context), entry)

fun NetworkPolicy.canUseNetwork(context: Context): Boolean =
    canUseNetwork(AndroidEnv.forContext(context))