package com.example.uplay

import com.example.uplay.env.Env

object NetworkPolicy {
    const val PREFS_NAME = "uplay_settings"
    const val KEY_ALLOW_MOBILE_DATA = "allow_mobile_data"
    const val KEY_AUTO_SAVE_PREFETCH = "auto_save_prefetch"

    /** Default false: paid cellular data is opt-in only. */
    fun allowMobileData(env: Env): Boolean =
        env.prefs(PREFS_NAME).getBoolean(KEY_ALLOW_MOBILE_DATA, false)

    fun autoSavePrefetch(env: Env): Boolean =
        env.prefs(PREFS_NAME).getBoolean(KEY_AUTO_SAVE_PREFETCH, false)

    fun isCellular(env: Env): Boolean = env.network.isCellular

    /** Everything network-bound (search, streaming, download) goes through here. */
    fun canUseNetwork(env: Env): Boolean =
        allowMobileData(env) || !isCellular(env) || isUnmetered(env)

    const val BLOCKED_MESSAGE = "Data seluler tidak diizinkan. Aktifkan di Pengaturan atau sambungkan ke Wi-Fi."

    fun isUnmetered(env: Env): Boolean = env.network.isUnmetered

    fun shouldAutoDownload(prefetchEnabled: Boolean, unmetered: Boolean): Boolean =
        prefetchEnabled && unmetered
}
