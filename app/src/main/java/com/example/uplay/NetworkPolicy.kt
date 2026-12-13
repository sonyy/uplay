package com.example.uplay

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

object NetworkPolicy {
    const val PREFS_NAME = "uplay_settings"
    const val KEY_ALLOW_MOBILE_DATA = "allow_mobile_data"

    /** Default false: paid cellular data is opt-in only. */
    fun allowMobileData(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ALLOW_MOBILE_DATA, false)

    fun isCellular(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } catch (e: Exception) {
            false
        }
    }

    /** Everything network-bound (search, streaming, download) goes through here. */
    fun canUseNetwork(context: Context): Boolean =
        allowMobileData(context) || !isCellular(context) || isUnmetered(context)

    const val BLOCKED_MESSAGE = "Data seluler tidak diizinkan. Aktifkan di Pengaturan atau sambungkan ke Wi-Fi."

    fun isUnmetered(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (e: Exception) {
            false
        }
    }

    fun shouldAutoDownload(prefetchEnabled: Boolean, unmetered: Boolean): Boolean =
        prefetchEnabled && unmetered
}
