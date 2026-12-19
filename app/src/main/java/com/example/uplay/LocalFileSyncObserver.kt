package com.example.uplay

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob

object LocalFileSyncObserver {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var installed = false
    private lateinit var syncRunnable: Runnable

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appCtx = context.applicationContext
        syncRunnable = Runnable {
            scope.launch { LocalFolderImporter.syncAllLocalFiles(appCtx) }
        }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                handler.removeCallbacks(syncRunnable)
                handler.postDelayed(syncRunnable, 500)
            }
        }
        appCtx.contentResolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, observer)
    }

    fun syncNow(context: Context): Int = LocalFolderImporter.syncAllLocalFiles(context)
}
