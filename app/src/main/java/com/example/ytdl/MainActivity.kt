package com.example.ytdl

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.ytdl.databinding.ActivityMainBinding
import com.example.ytdl.download.DownloadService
import com.example.ytdl.download.DownloadState
import com.example.ytdl.download.HistoryStore
import com.example.ytdl.extractor.Extractor
import com.example.ytdl.extractor.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: VideoAdapter
    private val items = mutableListOf<VideoItem>()
    private var nextPage: Page? = null
    private var currentQuery: String = ""
    private var loading = false
    private var suggestJob: Job? = null
    private var playJob: Job? = null
    private val suggestHandler = Handler(Looper.getMainLooper())
    private val historyDropdownHandler = Handler(Looper.getMainLooper())
    private val showHistoryRunnable = Runnable { tryShowHistoryDropDown() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        PlaylistStore.load(this)

        adapter = VideoAdapter(
            items,
            onVideoClick = { item -> showDownloadSheet(item) },
            onChannelClick = { item -> openChannel(item) },
            onPlayClick = { item -> onPlayItem(item) },
            onAddToPlaylistClick = { item -> onAddToPlaylist(item) },
            playingUrlProvider = { PlaybackStateHolder.state.value.videoUrl },
            isActivelyPlayingProvider = { val s = PlaybackStateHolder.state.value; s.isPlaying || s.isLoading }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter

        lifecycleScope.launch {
            PlaybackStateHolder.state.collect { st ->
                when {
                    st.error != null -> {
                        binding.statusText.text = "Error audio: ${st.error.take(80)}"
                        Toast.makeText(this@MainActivity, st.error, Toast.LENGTH_LONG).show()
                    }
                    st.isLoading -> binding.statusText.text = "Memuat audio..."
                    st.isPlaying -> binding.statusText.text = "Memutar: ${st.title.take(60)}"
                    st.videoUrl != null -> {
                        if (currentQuery.isNotBlank() && items.isNotEmpty()) {
                            binding.statusText.text = "${items.size} hasil"
                        }
                    }
                }
                adapter.refreshPlayingIcons()
                binding.playerPanel.bind(st)
                binding.playerPanel.visibility = if (st.videoUrl != null) View.VISIBLE else View.GONE
            }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.progress.collect { p -> binding.playerPanel.bindProgress(p) }
        }

        binding.btnSearch.setOnClickListener { submitSearch() }
        binding.etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { submitSearch(); true } else false
        }

        binding.btnLoadMore.setOnClickListener { loadMore() }
        binding.swipeRefresh.setOnRefreshListener {
            if (currentQuery.isNotBlank()) doSearch() else binding.swipeRefresh.isRefreshing = false
        }
        binding.btnDownloads.setOnClickListener { showDownloadHistory() }
        binding.btnPlaylist.setOnClickListener { startActivity(Intent(this, PlaylistActivity::class.java)) }
        binding.btnSettingsQuick.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        setupSuggestions()

        binding.emptyState.text = "Cari video YouTube lalu download MP3/video.\nTanpa API key, tanpa layanan berbayar."
        maybeAskNotificationPermission()
        resumeIncompleteDownloads()
        updateSavePathDisplay()
    }

    private fun updateSavePathDisplay() {
        binding.tvSavePath.text = SettingsActivity.getSavePathDisplay(this)
    }

    override fun onResume() {
        super.onResume()
        updateSavePathDisplay()
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun submitSearch() {
        suggestJob?.cancel()
        historyDropdownHandler.removeCallbacks(showHistoryRunnable)
        binding.etQuery.dismissDropDown()
        hideKeyboard()
        clearFocusOnQuery()
        doSearch()
    }

    private fun updateClearButtonVisibility() {
        val hasText = !binding.etQuery.text.isNullOrEmpty()
        binding.btnClearQuery.visibility = if (hasText) View.VISIBLE else View.GONE
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = binding.etQuery.windowToken
        if (token != null) {
            imm?.hideSoftInputFromWindow(token, 0)
        } else {
            currentFocus?.let { imm?.hideSoftInputFromWindow(it.windowToken, 0) }
        }
    }

    private fun clearFocusOnQuery() {
        // Keep focus off the field so the keyboard does not re-open and results stay visible.
        if (binding.etQuery.hasFocus()) {
            binding.etQuery.clearFocus()
        }
    }

    private fun onPlayItem(item: VideoItem) {
        val st = PlaybackStateHolder.state.value
        if (st.videoUrl == item.url && st.isPlaying) {
            AudioStreamPlayerFacade.pause(this)
            return
        }
        if (st.videoUrl == item.url && st.isPaused) {
            AudioStreamPlayerFacade.toggleCurrent(this)
            return
        }
        if (st.videoUrl == item.url && st.isLoading) {
            AudioStreamPlayerFacade.pause(this)
            return
        }
        // Add to queue (dedup by URL) and start background streaming immediately.
        // Service resolves the original-language audio URL on a background thread;
        // no download/convert is involved — playback starts as soon as buffering allows.
        AudioStreamPlayerFacade.playNow(
            this,
            PlaylistEntry(videoUrl = item.url, title = item.name, uploader = item.uploaderName)
        )
        binding.statusText.text = "Memuat audio..."
    }

    private fun onAddToPlaylist(item: VideoItem) {
        val entry = PlaylistEntry(videoUrl = item.url, title = item.name, uploader = item.uploaderName)
        val idx = PlaylistStore.add(this, entry)
        AudioPrefetcher.prefetch(this, entry)
        Toast.makeText(this, "Ditambah ke playlist (#${idx + 1})", Toast.LENGTH_SHORT).show()
    }

    private fun doSearch() {
        val q = binding.etQuery.text?.toString()?.trim().orEmpty()
        if (q.isBlank()) {
            Toast.makeText(this, "Masukkan kata kunci", Toast.LENGTH_SHORT).show()
            return
        }
        HistoryStore.addSearch(this, q)
        playJob?.cancel()
        currentQuery = q
        nextPage = null
        items.clear()
        adapter.notifyDataSetChanged()
        fetchSearch(reset = true)
    }

    private fun fetchSearch(reset: Boolean) {
        if (loading) return
        loading = true
        showLoading(true)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    Extractor.search(currentQuery, if (reset) null else nextPage)
                }
                if (reset) items.clear()
                val start = items.size
                items.addAll(result.items)
                nextPage = result.nextPage
                adapter.notifyItemRangeInserted(start, result.items.size)
                binding.btnLoadMore.visibility = if (nextPage != null) View.VISIBLE else View.GONE
                binding.emptyState.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                binding.statusText.text = if (items.isEmpty()) "Tidak ada hasil" else "${items.size} hasil"
                result.correctedSearch?.let {
                    Toast.makeText(this@MainActivity, "Saran: $it", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this@MainActivity, "Gagal: ${e.message}", Toast.LENGTH_LONG).show()
                binding.statusText.text = "Error: ${e.message?.take(80)}"
            } finally {
                loading = false
                showLoading(false)
            }
        }
    }

    private fun loadMore() {
        if (nextPage == null || currentQuery.isBlank()) return
        fetchSearch(reset = false)
    }

    private fun setupSuggestions() {
        binding.etQuery.threshold = 1
        binding.etQuery.setOnItemClickListener { parent, _, position, _ ->
            val value = parent.getItemAtPosition(position)?.toString().orEmpty()
            if (value.isNotBlank()) {
                binding.etQuery.setText(value)
                binding.etQuery.setSelection(value.length)
                submitSearch()
            }
        }
        binding.btnClearQuery.setOnClickListener {
            binding.etQuery.text?.clear()
            binding.etQuery.dismissDropDown()
            suggestJob?.cancel()
            updateClearButtonVisibility()
            binding.etQuery.requestFocus()
        }
        binding.btnClearQuery.setOnLongClickListener {
            clearSearchHistoryFromDropdown()
            true
        }
        updateClearButtonVisibility()
        binding.etQuery.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) showHistoryOnFocusIfEmpty()
        }
        // Tapping an already-focused field does not fire onFocusChange (e.g. keyboard was
        // dismissed by Back, then tapped again), so re-show history on click too.
        binding.etQuery.setOnClickListener {
            if (binding.etQuery.text.isNullOrEmpty()) showHistoryOnFocusIfEmpty()
        }
        binding.etQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateClearButtonVisibility()
                if (s.isNullOrEmpty() && binding.etQuery.hasFocus()) showHistoryOnFocusIfEmpty()
                val q = s?.toString()?.trim().orEmpty()
                suggestJob?.cancel()
                if (q.length < 2) return
                suggestJob = lifecycleScope.launch {
                    delay(300)
                    val suggestions = withContext(Dispatchers.IO) {
                        runCatching { Extractor.getSearchSuggestions(q) }.getOrDefault(emptyList())
                    }
                    if (q == binding.etQuery.text?.toString()?.trim().orEmpty() && suggestions.isNotEmpty() && binding.etQuery.hasFocus()) {
                        val adapterSug = ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, suggestions)
                        binding.etQuery.setAdapter(adapterSug)
                        binding.etQuery.showDropDown()
                    }
                }
            }

            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun showHistoryOnFocusIfEmpty() {
        if (!binding.etQuery.text.isNullOrEmpty()) return
        val history = HistoryStore.getSearchHistory(this)
        if (history.isEmpty()) return
        val adapterSug = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, history)
        binding.etQuery.setAdapter(adapterSug)
        // adjustResize relayouts the window when the IME opens, which can dismiss the popup.
        // Show now and again shortly after so history appears as soon as the keyboard is up.
        historyDropdownHandler.removeCallbacks(showHistoryRunnable)
        historyDropdownHandler.post(showHistoryRunnable)
        historyDropdownHandler.postDelayed(showHistoryRunnable, 250)
    }

    private fun tryShowHistoryDropDown() {
        if (!binding.etQuery.hasFocus()) return
        if (!binding.etQuery.text.isNullOrEmpty()) return
        val count = binding.etQuery.adapter?.count ?: 0
        if (count == 0) return
        try {
            binding.etQuery.showDropDown()
        } catch (_: Exception) {
        }
    }

    private fun clearSearchHistoryFromDropdown() {
        HistoryStore.clearSearch(this)
        binding.etQuery.dismissDropDown()
        Toast.makeText(this, "Riwayat pencarian dihapus", Toast.LENGTH_SHORT).show()
    }

    private fun showDownloadHistory() {
        startActivity(Intent(this, DownloadHistoryActivity::class.java))
    }

    private fun maybeAskNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    private fun resumeIncompleteDownloads() {
        val tasks = HistoryStore.getDownloads(this)
        tasks.filter { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED || it.state == DownloadState.CONVERTING }
            .forEach {
                it.state = DownloadState.PAUSED
                it.message = "Terhenti, bisa dilanjutkan"
                HistoryStore.upsertDownload(this, it)
            }
    }

    private fun showLoading(show: Boolean) {
        binding.progress.visibility = if (show) View.VISIBLE else View.GONE
        binding.swipeRefresh.isRefreshing = false
    }

    private fun showDownloadSheet(item: VideoItem) {
        val sheet = DownloadBottomSheet.newInstance(item.url, item.name, item.uploaderName, item.uploaderUrl)
        sheet.show(supportFragmentManager, "download")
    }

    override fun onDestroy() {
        // Intentionally do not stop PlaybackService: audio keeps playing in background / screen locked.
        playJob?.cancel()
        super.onDestroy()
    }

    private fun openChannel(item: VideoItem) {
        val url = item.uploaderUrl
        if (url.isBlank()) {
            Toast.makeText(this, "URL channel tidak tersedia", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, ChannelActivity::class.java)
        intent.putExtra(ChannelActivity.EXTRA_CHANNEL_URL, url)
        intent.putExtra(ChannelActivity.EXTRA_CHANNEL_NAME, item.uploaderName)
        startActivity(intent)
    }
}
