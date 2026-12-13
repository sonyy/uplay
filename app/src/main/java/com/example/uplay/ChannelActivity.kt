package com.example.uplay

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import coil.transform.CircleCropTransformation
import com.example.uplay.databinding.ActivityChannelBinding
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page

class ChannelActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CHANNEL_URL = "channel_url"
        const val EXTRA_CHANNEL_NAME = "channel_name"
    }

    private lateinit var binding: ActivityChannelBinding
    private lateinit var adapter: VideoAdapter
    private val items = mutableListOf<VideoItem>()
    private var nextPage: Page? = null
    private var channelUrl: String = ""
    private var currentVideosTabUrl: String? = null
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChannelBinding.inflate(layoutInflater)
        setContentView(binding.root)

        channelUrl = intent.getStringExtra(EXTRA_CHANNEL_URL).orEmpty()
        val name = intent.getStringExtra(EXTRA_CHANNEL_NAME).orEmpty()
        binding.channelName.text = name.ifBlank { "Channel" }
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = VideoAdapter(
            items,
            onVideoClick = { item -> showDownloadSheet(item) },
            onChannelClick = { /* already here */ },
            onPlayVideoClick = { item -> playVideo(item) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter
        binding.btnLoadMore.visibility = View.GONE
        binding.recycler.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (nextPage == null || loading || items.isEmpty()) return
                if (lm.findLastVisibleItemPosition() >= items.size - 3) loadMore()
            }
        })

        if (channelUrl.isBlank()) {
            Toast.makeText(this, "Channel URL kosong", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        loadChannel()
    }

    private fun loadChannel() {
        if (loading) return
        if (!NetworkPolicy.canUseNetwork(this)) {
            android.widget.Toast.makeText(this, NetworkPolicy.BLOCKED_MESSAGE, android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        loading = true
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Extractor.getChannel(channelUrl) }
                binding.channelName.text = result.name.ifBlank { binding.channelName.text }
                binding.channelMeta.text = buildString {
                    if (result.subscriberCount >= 0) append("${formatCount(result.subscriberCount)} subscribers")
                    result.description?.takeIf { it.isNotBlank() }?.let {
                        if (isNotEmpty()) append(" • ")
                        append(it.take(120))
                    }
                }
                if (!result.avatarUrl.isNullOrBlank()) {
                    binding.channelAvatar.load(result.avatarUrl) {
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.ic_person)
                        error(R.drawable.ic_person)
                    }
                }
                if (!result.bannerUrl.isNullOrBlank()) {
                    binding.channelBanner.load(result.bannerUrl) { crossfade(true) }
                }
                items.clear()
                items.addAll(result.items)
                nextPage = result.nextPage
                currentVideosTabUrl = result.videosTabUrl
                adapter.notifyDataSetChanged()
                binding.btnLoadMore.visibility = View.GONE
                binding.emptyState.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this@ChannelActivity, "Gagal memuat channel: ${e.message}", Toast.LENGTH_LONG).show()
                binding.emptyState.visibility = View.VISIBLE
                binding.emptyState.text = "Gagal: ${e.message}"
            } finally {
                loading = false
                binding.progress.visibility = View.GONE
            }
        }
    }

    private fun loadMore() {
        val page = nextPage ?: return
        if (loading) return
        loading = true
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val tabUrl = currentVideosTabUrl
                val result = withContext(Dispatchers.IO) { Extractor.getChannelMore(channelUrl, tabUrl, page) }
                val start = items.size
                items.addAll(result.items)
                nextPage = result.nextPage
                adapter.notifyItemRangeInserted(start, result.items.size)
                binding.btnLoadMore.visibility = if (nextPage != null) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                Toast.makeText(this@ChannelActivity, "Gagal load more: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                loading = false
                binding.progress.visibility = View.GONE
            }
        }
    }

    private fun playVideo(item: VideoItem) {
        if (PlaybackStateHolder.state.value.isPlaying) AudioStreamPlayerFacade.pause(this)
        startActivity(android.content.Intent(this, VideoPlayerActivity::class.java).apply {
            putExtra(VideoPlayerActivity.EXTRA_PAGE_URL, item.url)
            putExtra(VideoPlayerActivity.EXTRA_TITLE, item.name)
            putExtra(VideoPlayerActivity.EXTRA_AUTOPLAY, true)
        })
    }

    private fun showDownloadSheet(item: VideoItem) {
        val sheet = DownloadBottomSheet.newInstance(item.url, item.name, item.uploaderName, item.uploaderUrl)
        sheet.show(supportFragmentManager, "download")
    }

    private fun formatCount(v: Long): String {
        return when {
            v >= 1_000_000_000 -> String.format("%.1fB", v / 1_000_000_000.0)
            v >= 1_000_000 -> String.format("%.1fM", v / 1_000_000.0)
            v >= 1_000 -> String.format("%.1fK", v / 1_000.0)
            else -> v.toString()
        }
    }
}
