package com.example.uplay

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.FileObserver
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob

object LocalFileSyncObserver {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var installed = false
    private lateinit var syncRunnable: Runnable
    private val fileObservers = mutableMapOf<String, FileObserver>()
    private val watchedDirs = mutableSetOf<String>()

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appCtx = context.applicationContext
        syncRunnable = Runnable {
            scope.launch { LocalFolderImporter.syncAllLocalFiles(appCtx) }
            handler.post { refreshFileWatchers(appCtx) }
        }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                handler.removeCallbacks(syncRunnable)
                handler.postDelayed(syncRunnable, 500)
            }
        }
        appCtx.contentResolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, observer)
        handler.post { refreshFileWatchers(appCtx) }
    }

    fun syncNow(context: Context): Int {
        val result = LocalFolderImporter.syncAllLocalFiles(context)
        handler.post { refreshFileWatchers(context) }
        return result
    }

    private fun refreshFileWatchers(context: Context) {
        val dirs = LocalFolderImporter.localDirs(context)
        val newDirs = dirs - watchedDirs
        for (dir in newDirs) {
            runCatching {
                val fo = object : FileObserver(File(dir), FileObserver.DELETE or FileObserver.MOVED_FROM) {
                    override fun onEvent(event: Int, path: String?) {
                        if (event == FileObserver.DELETE || event == FileObserver.MOVED_FROM) {
                            handler.removeCallbacks(syncRunnable)
                            handler.postDelayed(syncRunnable, 500)
                        }
                    }
                }
                fo.startWatching()
                fileObservers[dir] = fo
                watchedDirs.add(dir)
            }
        }
        val removed = watchedDirs - dirs
        for (dir in removed) {
            fileObservers[dir]?.stopWatching()
            fileObservers.remove(dir)
            watchedDirs.remove(dir)
        }
    }
}
