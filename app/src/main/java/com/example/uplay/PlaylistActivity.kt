package com.example.uplay

import android.app.Activity
import android.util.Log
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.view.animation.AnimationUtils
import com.example.uplay.databinding.ActivityPlaylistBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlaylistActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PLAYLIST_ID = "playlist_id"
        private const val REQ_IMPORT_FOLDER = 4101
        private val VIDEO_SUFFIXES = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp")
    }

    private lateinit var binding: ActivityPlaylistBinding
    private lateinit var adapter: PlaylistAdapter
    private lateinit var searchAdapter: PlaylistSearchAdapter
    private var draggingPlaylistItem = false
    private var searchActive = false
    private var selectedPlaylistId: String = PlaylistStore.MAIN_ID
    private var suppressSpinner = false
    private var importFolderLauncher: ActivityResultLauncher<Intent>? = null
    private var createPlaylistFromFolderLauncher: ActivityResultLauncher<Intent>? = null
    private var importFilesLauncher: ActivityResultLauncher<Intent>? = null
    private var importDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(EXTRA_PLAYLIST_ID)?.takeIf { it.isNotBlank() }?.let { selectedPlaylistId = it }
            ?: run { selectedPlaylistId = PlaylistStore.activePlaylistId(this) }
        importFolderLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val treeUri = result.data?.data ?: return@registerForActivityResult
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                startFolderImport(treeUri, createPlaylists = false)
            }
        }
        createPlaylistFromFolderLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val treeUri = result.data?.data ?: return@registerForActivityResult
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                startFolderImport(treeUri, createPlaylists = true)
            }
        }
        importFilesLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val uris = collectPickedUris(result.data)
                uris.forEach { uri ->
                    runCatching {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }
                if (uris.isNotEmpty()) {
                    showFilesDestinationChooser(uris)
                } else {
                    Toast.makeText(this, "Tidak ada file terpilih", Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding = ActivityPlaylistBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)
        binding.btnHeaderHome.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
            overridePendingTransition(0, 0)
            finish()
        }
        binding.btnHeaderPlaylist.setOnClickListener {
            selectedPlaylistId = PlaylistStore.MAIN_ID
            PlaylistStore.setActivePlaylistId(this, PlaylistStore.MAIN_ID)
            render()
        }
        binding.btnHeaderConvert.setOnClickListener {
            startActivity(Intent(this, DownloadHistoryActivity::class.java))
            overridePendingTransition(0, 0)
        }
        binding.btnHeaderSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
            overridePendingTransition(0, 0)
        }

        PlaylistStore.load(this)

        adapter = PlaylistAdapter(
            binding.recycler,
            onPlayClick = { position -> onPlayPauseAt(position) },
            onRemoveClick = { position -> removeAt(position) },
            onAddToOtherClick = { position -> addItemToOtherPlaylist(position) },
            onDownloadClick = { position -> showDownloadSheet(position) },
            onVideoClick = { position -> openVideoAt(position) },
            canPlayVideo = { entry -> canPlayVideoEntry(entry) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter

        ItemTouchHelper(PlaylistItemTouchHelper()).attachToRecyclerView(binding.recycler)

        searchAdapter = PlaylistSearchAdapter { hit -> onSearchHit(hit) }
        binding.searchResults.layoutManager = LinearLayoutManager(this)
        binding.searchResults.adapter = searchAdapter
        binding.etPlaylistSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderSearch()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnClearPlaylistSearch.setOnClickListener {
            binding.etPlaylistSearch.text?.clear()
        }
        binding.etPlaylistSearch.setOnClickListener {
            if (!searchActive && !binding.etPlaylistSearch.text.isNullOrBlank()) renderSearch()
        }

            lifecycleScope.launch {
            PlaylistStore.playlistsFlow.collect {
                if (interactionBusy()) {
                    pendingStoreRefresh = true
                } else {
                    render()
                }
            }
        }
        lifecycleScope.launch {
            PlaylistStore.currentIndexFlow.collect { idx -> adapter.setCurrentIndex(idx) }
        }
        lifecycleScope.launch {
            AudioPrefetcher.progress.collect { map -> adapter.setProgress(map) }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.state.collect { st ->
                if (interactionBusy()) {
                    pendingPlayback = st
                } else {
                    pendingPlayback = null
                    binding.playerPanel.bind(st)
                    adapter.setPlaybackState(st)
                    maybeScrollToPlaying(st)
                }
            }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.progress.collect { p -> binding.playerPanel.bindProgress(p) }
        }

        binding.recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) flushPendingWork()
            }
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {}
        })

        binding.btnPlayAll.setOnClickListener { togglePlayAll() }
        binding.btnClearAll.setOnClickListener { confirmClearAll() }
        binding.btnNewPlaylist.setOnClickListener { promptNewPlaylist() }
        binding.btnImportPlaylist.setOnClickListener { launchImportFolder() }
        binding.btnRenamePlaylist.setOnClickListener { promptRenamePlaylist() }
        binding.btnDeletePlaylist.setOnClickListener { confirmDeletePlaylist() }

        render()

        binding.contentContainer.startAnimation(
            AnimationUtils.loadAnimation(this, R.anim.slide_in_bottom)
        )
    }

    private var pendingPlayback: PlaybackUiState? = null
    private var pendingStoreRefresh = false
    private var lastAutoScrolledUrl: String? = null

    private fun interactionBusy(): Boolean =
        draggingPlaylistItem ||
            (binding.recycler.layoutManager?.isSmoothScrolling == true) ||
            (binding.recycler.itemAnimator?.isRunning == true)

    private fun maybeScrollToPlaying(st: PlaybackUiState) {
        val url = st.videoUrl ?: return
        if (url == lastAutoScrolledUrl) return
        if (searchActive) return
        var playlist = currentPlaylist()
        var idx = playlist.entries.indexOfFirst { it.videoUrl == url }
        if (idx < 0 && PlaylistStore.isPlayAllActive()) {
            val target = PlaylistStore.playlists(this).firstOrNull { pl ->
                pl.entries.any { it.videoUrl == url }
            } ?: return
            selectedPlaylistId = target.id
            render()
            playlist = currentPlaylist()
            idx = playlist.entries.indexOfFirst { it.videoUrl == url }
            if (idx < 0) return
        } else if (idx < 0) {
            return
        }
        lastAutoScrolledUrl = url
        val lm = binding.recycler.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstCompletelyVisibleItemPosition()
        val last = lm.findLastCompletelyVisibleItemPosition()
        if (first >= 0 && last >= 0 && idx in first..last) return
        binding.recycler.post {
            (binding.recycler.layoutManager as? LinearLayoutManager)
                ?.scrollToPositionWithOffset(idx, (binding.recycler.height / 3).coerceAtLeast(0))
        }
    }

    private fun flushPendingPlayback() {
        val st = pendingPlayback ?: return
        pendingPlayback = null
        binding.playerPanel.bind(st)
        adapter.setPlaybackState(st)
    }

    private fun flushPendingWork() {
        flushPendingPlayback()
        adapter.flushDeferredSubmit()
        if (pendingStoreRefresh) {
            pendingStoreRefresh = false
            render()
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { LocalFileSyncObserver.syncNow(this@PlaylistActivity) }
                .getOrDefault(0)
        }
    }

    override fun onResume() {
        super.onResume()
        PlaylistStore.load(this)
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            val changed = runCatching { LocalFileSyncObserver.syncNow(this@PlaylistActivity) }
                .getOrDefault(0)
            if (changed > 0) withContext(Dispatchers.Main) { render() }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT_FOLDER || resultCode != Activity.RESULT_OK) return
        val treeUri = data?.data ?: return
        startFolderImport(treeUri, createPlaylists = true)
    }

    override fun onDestroy() {
        importDialog?.dismiss()
        importDialog = null
        super.onDestroy()
    }

    private fun startFolderImport(treeUri: Uri, createPlaylists: Boolean) {
        val targetPlaylist = selectedPlaylistId
        if (!createPlaylists && targetPlaylist.isBlank()) {
            Toast.makeText(this, "Pilih playlist tujuan dulu", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val label = TextView(this).apply {
            text = if (createPlaylists) "Menyiapkan import…" else "Menambahkan file…"
            setPadding(0, 0, 0, 24)
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 48, 64, 8)
            addView(label)
            addView(bar)
        }
        importDialog?.dismiss()
        importDialog = AlertDialog.Builder(this)
            .setTitle(if (createPlaylists) "Import folder" else "Tambah ke playlist")
            .setView(box)
            .setCancelable(false)
            .show()
        lifecycleScope.launch(Dispatchers.IO) {
            val count = try {
                if (createPlaylists) {
                    LocalFolderImporter.importTree(this@PlaylistActivity, treeUri) { done, total ->
                        runOnUiThread {
                            if (total > 0) {
                                bar.isIndeterminate = false
                                bar.max = total
                                bar.progress = done
                                label.text = "Menyiapkan playlist $done dari $total…"
                            } else if (done > 0) {
                                label.text = "Memindai folder $done…"
                            }
                        }
                    }
                } else {
                    LocalFolderImporter.importMediaInto(this@PlaylistActivity, treeUri, targetPlaylist)
                }
            } catch (e: Exception) {
                Log.e("PlaylistActivity", "Import failed", e)
                0
            }
            withContext(Dispatchers.Main) {
                importDialog?.dismiss()
                importDialog = null
                if (count > 0) {
                    Toast.makeText(
                        this@PlaylistActivity,
                        if (createPlaylists) "Playlist baru dibuat: $count file" else "Ditambah ke playlist aktif: $count file",
                        Toast.LENGTH_SHORT
                    ).show()
                    render()
                } else {
                    Toast.makeText(this@PlaylistActivity, "Tidak ada file audio/video baru ditemukan", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchImportFolder() {
        val targetPlaylist = selectedPlaylistId
        if (targetPlaylist.isBlank()) {
            Toast.makeText(this, "Pilih playlist tujuan dulu", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Import")
            .setItems(arrayOf("Buat playlist baru (folder)", "Tambah ke playlist aktif (folder)", "Pilih multiple files")) { _, which ->
                if (which == 2) {
                    launchMultiFiles()
                    return@setItems
                }
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    )
                }
                if (which == 0) {
                    createPlaylistFromFolderLauncher?.launch(intent)
                } else {
                    importFolderLauncher?.launch(intent)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun launchMultiFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        importFilesLauncher?.launch(intent)
    }

    private fun collectPickedUris(data: Intent?): List<Uri> {
        if (data == null) return emptyList()
        val out = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { out.add(it) }
            }
        }
        if (out.isEmpty()) {
            data.data?.let { out.add(it) }
        }
        return out
    }

    private fun showFilesDestinationChooser(uris: List<Uri>) {
        AlertDialog.Builder(this)
            .setTitle("Import ${uris.size} file")
            .setItems(arrayOf("Buat playlist baru", "Tambah ke playlist aktif")) { _, which ->
                if (which == 0) {
                    showNewPlaylistNameDialog { name ->
                        startFilesImport(uris, createNewPlaylist = true, newName = name)
                    }
                } else {
                    startFilesImport(uris, createNewPlaylist = false, newName = null)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showNewPlaylistNameDialog(onConfirm: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = "Nama playlist baru"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Buat playlist baru")
            .setView(input)
            .setPositiveButton("Buat") { _, _ ->
                onConfirm(input.text?.toString()?.trim().orEmpty())
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun startFilesImport(uris: List<Uri>, createNewPlaylist: Boolean, newName: String?) {
        if (uris.isEmpty()) {
            Toast.makeText(this, "Tidak ada file terpilih", Toast.LENGTH_SHORT).show()
            return
        }
        // Take persistable permissions so entries remain readable after reboot.
        uris.forEach { uri ->
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val targetPlaylist = selectedPlaylistId
        if (!createNewPlaylist && targetPlaylist.isBlank()) {
            Toast.makeText(this, "Pilih playlist tujuan dulu", Toast.LENGTH_SHORT).show()
            return
        }
        val label = TextView(this).apply {
            text = "Menambahkan ${uris.size} file…"
            setPadding(0, 0, 0, 24)
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 48, 64, 8)
            addView(label)
            addView(bar)
        }
        importDialog?.dismiss()
        importDialog = AlertDialog.Builder(this)
            .setTitle("Import file")
            .setView(box)
            .setCancelable(false)
            .show()
        lifecycleScope.launch(Dispatchers.IO) {
            val count = try {
                if (createNewPlaylist) {
                    LocalFolderImporter.importFilesAsNewPlaylist(this@PlaylistActivity, uris, newName.orEmpty())
                } else {
                    LocalFolderImporter.importFilesInto(this@PlaylistActivity, uris, targetPlaylist)
                }
            } catch (e: Exception) {
                Log.e("PlaylistActivity", "Import files failed", e)
                0
            }
            withContext(Dispatchers.Main) {
                importDialog?.dismiss()
                importDialog = null
                if (count > 0) {
                    Toast.makeText(
                        this@PlaylistActivity,
                        if (createNewPlaylist) "Playlist baru dibuat: $count file" else "Ditambah ke playlist aktif: $count file",
                        Toast.LENGTH_SHORT
                    ).show()
                    render()
                } else {
                    Toast.makeText(this@PlaylistActivity, "Tidak ada file audio/video baru ditemukan", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun currentPlaylist(): NamedPlaylist {
        val all = PlaylistStore.playlists(this)
        return all.firstOrNull { it.id == selectedPlaylistId } ?: all.firstOrNull { it.id == PlaylistStore.MAIN_ID }
            ?: NamedPlaylist(PlaylistStore.MAIN_ID, PlaylistStore.MAIN_DEFAULT_NAME, emptyList())
    }

    private var lastSpinnerSignature: String? = null

    private fun render() {
        val playlists = PlaylistStore.playlists(this)
        if (playlists.none { it.id == selectedPlaylistId }) selectedPlaylistId = PlaylistStore.MAIN_ID

        val sorted = playlists.sortedBy { it.name.lowercase(java.util.Locale.getDefault()) }
        val names = sorted.map { it.name }
        val selIndex = sorted.indexOfFirst { it.id == selectedPlaylistId }.coerceAtLeast(0)
        val signature = names.joinToString("|") + "#" + sorted.getOrNull(selIndex)?.id
        if (signature != lastSpinnerSignature) {
            lastSpinnerSignature = signature
            val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
            spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            suppressSpinner = true
            binding.spinnerPlaylists.adapter = spinnerAdapter
            binding.spinnerPlaylists.setSelection(selIndex, false)
            binding.spinnerPlaylists.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (suppressSpinner) {
                        suppressSpinner = false
                        return
                    }
                    val chosen = sorted.getOrNull(position) ?: return
                    selectedPlaylistId = chosen.id
                    PlaylistStore.setActivePlaylistId(this@PlaylistActivity, chosen.id)
                    renderPlaylist()
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
            suppressSpinner = false
        } else if (binding.spinnerPlaylists.selectedItemPosition != selIndex) {
            suppressSpinner = true
            binding.spinnerPlaylists.setSelection(selIndex, false)
            suppressSpinner = false
        }

        binding.btnDeletePlaylist.visibility = View.VISIBLE
        binding.btnRenamePlaylist.contentDescription = if (selectedPlaylistId == PlaylistStore.MAIN_ID) "Rename / simpan sebagai playlist baru" else "Rename playlist"
        renderPlaylist()
        // A store change mid-search must refresh the hit list, not drop the overlay.
        if (searchActive) renderSearch()
    }

    /**
     * Playlist-screen search (#142): one field, results are playlists and media from
     * every playlist. Keeps the typed keyword (#143) — it is only cleared by the user.
     */
    private fun renderSearch() {
        val query = binding.etPlaylistSearch.text?.toString().orEmpty()
        binding.btnClearPlaylistSearch.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        if (query.isBlank()) {
            if (searchActive) {
                searchActive = false
                showSearchUi(false)
                renderPlaylist()
            }
            return
        }
        searchActive = true
        val hits = searchPlaylists(PlaylistStore.playlists(this), query)
        searchAdapter.submit(hits)
        showSearchUi(true)
        binding.searchResults.visibility = if (hits.isEmpty()) View.GONE else View.VISIBLE
        binding.searchEmpty.visibility = if (hits.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showSearchUi(active: Boolean) {
        binding.rowPlaylistControls.visibility = if (active) View.GONE else View.VISIBLE
        binding.rowPlaylistActions.visibility = if (active) View.GONE else View.VISIBLE
        binding.searchResults.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            binding.recycler.visibility = View.GONE
            binding.emptyState.visibility = View.GONE
        } else {
            binding.searchEmpty.visibility = View.GONE
        }
    }

    private fun onSearchHit(hit: PlaylistSearchHit) {
        selectedPlaylistId = hit.playlistId
        PlaylistStore.setActivePlaylistId(this, hit.playlistId)
        searchActive = false
        showSearchUi(false)
        render()
        if (hit.kind != PlaylistSearchHit.Kind.MEDIA) return
        val entry = hit.entry ?: return
        val index = hit.entryIndex
        if (index !in currentPlaylist().entries.indices) return
        binding.recycler.post {
            (binding.recycler.layoutManager as? LinearLayoutManager)
                ?.scrollToPositionWithOffset(index, 12)
        }
        if (isVideoEntry(entry)) {
            openVideo(entry)
        } else {
            AudioStreamPlayerFacade.playFromPlaylist(this, hit.playlistId, index)
        }
    }

    private fun renderPlaylist() {
        val playlist = currentPlaylist()
        val isMain = playlist.id == PlaylistStore.MAIN_ID
        val currentIdx = playlist.currentIndex
        adapter.submit(playlist.entries, currentIdx, isMain)
        val empty = playlist.entries.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.recycler.visibility = if (empty) View.GONE else View.VISIBLE
        binding.btnClearAll.visibility = if (empty) View.GONE else View.VISIBLE
        val hasAny = PlaylistStore.playlists(this).any { it.entries.isNotEmpty() }
        binding.btnPlayAll.visibility = if (hasAny) View.VISIBLE else View.GONE
        updatePlayAllButtonIcon()
        binding.tvCount.text = if (empty) "" else "${playlist.entries.size} lagu"
    }

    private fun togglePlayAll() {
        if (PlaylistStore.isPlayAllActive()) {
            exitPlayAllToggle()
        } else {
            enterPlayAllToggle()
        }
    }

    private fun enterPlayAllToggle() {
        val start = PlaylistStore.startPlayAll(this)
        if (start < 0) {
            Toast.makeText(this, "Semua playlist kosong", Toast.LENGTH_SHORT).show()
            return
        }
        AudioStreamPlayerFacade.playIndex(this, start)
        Toast.makeText(this, "Memutar semua playlist", Toast.LENGTH_SHORT).show()
        updatePlayAllButtonIcon()
    }

    private fun exitPlayAllToggle() {
        PlaylistStore.exitPlayAll()
        val playlist = currentPlaylist()
        if (playlist.entries.isEmpty()) {
            AudioStreamPlayerFacade.stop(this)
        } else {
            val idx = if (playlist.id == PlaylistStore.MAIN_ID) {
                PlaylistStore.currentIndex(this).takeIf { it >= 0 } ?: 0
            } else {
                playlist.currentIndex.takeIf { it in playlist.entries.indices } ?: 0
            }
            AudioStreamPlayerFacade.playFromPlaylist(this, playlist.id, idx)
        }
        Toast.makeText(this, "Memutar playlist aktif", Toast.LENGTH_SHORT).show()
        updatePlayAllButtonIcon()
    }

    private fun updatePlayAllButtonIcon() {
        val active = PlaylistStore.isPlayAllActive()
        binding.btnPlayAll.setImageResource(if (active) R.drawable.ic_play_all else R.drawable.ic_play)
        binding.btnPlayAll.contentDescription =
            if (active) "Putar semua playlist" else "Putar playlist aktif"
    }

    private fun removeAt(position: Int) {
        val playlist = currentPlaylist()
        val entry = playlist.entries.getOrNull(position) ?: return
        if (playlist.id == PlaylistStore.MAIN_ID) {
            val playing = PlaybackStateHolder.state.value.videoUrl == entry.videoUrl
            AudioPrefetcher.cancel(entry.videoUrl)
            if (playing) AudioStreamPlayerFacade.stop(this)
            AudioCache.delete(this, entry)
            PlaylistStore.removeAt(this, position)
        } else {
            PlaylistStore.removeFromPlaylist(this, playlist.id, position)
        }
        render()
    }

    private fun confirmClearAll() {
        val playlist = currentPlaylist()
        if (playlist.entries.isEmpty()) return
        val title = if (playlist.id == PlaylistStore.MAIN_ID) "Hapus semua lagu?" else "Kosongkan playlist ini?"
        val msg = if (playlist.id == PlaylistStore.MAIN_ID) {
            "Seluruh lagu di playlist beserta file audio yang tersimpan akan dihapus."
        } else {
            "Semua item akan dihapus dari playlist \"${playlist.name}\"."
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("Hapus") { _, _ -> clearAll() }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun clearAll() {
        val playlist = currentPlaylist()
        if (playlist.id == PlaylistStore.MAIN_ID) {
            val entries = PlaylistStore.entries(this)
            AudioStreamPlayerFacade.stop(this)
            entries.forEach { entry ->
                AudioPrefetcher.cancel(entry.videoUrl)
                AudioCache.delete(this, entry)
            }
            PlaylistStore.clear(this)
        } else {
            val snapshot = playlist.entries.toList()
            snapshot.indices.reversed().forEach { idx -> PlaylistStore.removeFromPlaylist(this, playlist.id, idx) }
        }
        render()
    }

    private fun promptNewPlaylist() {
        val input = EditText(this)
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
                selectedPlaylistId = created.id
                render()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun promptRenamePlaylist() {
        val playlist = currentPlaylist()
        val input = EditText(this)
        input.hint = "Nama playlist"
        if (playlist.id != PlaylistStore.MAIN_ID) input.setText(playlist.name)
        val title = if (playlist.id == PlaylistStore.MAIN_ID) "Simpan Main sebagai playlist baru" else "Rename playlist"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    Toast.makeText(this, "Nama playlist kosong", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (playlist.id == PlaylistStore.MAIN_ID) {
                    val ok = PlaylistStore.renamePlaylist(this, PlaylistStore.MAIN_ID, name)
                    if (ok) {
                        Toast.makeText(this, "Main disimpan sebagai \"$name\"", Toast.LENGTH_SHORT).show()
                        selectedPlaylistId = PlaylistStore.MAIN_ID
                    }
                } else {
                    PlaylistStore.renamePlaylist(this, playlist.id, name)
                }
                render()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun confirmDeletePlaylist() {
        val playlist = currentPlaylist()
        AlertDialog.Builder(this)
            .setTitle("Hapus playlist?")
            .setMessage("Playlist \"${playlist.name}\" akan dihapus. File audio cache tetap ada.")
            .setPositiveButton("Hapus") { _, _ ->
                PlaylistStore.deletePlaylist(this, playlist.id)
                selectedPlaylistId = PlaylistStore.MAIN_ID
                render()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun addItemToOtherPlaylist(position: Int) {
        val playlist = currentPlaylist()
        val entry = playlist.entries.getOrNull(position) ?: return
        val targets = PlaylistStore.playlists(this).filter { it.id != playlist.id }
        val labels = targets.map { it.name }.toMutableList()
        labels.add("+ Playlist baru")
        AlertDialog.Builder(this)
            .setTitle("Tambah ke playlist")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == labels.lastIndex) {
                    promptCreateAndAdd(entry)
                } else {
                    val target = targets.getOrNull(which) ?: return@setItems
                    PlaylistStore.addToPlaylist(this@PlaylistActivity, target.id, entry)
                    downloadIntoFolderIfLinked(target.id, entry)
                    Toast.makeText(this@PlaylistActivity, "Ditambah ke ${target.name}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun downloadIntoFolderIfLinked(playlistId: String, entry: PlaylistEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val path = runCatching {
                downloadAudioIntoPlaylistFolder(this@PlaylistActivity, playlistId, entry)
            }.getOrNull() ?: return@launch
            PlaylistStore.updateLocalPath(this@PlaylistActivity, entry.videoUrl, path)
        }
    }

    private fun promptCreateAndAdd(entry: PlaylistEntry) {
        val input = EditText(this)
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
                PlaylistStore.addToPlaylist(this, created.id, entry)
                downloadIntoFolderIfLinked(created.id, entry)
                Toast.makeText(this, "Ditambah ke ${created.name}", Toast.LENGTH_SHORT).show()
                selectedPlaylistId = created.id
                render()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showDownloadSheet(position: Int) {
        val playlist = currentPlaylist()
        val entry = playlist.entries.getOrNull(position) ?: return
        openDownloadSheet(entry)
    }

    private fun openDownloadSheet(entry: PlaylistEntry) {
        val sheet = DownloadBottomSheet.newInstance(
            entry.videoUrl,
            entry.title.ifBlank { entry.videoUrl },
            entry.uploader,
            ""
        )
        sheet.show(supportFragmentManager, "download_sheet")
    }

    private fun onPlayPauseAt(position: Int) {
        val playlist = currentPlaylist()
        val entry = playlist.entries.getOrNull(position) ?: return
        if (isVideoEntry(entry)) {
            openVideo(entry)
            return
        }
        val st = PlaybackStateHolder.state.value
        when (rowTapAction(rowPlaybackFor(entry.videoUrl, st))) {
            RowTapAction.PAUSE_CURRENT -> AudioStreamPlayerFacade.toggleCurrent(this)
            RowTapAction.RESUME_CURRENT -> AudioStreamPlayerFacade.resume(this)
            RowTapAction.RESTART_TRACK -> AudioStreamPlayerFacade.playFromPlaylist(this, playlist.id, position)
        }
    }

    private fun canPlayVideoEntry(entry: PlaylistEntry): Boolean =
        entry.videoUrl.startsWith("http") || isVideoEntry(entry)

    private fun openVideoAt(position: Int) {
        val entry = currentPlaylist().entries.getOrNull(position) ?: return
        openVideo(entry)
    }

    private fun isVideoEntry(entry: PlaylistEntry): Boolean {
        val mime = entry.localUri?.takeIf { it.isNotBlank() }
            ?.let { runCatching { contentResolver.getType(Uri.parse(it)) }.getOrNull() }
        if (mime != null) return mime.startsWith("video/")
        if (entry.streamUrl != null) return false
        val suffix = entry.localPath?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return suffix in VIDEO_SUFFIXES
    }

    private fun openVideo(entry: PlaylistEntry) {
        AudioStreamPlayerFacade.yieldToVideo(this)
        val intent = Intent(this, VideoPlayerActivity::class.java).apply {
            putExtra(VideoPlayerActivity.EXTRA_TITLE, entry.title)
            putExtra(VideoPlayerActivity.EXTRA_AUTOPLAY, true)
            // Always carry the page URL so the player can fall back to streaming when the
            // local copy turns out to be unreadable (scoped storage / deleted file).
            if (entry.videoUrl.isNotBlank()) putExtra(VideoPlayerActivity.EXTRA_PAGE_URL, entry.videoUrl)
            // Only hand over a genuinely playable video. After audio playback the entry may
            // carry an audio-only cache path (.m4a/.webm audio) or a content URI for it —
            // sending that to the video player produced an audio-only/black "video".
            val videoSuffixes = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi")
            val localUri = entry.localUri?.takeIf { it.isNotBlank() }?.takeIf { uri ->
                val mime = runCatching { contentResolver.getType(Uri.parse(uri)) }.getOrNull()
                mime?.startsWith("video/") == true ||
                    uri.substringAfterLast('.', "").lowercase() in videoSuffixes
            }
            val localPath = entry.localPath?.takeIf { it.isNotBlank() }
                ?.takeIf { it.substringAfterLast('.', "").lowercase() in videoSuffixes }
                ?.takeIf { java.io.File(it).let { f -> f.exists() && f.canRead() } }
            when {
                localUri != null -> putExtra(VideoPlayerActivity.EXTRA_LOCAL_URI, localUri)
                localPath != null -> putExtra(
                    VideoPlayerActivity.EXTRA_LOCAL_URI,
                    Uri.fromFile(java.io.File(localPath)).toString()
                )
            }
            if (localUri == null && localPath == null && entry.videoUrl.isBlank()) return@apply
        }
        startActivity(intent)
    }

    inner class PlaylistItemTouchHelper : ItemTouchHelper.Callback() {
        override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            val dragFlags = ItemTouchHelper.UP or ItemTouchHelper.DOWN
            // Swipe-left only: the red delete affordance appears under the row.
            val swipeFlags = ItemTouchHelper.START
            return makeMovementFlags(dragFlags, swipeFlags)
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            PlaylistStore.moveInPlaylist(this@PlaylistActivity, selectedPlaylistId, from, to)
            adapter.moveItem(from, to)
            return true
        }

        override fun onChildDraw(
            c: android.graphics.Canvas,
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            dX: Float,
            dY: Float,
            actionState: Int,
            isCurrentlyActive: Boolean
        ) {
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            if (actionState != ItemTouchHelper.ACTION_STATE_SWIPE || dX >= 0f) return
            val item = viewHolder.itemView
            val bg = android.graphics.Paint().apply { color = 0xFFB3261E.toInt() }
            c.drawRect(
                item.right + dX, item.top.toFloat(), item.right.toFloat(), item.bottom.toFloat(), bg
            )
            val icon = androidx.core.content.ContextCompat.getDrawable(
                item.context, android.R.drawable.ic_menu_delete
            ) ?: return
            val margin = (item.height - icon.intrinsicHeight) / 2
            val iconRight = item.right - margin
            val iconLeft = iconRight - icon.intrinsicWidth
            icon.setBounds(
                iconLeft, item.top + margin,
                iconRight, item.bottom - margin
            )
            androidx.core.graphics.drawable.DrawableCompat.setTintList(
                icon, android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
            )
            icon.draw(c)
        }

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                draggingPlaylistItem = true
            } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE && draggingPlaylistItem) {
                draggingPlaylistItem = false
                render()
                flushPendingWork()
            }
            super.onSelectedChanged(viewHolder, actionState)
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            val pos = viewHolder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) {
                adapter.notifyDataSetChanged()
                return
            }
            removeAt(pos)
        }

        override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = 0.35f

        override fun getSwipeEscapeVelocity(velocity: Float): Float = 0.35f

        override fun isLongPressDragEnabled(): Boolean = true
        override fun isItemViewSwipeEnabled(): Boolean = true
    }
}

class PlaylistAdapter(
    private val recyclerView: RecyclerView,
    private val onPlayClick: (Int) -> Unit,
    private val onRemoveClick: (Int) -> Unit,
    private val onAddToOtherClick: (Int) -> Unit,
    private val onDownloadClick: (Int) -> Unit,
    private val onVideoClick: (Int) -> Unit,
    private val canPlayVideo: (PlaylistEntry) -> Boolean
) : RecyclerView.Adapter<PlaylistAdapter.VH>() {

    private var items: List<PlaylistEntry> = emptyList()
    private var currentIndex: Int = -1
    private var isMain: Boolean = true
    private var progress: Map<String, AudioPrefetcher.PrefetchProgress> = emptyMap()

    fun submit(newItems: List<PlaylistEntry>, newCurrent: Int, main: Boolean) {
        val structuralChange = items != newItems
        val oldCurrent = currentIndex
        if (structuralChange) {
            if (!holderPositionVisible()) {
                pendingMain = main
                pendingItems = newItems
                pendingCurrent = newCurrent
                return
            }
            applyStructural(newItems, newCurrent, main)
        } else {
            currentIndex = newCurrent
            isMain = main
            if (oldCurrent in items.indices && oldCurrent != newCurrent) notifyItemChanged(oldCurrent)
            if (newCurrent in items.indices && newCurrent != oldCurrent) notifyItemChanged(newCurrent)
        }
    }

    private var pendingMain: Boolean? = null
    private var pendingItems: List<PlaylistEntry>? = null
    private var pendingCurrent: Int? = null

    private fun holderPositionVisible(): Boolean =
        !recyclerView.isComputingLayout &&
            (recyclerView.itemAnimator?.isRunning != true)

    fun flushDeferredSubmit() {
        val pending = pendingItems ?: return
        val main = pendingMain ?: return
        val cur = pendingCurrent ?: currentIndex
        pendingItems = null
        pendingMain = null
        pendingCurrent = null
        applyStructural(pending, cur, main)
    }

    private fun applyStructural(newItems: List<PlaylistEntry>, newCurrent: Int, main: Boolean) {
        val old = items
        items = newItems
        currentIndex = newCurrent
        isMain = main
        lastActivePositions = emptySet()
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = old.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean = old[oldPos].videoUrl == newItems[newPos].videoUrl
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean = old[oldPos] == newItems[newPos]
        })
        diff.dispatchUpdatesTo(this)
    }

    private var lastActivePositions: Set<Int> = emptySet()

    fun setProgress(map: Map<String, AudioPrefetcher.PrefetchProgress>) {
        val old = progress
        if (old == map) return
        progress = map
        for (i in progressDirtyIndices(old, map, items)) {
            val entry = items[i]
            val itemProgress = progressForEntry(entry, map)
            val holder = recyclerView.findViewHolderForAdapterPosition(i) as? VH
            if (holder != null) {
                bindProgress(holder, itemProgress)
            } else {
                notifyItemChanged(i, "progress")
            }
        }
    }

    private fun bindProgress(holder: VH, itemProgress: AudioPrefetcher.PrefetchProgress?) {
        if (itemProgress == null) {
            holder.progressBar.visibility = View.GONE
            return
        }
        holder.progressBar.visibility = View.VISIBLE
        if (itemProgress.total > 0) {
            holder.progressBar.isIndeterminate = false
            holder.progressBar.progress = ((itemProgress.downloaded * 100) / itemProgress.total).toInt().coerceIn(0, 100)
        } else {
            holder.progressBar.isIndeterminate = true
        }
    }

    private var lastFlags: PlaybackFlags? = null
    private var lastState: PlaybackUiState? = null

    fun setPlaybackState(st: PlaybackUiState) {
        val nextFlags = PlaybackFlags(st.isPlaying, st.isLoading, st.isPaused)
        val positions = HashSet<Int>()
        val prev = lastState
        if (prev != null && prev.videoUrl != null) {
            items.forEachIndexed { i, e ->
                if (e.videoUrl == prev.videoUrl) positions.add(i)
            }
        }
        if (st.videoUrl != null) {
            items.forEachIndexed { i, e ->
                if (e.videoUrl == st.videoUrl) positions.add(i)
            }
        }
        positions.addAll(lastActivePositions)
        val needs = playbackRowsNeedRefresh(
            prevUrl = prev?.videoUrl,
            nextUrl = st.videoUrl,
            prevFlags = lastFlags,
            nextFlags = nextFlags,
            positionsChanged = positions != lastActivePositions
        )
        lastActivePositions = positions
        lastFlags = nextFlags
        lastState = st
        if (!needs || positions.isEmpty()) return
        positions.forEach { i ->
            if (i !in items.indices) return@forEach
            val holder = recyclerView.findViewHolderForAdapterPosition(i) as? VH
            if (holder != null) bindPlayback(holder, items[i], st) else notifyItemChanged(i)
        }
    }

    private fun bindPlayback(holder: VH, entry: PlaylistEntry, st: PlaybackUiState) {
        val row = rowPlaybackFor(entry.videoUrl, st)
        val active = row == RowPlayback.PLAYING || row == RowPlayback.LOADING
        holder.btnPlayPause.setImageResource(
            if (active) R.drawable.ic_pause2 else R.drawable.ic_play
        )
        holder.btnPlayPause.contentDescription = when (row) {
            RowPlayback.PLAYING -> "Jeda"
            RowPlayback.LOADING -> "Memuat, ketuk untuk jeda"
            RowPlayback.PAUSED -> "Lanjutkan"
            RowPlayback.IDLE -> "Putar"
        }
        holder.tvTitle.setTextColor(
            if (row != RowPlayback.IDLE) 0xFFE3E3E3.toInt() else 0xFF9E9E9E.toInt()
        )
        if (row == RowPlayback.PLAYING) {
            holder.eqBars.visibility = View.VISIBLE
            startEqFor(holder)
        } else {
            stopEqFor(holder)
            holder.eqBars.visibility = View.GONE
        }
    }

    private val eqAnimators = HashMap<VH, ArrayList<ValueAnimator>>()

    private fun eqPhase(holder: VH, bar: View, base: Float, top: Float, durationMs: Long, offsetMs: Long) {
        val animator = ValueAnimator.ofFloat(base, top, base).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            startDelay = offsetMs % durationMs
            addUpdateListener { a ->
                val v = a.animatedValue as Float
                bar.scaleY = v
                bar.pivotY = bar.height.toFloat()
            }
        }
        val list = eqAnimators.getOrPut(holder) { ArrayList() }
        list.add(animator)
        animator.start()
    }

    private fun startEqFor(holder: VH) {
        if (eqAnimators.containsKey(holder)) return
        eqPhase(holder, holder.eqBar1, 0.35f, 1f, 900L, 0L)
        eqPhase(holder, holder.eqBar2, 0.5f, 1f, 700L, 240L)
        eqPhase(holder, holder.eqBar3, 0.3f, 1f, 1100L, 120L)
    }

    private fun stopEqFor(holder: VH) {
        eqAnimators.remove(holder)?.forEach { it.cancel() }
        holder.eqBar1.scaleY = 1f
        holder.eqBar2.scaleY = 1f
        holder.eqBar3.scaleY = 1f
    }

    /** One drag step: move the item in our own list too, so the next step's
     *  positions stay truthful (notifyItemMoved alone desyncs us from the store). */
    fun moveItem(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices || from == to) return
        val list = items.toMutableList()
        val item = list.removeAt(from)
        list.add(to, item)
        items = list
        notifyItemMoved(from, to)
    }

    fun setCurrentIndex(newCurrent: Int) {
        if (newCurrent == currentIndex) return
        currentIndex = newCurrent
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvTitle: TextView = view.findViewById(R.id.tvTitle)
        val tvUploader: TextView = view.findViewById(R.id.tvUploader)
        val progressBar: ProgressBar = view.findViewById(R.id.progressBar)
        val btnPlayPause: ImageButton = view.findViewById(R.id.btnPlayPause)
        val btnVideo: ImageButton = view.findViewById(R.id.btnVideo)
        val btnDownload: ImageButton = view.findViewById(R.id.btnDownload)
        val btnAddToPlaylist: ImageButton = view.findViewById(R.id.btnAddToPlaylist)
        val eqBars: LinearLayout = view.findViewById(R.id.eqBars)
        val eqBar1: View = view.findViewById(R.id.eqBar1)
        val eqBar2: View = view.findViewById(R.id.eqBar2)
        val eqBar3: View = view.findViewById(R.id.eqBar3)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_playlist, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        val entry = items[position]
        if (payloads.contains("progress")) {
            bindProgress(holder, progressForEntry(entry, progress))
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun onViewRecycled(holder: VH) {
        stopEqFor(holder)
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val st = PlaybackStateHolder.state.value

        holder.tvTitle.text = entry.title.ifBlank { entry.videoUrl }
        holder.tvUploader.text = entry.uploader
        bindPlayback(holder, entry, st)
        bindProgress(holder, progressForEntry(entry, progress))

        holder.btnPlayPause.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onPlayClick(pos)
        }
        // Already an MP3 on device: nothing to download or convert.
        val localSource = entry.localPath?.takeIf { it.isNotBlank() }
            ?: entry.localUri?.takeIf { it.isNotBlank() }
        val alreadyMp3 = localSource?.substringAfterLast('.', "")?.equals("mp3", true) == true
        holder.btnDownload.isEnabled = !alreadyMp3
        holder.btnDownload.alpha = if (alreadyMp3) 0.35f else 1f
        holder.btnVideo.visibility = if (canPlayVideo(entry)) View.VISIBLE else View.GONE
        holder.btnVideo.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onVideoClick(pos)
        }
        holder.btnDownload.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onDownloadClick(pos)
        }
        holder.btnAddToPlaylist.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onAddToOtherClick(pos)
        }
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onPlayClick(pos)
        }
    }
}

class PlaylistSearchAdapter(
    private val onClick: (PlaylistSearchHit) -> Unit
) : RecyclerView.Adapter<PlaylistSearchAdapter.VH>() {

    private var hits: List<PlaylistSearchHit> = emptyList()

    fun submit(newHits: List<PlaylistSearchHit>) {
        if (hits == newHits) return
        hits = newHits
        notifyDataSetChanged()
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val ivIcon: ImageView = view.findViewById(R.id.ivHitIcon)
        val tvTitle: TextView = view.findViewById(R.id.tvHitTitle)
        val tvSubtitle: TextView = view.findViewById(R.id.tvHitSubtitle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_search_hit, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = hits.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val hit = hits[position]
        val entry = hit.entry
        holder.ivIcon.setImageResource(
            if (hit.kind == PlaylistSearchHit.Kind.PLAYLIST) R.drawable.ic_playlist
            else R.drawable.ic_play
        )
        holder.tvTitle.text = if (hit.kind == PlaylistSearchHit.Kind.PLAYLIST) {
            hit.playlistName
        } else {
            entry?.title?.ifBlank { entry.videoUrl }.orEmpty()
        }
        holder.tvSubtitle.text = if (hit.kind == PlaylistSearchHit.Kind.PLAYLIST) {
            "Buka playlist"
        } else {
            val uploader = entry?.uploader.orEmpty()
            if (uploader.isBlank() || uploader == "Folder lokal") "di ${hit.playlistName}"
            else "di ${hit.playlistName} · $uploader"
        }
        holder.itemView.setOnClickListener { onClick(hit) }
    }
}
