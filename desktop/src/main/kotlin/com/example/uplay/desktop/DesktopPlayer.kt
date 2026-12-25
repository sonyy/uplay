package com.example.uplay.desktop

import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter

class DesktopPlayer {
    private val factory: MediaPlayerFactory?
    private val player: MediaPlayer?

    val isAvailable: Boolean get() = player != null
    val availableChange = mutableListOf<(Boolean) -> Unit>()

    init {
        var f: MediaPlayerFactory? = null
        var p: MediaPlayer? = null
        try {
            f = MediaPlayerFactory()
            p = f.mediaPlayers().newMediaPlayer()
            p.events().addMediaPlayerEventListener(MediaPlayerEventAdapter())
        } catch (t: Throwable) {
            System.err.println("VLCJ native lib not available on this machine: ${t.message}")
            try { p?.release() } catch (_: Throwable) {}
            try { f?.release() } catch (_: Throwable) {}
            f = null
            p = null
        }
        factory = f
        player = p
    }

    fun play(url: String) {
        player?.media()?.play(url)
    }

    fun pause() {
        player?.controls()?.pause()
    }

    fun resume() {
        player?.controls()?.play()
    }

    fun stop() {
        player?.controls()?.stop()
    }

    fun seekFraction(f: Float) {
        player?.controls()?.setPosition(f)
    }

    fun time(): Long = player?.status()?.time() ?: -1L

    fun length(): Long = player?.status()?.length() ?: -1L

    fun release() {
        try { player?.release() } catch (_: Throwable) {}
        try { factory?.release() } catch (_: Throwable) {}
    }
}
