package com.example.uplay

import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.uplay.databinding.ActivityVideoBinding
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.pickCompanionAudio
import com.example.uplay.extractor.preferOriginalLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Video counterpart of the audio stream player: resolves the same page URL the audio path uses,
// picks the best progressive stream (or merges video-only + companion audio), and plays it in a
// fullscreen PlayerView instead of the background service.
@UnstableApi
class VideoPlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGE_URL = "page_url"
        const val EXTRA_LOCAL_URI = "local_uri"
        const val EXTRA_TITLE = "title"
    }

    private lateinit var binding: ActivityVideoBinding
    private var player: ExoPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVideoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        supportActionBar?.hide()

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        binding.playerView.player = exo
        exo.playWhenReady = true
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Toast.makeText(
                    this@VideoPlayerActivity,
                    "Video gagal diputar (${error.errorCodeName}).",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })

        val localUri = intent.getStringExtra(EXTRA_LOCAL_URI)?.takeIf { it.isNotBlank() }
        val pageUrl = intent.getStringExtra(EXTRA_PAGE_URL)?.takeIf { it.isNotBlank() }
        when {
            localUri != null -> {
                exo.setMediaItem(MediaItem.fromUri(Uri.parse(localUri)))
                exo.prepare()
            }
            pageUrl != null -> resolveAndPlay(exo, pageUrl)
            else -> finish()
        }
    }

    private fun resolveAndPlay(exo: ExoPlayer, pageUrl: String) {
        lifecycleScope.launch {
            val bundle = withContext(Dispatchers.IO) {
                runCatching { Extractor.getStream(pageUrl) }.getOrNull()
            }
            if (bundle == null) {
                fail()
                return@launch
            }
            val factory = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(this@VideoPlayerActivity))
            val progressive = bundle.progressiveVideos
                .filter { !it.url.isNullOrBlank() }
                .maxByOrNull { it.height }
            val source = if (progressive != null) {
                factory.createMediaSource(MediaItem.fromUri(progressive.url!!))
            } else {
                val videoOnly = bundle.videoOnly
                    .filter { !it.url.isNullOrBlank() }
                    .maxByOrNull { it.height }
                if (videoOnly == null) {
                    fail()
                    return@launch
                }
                val videoSource = factory.createMediaSource(MediaItem.fromUri(videoOnly.url!!))
                val audioUrl = (pickCompanionAudio(bundle.audios, videoOnly.formatSuffix)
                    ?: preferOriginalLanguage(bundle.audios))?.url
                if (audioUrl.isNullOrBlank()) {
                    videoSource
                } else {
                    MergingMediaSource(videoSource, factory.createMediaSource(MediaItem.fromUri(audioUrl)))
                }
            }
            exo.setMediaSource(source)
            exo.prepare()
        }
    }

    private fun fail() {
        Toast.makeText(this, "Stream video tidak tersedia", Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
