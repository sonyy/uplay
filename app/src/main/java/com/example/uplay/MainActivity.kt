package com.example.uplay

import android.Manifest
import android.content.Context
import android.content.Intent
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
import android.view.animation.AnimationUtils
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.uplay.databinding.ActivityMainBinding
import com.example.uplay.download.DownloadService
import com.example.uplay.download.DownloadState
import com.example.uplay.download.HistoryStore
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.SearchResultBundle
import com.example.uplay.extractor.YoutubeLinks
import com.example.uplay.extractor.VideoItem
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
            onPlayVideoClick = { item -> onPlayVideo(item) },
            onAddToPlaylistClick = { item -> onAddToPlaylist(item) },
            playingUrlProvider = { PlaybackStateHolder.state.value.videoUrl },
            isActivelyPlayingProvider = { val s = PlaybackStateHolder.state.value; s.isPlaying || s.isLoading }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter

        binding.recycler.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val visibleItemCount = layoutManager.childCount
                val totalItemCount = layoutManager.itemCount
                val firstVisibleItemPosition = layoutManager.findFirstVisibleItemPosition()
                if (firstVisibleItemPosition >= 0 && visibleItemCount > 0 && nextPage != null && !loading) {
                    val lastVisibleItemPosition = firstVisibleItemPosition + visibleItemCount - 1
                    // Infinite scroll: prefetch the next page shortly before the list ends.
                    if (lastVisibleItemPosition >= totalItemCount - 3) loadMore()
                }
            }
        })

        lifecycleScope.launch {
            PlaybackStateHolder.state.collect { st ->
                when {
                    st.error != null -> {
                        Toast.makeText(this@MainActivity, st.error, Toast.LENGTH_LONG).show()
                    }
                    st.isPlaying -> { /* judul ada di player panel bawah */ }
                }
                adapter.refreshPlayingIcons()
                binding.playerPanel.bind(st)
            }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.progress.collect { p -> binding.playerPanel.bindProgress(p) }
        }

        binding.etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { submitSearch(); true } else false
        }

        binding.btnLoadMore.visibility = View.GONE
        binding.swipeRefresh.setOnRefreshListener {
            if (currentQuery.isNotBlank()) doSearch() else {
                restoreOrLoadHome(isPullToRefresh = true)
            }
        }
        binding.btnHeaderHome.setOnClickListener {
            binding.etQuery.setText("")
            currentQuery = ""
            items.clear()
            adapter.notifyDataSetChanged()
            restoreOrLoadHome(isPullToRefresh = false)
        }
        binding.btnDownloads.setOnClickListener { showDownloadHistory() } // opens Daftar Convert
        binding.btnPlaylist.setOnClickListener {
            startActivity(Intent(this, PlaylistActivity::class.java))
            overridePendingTransition(0, 0)
        }
        binding.btnSettingsQuick.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
            overridePendingTransition(0, 0)
        }
        setupSuggestions()

        restoreOrLoadHome(isPullToRefresh = false)
        resumeIncompleteDownloads()
        binding.root.post { showLastCrashIfAny() }

        findViewById<View>(R.id.contentContainer).startAnimation(
            AnimationUtils.loadAnimation(this, R.anim.slide_in_bottom)
        )

        handleViewIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "External File"
        val entry = PlaylistEntry(
            videoUrl = uri.toString(),
            title = displayName,
            uploader = "External File",
            localUri = uri.toString()
        )
        AudioStreamPlayerFacade.playNow(this, entry)
    }

    private fun queryDisplayName(uri: android.net.Uri): String? {
        val cursor1 = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
        if (cursor1 != null && cursor1.moveToFirst()) {
            val name = cursor1.getString(0)
            cursor1.close()
            return name
        }
        if (cursor1 != null) cursor1.close()
        val cursor2 = contentResolver.query(uri, arrayOf(android.provider.MediaStore.Audio.Media.DISPLAY_NAME), null, null, null)
        if (cursor2 != null && cursor2.moveToFirst()) {
            val name = cursor2.getString(0)
            cursor2.close()
            return name
        }
        if (cursor2 != null) cursor2.close()
        return uri.pathSegments.lastOrNull()
    }

    private fun showLastCrashIfAny() {
        val text = CrashLogger.consumeLastReport() ?: return
        if (text.isBlank()) return
        val preview = text.lineSequence().take(8).joinToString("\n").take(700)
        AlertDialog.Builder(this)
            .setTitle("Error terakhir")
            .setMessage(preview)
            .setPositiveButton("Bagikan") { _, _ -> shareCrash(text) }
            .setNeutralButton("Salin") { _, _ -> copyCrash(text) }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun shareCrash(text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Uplay crash report")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(send, "Bagikan laporan error")) }
    }

    private fun copyCrash(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Uplay crash", text))
        Toast.makeText(this, "Laporan error disalin", Toast.LENGTH_SHORT).show()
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
        historyDropdownHandler.removeCallbacksAndMessages(null)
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
    }

    private fun onPlayVideo(item: VideoItem) {
        // Video plays from search results should land in the main playlist too,
        // exactly like the audio path does.
        PlaylistStore.addOrReplace(
            this,
            PlaylistEntry(videoUrl = item.url, title = item.name, uploader = item.uploaderName)
        )
        AudioStreamPlayerFacade.yieldToVideo(this)
        startActivity(Intent(this, VideoPlayerActivity::class.java).apply {
            putExtra(VideoPlayerActivity.EXTRA_PAGE_URL, item.url)
            putExtra(VideoPlayerActivity.EXTRA_TITLE, item.name)
            putExtra(VideoPlayerActivity.EXTRA_AUTOPLAY, true)
        })
    }

    private fun onAddToPlaylist(item: VideoItem) {
        val entry = PlaylistEntry(videoUrl = item.url, title = item.name, uploader = item.uploaderName)
        val playlists = PlaylistStore.playlists(this)
        val labels = playlists.map { p -> "${p.name} (${p.entries.size})" }.toMutableList()
        labels.add("+ Playlist baru")
        AlertDialog.Builder(this)
            .setTitle("Tambah ke playlist")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == labels.lastIndex) {
                    promptCreatePlaylistAndAdd(entry)
                } else {
                    val target = playlists.getOrNull(which) ?: return@setItems
                    resolveAudioPointer(entry) { enriched ->
                        val idx = PlaylistStore.addToPlaylist(this, target.id, enriched)
                        downloadIntoFolderIfLinked(target.id, enriched)
                    val pos = if (idx >= 0) idx + 1 else target.entries.size + 1
                    Toast.makeText(this, "Ditambah ke ${target.name} (#$pos)", Toast.LENGTH_SHORT).show()
                    // Land on the playlist just added to (the screen otherwise reopens on
                    // the last active one, which looks like the item never arrived).
                    startActivity(
                        Intent(this, PlaylistActivity::class.java)
                            .putExtra(PlaylistActivity.EXTRA_PLAYLIST_ID, target.id)
                    )
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Point the entry at its audio, not its video: resolve the page once and keep the
    // audio stream (language/format) on the entry. Audio-only uploads fall back to the
    // plain entry; video-only uploads (no audio track anywhere) stay video pointers.
    // Same resolve the play path uses: stores the chosen audio pointer on the entry in
    // every playlist that contains this video (updateStreamUrl), so the target playlist
    // gets the audio exactly like MAIN does after a normal play. Runs in the background:
    // adding itself must stay instant.
    private fun resolveAudioPointer(entry: PlaylistEntry, onReady: (PlaylistEntry) -> Unit) {
        onReady(entry)
        if (NetworkPolicy.canUseNetwork(this)) {
            AudioPrefetcher.scope.launch {
                runCatching { AudioPrefetcher.resolveUrlForStreaming(applicationContext, entry) }
            }
        }
    }

    private fun downloadIntoFolderIfLinked(playlistId: String, entry: PlaylistEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val path = runCatching {
                downloadAudioIntoPlaylistFolder(this@MainActivity, playlistId, entry)
            }.getOrNull() ?: return@launch
            PlaylistStore.updateLocalPath(this@MainActivity, entry.videoUrl, path)
        }
    }

    private fun promptCreatePlaylistAndAdd(entry: PlaylistEntry) {
        val input = android.widget.EditText(this)
        input.hint = "Nama playlist"
        AlertDialog.Builder(this)
            .setTitle("Playlist baru")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    Toast.makeText(this, "Nama playlist kosong", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val created = PlaylistStore.createPlaylist(this, name)
                resolveAudioPointer(entry) { enriched ->
                    PlaylistStore.addToPlaylist(this, created.id, enriched)
                    downloadIntoFolderIfLinked(created.id, enriched)
                    Toast.makeText(this, "Ditambah ke ${created.name}", Toast.LENGTH_SHORT).show()
                    startActivity(
                        Intent(this, PlaylistActivity::class.java)
                            .putExtra(PlaylistActivity.EXTRA_PLAYLIST_ID, created.id)
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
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
        // Empty query (e.g. keyword cleared, then scrolling/refreshing) must not hit
        // the network or spin forever: keep whatever results are already on screen.
        if (currentQuery.isBlank()) return
        if (!NetworkPolicy.canUseNetwork(this)) {
            Toast.makeText(this, NetworkPolicy.BLOCKED_MESSAGE, Toast.LENGTH_LONG).show()
            return
        }
        loading = true
        showLoading(true)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val watchUrl = if (reset) YoutubeLinks.watchUrl(currentQuery) else null
                    if (watchUrl != null) {
                        // A pasted video link is a lookup, not a keyword search: show that one video.
                        SearchResultBundle(listOf(Extractor.resolveVideo(watchUrl)), null, null)
                    } else {
                        Extractor.search(currentQuery, if (reset) null else nextPage)
                    }
                }
                if (reset) items.clear()
                val start = items.size
                items.addAll(result.items)
                nextPage = result.nextPage
                adapter.notifyItemRangeInserted(start, result.items.size)
                binding.btnLoadMore.visibility = View.GONE
                binding.emptyState.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                result.correctedSearch?.let {
                    Toast.makeText(this@MainActivity, "Saran: $it", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this@MainActivity, "Gagal: ${e.message}", Toast.LENGTH_LONG).show()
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

    private fun restoreOrLoadHome(isPullToRefresh: Boolean) {
        val cached = HomeResultsStore.get(this.env)
        if (HomeResultsPolicy.shouldFetchHome(
                cachedCount = cached.size,
                visibleCount = items.size,
                pullToRefresh = isPullToRefresh
            )) {
            loadHomeSuggestions()
        } else if (items.isEmpty() && cached.isNotEmpty()) {
            items.addAll(cached)
            adapter.notifyDataSetChanged()
            binding.btnLoadMore.visibility = View.GONE
            binding.emptyState.text = ""
            binding.emptyState.visibility = View.GONE
        }
    }

    private fun loadHomeSuggestions() {
        if (loading) return
        if (!NetworkPolicy.canUseNetwork(this)) return
        loading = true
        showLoading(true)
        lifecycleScope.launch {
            try {
                val suggestionItems = withContext(Dispatchers.IO) {
                    val queueEntries = PlaylistStore.queueEntries(this@MainActivity)
                    val recentEntryUrl = queueEntries.lastOrNull()?.videoUrl?.takeIf { it.startsWith("http") }
                    val recentDownloadUrl = HistoryStore.getDownloads(this@MainActivity).firstOrNull()?.videoPageUrl?.takeIf { it.startsWith("http") }
                    val recentUrl = recentEntryUrl ?: recentDownloadUrl

                    var rawItems: List<VideoItem> = emptyList()

                    // 1. Try YouTube official related / suggested videos from last played/downloaded video URL
                    if (recentUrl != null) {
                        rawItems = runCatching { Extractor.getRelatedVideos(recentUrl) }.getOrDefault(emptyList())
                    }

                    // 2. If no related videos, try search history
                    if (rawItems.isEmpty()) {
                        val searchHistory = HistoryStore.getSearchHistory(this@MainActivity)
                        val query = searchHistory.firstOrNull() ?: "Trending music mix"
                        val searchRes = runCatching { Extractor.search(query, null) }.getOrNull()
                        if (searchRes != null) {
                            rawItems = searchRes.items
                        }
                    }

                    if (rawItems.isNotEmpty()) {
                        val existingUrls = (queueEntries.map { it.videoUrl } +
                                HistoryStore.getDownloads(this@MainActivity).map { it.videoPageUrl }).toSet()

                        val freshItems = rawItems.filter { it.url !in existingUrls }
                        if (freshItems.isNotEmpty()) freshItems else rawItems
                    } else {
                        emptyList()
                    }
                }

                if (suggestionItems.isNotEmpty()) {
                    items.clear()
                    items.addAll(suggestionItems)
                    adapter.notifyDataSetChanged()
                    HomeResultsStore.save(this@MainActivity.env, suggestionItems)
                }
                binding.btnLoadMore.visibility = View.GONE
                binding.emptyState.text = ""
                binding.emptyState.visibility = View.GONE
            } catch (e: Exception) {
                e.printStackTrace()
                binding.emptyState.text = ""
                binding.emptyState.visibility = View.GONE
            } finally {
                loading = false
                showLoading(false)
            }
        }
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
            currentQuery = ""
            items.clear()
            adapter.notifyDataSetChanged()
            loadHomeSuggestions()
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
        overridePendingTransition(0, 0)
    }


    private fun resumeIncompleteDownloads() {
        val tasks = HistoryStore.getDownloads(this)
        tasks.filter { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED || it.state == DownloadState.CONVERTING }
            .filter { !DownloadService.isRunning(it.id) }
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

    override fun onResume() {
        super.onResume()
        if (currentQuery.isBlank() && items.isEmpty()) {
            restoreOrLoadHome(isPullToRefresh = false)
        }
        // Many OEM "island" taps simply relaunch the app with the launcher intent, which
        // lands on this screen while the video is still alive below/behind the task.
        // Send the user back to the live video (singleTop + CLEAR_TOP reuses the instance,
        // so position/volume/orientation stay exactly as they were).
        if (!isFinishing && !isDestroyed && VideoPlaybackRegistry.hasLiveVideo()) {
            startActivity(
                android.content.Intent(this, VideoPlayerActivity::class.java).apply {
                    addFlags(
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                }
            )
        }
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
