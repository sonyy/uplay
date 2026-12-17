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
        if (!NetworkPolicy.canUseNetwork(context)) {
            return@withContext SyncReport(errors = listOf(NetworkPolicy.BLOCKED_MESSAGE))
        }
        val token = try { getToken(context) } catch (e: Exception) {
            Log.w(TAG, "token fetch failed", e)
            return@withContext SyncReport(errors = listOf("Gagal ambil token: ${e.message}"))
        }
        
        val maxRetries = 3
        var attempt = 0
        var lastReport = SyncReport()
        while (attempt < maxRetries) {
            if (!NetworkPolicy.canUseNetwork(context)) {
                return@withContext SyncReport(errors = listOf(NetworkPolicy.BLOCKED_MESSAGE))
            }
            try {
                val report = DriveSyncManager(context).syncAll(token, progress)
                if (report.errors.isEmpty()) {
                    return@withContext report
                }
                lastReport = report
                val hasNetworkError = report.errors.any { it.contains("SocketTimeout") || it.contains("UnknownHost") || it.contains("Connection") || it.contains("timeout") }
                if (!hasNetworkError) {
                    return@withContext report
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "sync attempt ${attempt + 1} failed", e)
                lastReport = SyncReport(errors = listOf("Sync gagal (coba ${attempt + 1}): ${e.message}"))
                val hasNetworkError = e.message?.contains("SocketTimeout") == true || e.message?.contains("UnknownHost") == true || e.message?.contains("Connection") == true
                if (!hasNetworkError && attempt > 0) {
                    return@withContext lastReport
                }
            }
            attempt++
            if (attempt < maxRetries) {
                progress?.invoke("Koneksi terputus/timeout, mencoba ulang (${attempt}/${maxRetries})...")
                kotlinx.coroutines.delay(2000L * attempt)
            }
        }
        lastReport
    }
}
