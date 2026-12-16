package com.example.uplay

import android.content.Context
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DriveSyncWorker {
    private const val TAG = "DriveSyncWorker"
    const val SCOPE = "oauth2:https://www.googleapis.com/auth/drive"

    suspend fun getToken(context: Context): String = withContext(Dispatchers.IO) {
        val account = DriveSyncPrefs.accountEmail(context)
            ?: throw IllegalStateException("Belum login Google Drive")
        GoogleAuthUtil.getToken(context, account, SCOPE)
    }

    suspend fun runNow(context: Context, progress: ((String) -> Unit)? = null): SyncReport = withContext(Dispatchers.IO) {
        val token = try { getToken(context) } catch (e: Exception) {
            Log.w(TAG, "token fetch failed", e)
            return@withContext SyncReport(errors = listOf("Gagal ambil token: ${e.message}"))
        }
        try {
            DriveSyncManager(context).syncAll(token, progress)
        } catch (e: Exception) {
            Log.w(TAG, "sync failed", e)
            SyncReport(errors = listOf("Sync gagal: ${e.message}"))
        }
    }
}
