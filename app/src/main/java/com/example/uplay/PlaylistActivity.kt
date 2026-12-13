package com.example.uplay

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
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
    private var selectedPlaylistId: String = PlaylistStore.MAIN_ID
    private var suppressSpinner = false
    private var importFolderLauncher: ActivityResultLauncher<Intent>? = null
    private var createPlaylistFromFolderLauncher: ActivityResultLauncher<Intent>? = null
    private var importDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(EXTRA_PLAYLIST_ID)?.takeIf { it.isNotBlank() }?.let { selectedPlaylistId = it }
        importFolderLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val treeUri = result.data?.data ?: return@registerForActivityResult
                startFolderImport(treeUri, createPlaylists = false)
            }
        }
        createPlaylistFromFolderLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val treeUri = result.data?.data ?: return@registerForActivityResult
                startFolderImport(treeUri, createPlaylists = true)
            }
        }
        binding = ActivityPlaylistBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        PlaylistStore.load(this)
        AudioPrefetcher.prefetchAll(this)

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

        lifecycleScope.launch {
            PlaylistStore.playlistsFlow.collect { render() }
        }
        lifecycleScope.launch {
            PlaylistStore.currentIndexFlow.collect { idx -> adapter.setCurrentIndex(idx) }
        }
        lifecycleScope.launch {
            AudioPrefetcher.progress.collect { map -> adapter.setProgress(map) }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.state.collect { st ->
                binding.playerPanel.bind(st)
                adapter.refreshPlaybackState()
            }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.progress.collect { p -> binding.playerPanel.bindProgress(p) }
        }

        binding.btnPlayAll.setOnClickListener { playAll() }
        binding.btnClearAll.setOnClickListener { confirmClearAll() }
        binding.btnNewPlaylist.setOnClickListener { promptNewPlaylist() }
        binding.btnImportPlaylist.setOnClickListener { launchImportFolder() }
        binding.btnRenamePlaylist.setOnClickListener { promptRenamePlaylist() }
        binding.btnDeletePlaylist.setOnClickListener { confirmDeletePlaylist() }

        render()
    }

    override fun onResume() {
        super.onResume()
        PlaylistStore.load(this)
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            val changed = runCatching { LocalFolderImporter.syncLinkedPlaylists(this@PlaylistActivity) }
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
            val count = runCatching {
                if (createPlaylists) {
                    LocalFolderImporter.importTree(this@PlaylistActivity, treeUri) { done, total ->
                        runOnUiThread {
                            if (total > 0) {
                                bar.isIndeterminate = false
                                bar.max = total
                                bar.progress = done
                                label.text = "Memindai folder $done dari $total…"
                            }
                        }
                    }
                } else {
                    LocalFolderImporter.importMediaInto(this@PlaylistActivity, treeUri, targetPlaylist)
                }
            }.getOrDefault(0)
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
            .setTitle("Import folder")
            .setItems(arrayOf("Buat playlist baru", "Tambah ke playlist aktif")) { _, which ->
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

    private fun currentPlaylist(): NamedPlaylist {
        val all = PlaylistStore.playlists(this)
        return all.firstOrNull { it.id == selectedPlaylistId } ?: all.firstOrNull { it.id == PlaylistStore.MAIN_ID }
            ?: NamedPlaylist(PlaylistStore.MAIN_ID, PlaylistStore.MAIN_DEFAULT_NAME, emptyList())
    }

    private fun render() {
        val playlists = PlaylistStore.playlists(this)
        if (playlists.none { it.id == selectedPlaylistId }) selectedPlaylistId = PlaylistStore.MAIN_ID

        val sorted = playlists.sortedBy { it.name.lowercase(java.util.Locale.getDefault()) }
        val names = sorted.map { it.name }
        val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        suppressSpinner = true
        binding.spinnerPlaylists.adapter = spinnerAdapter
        val selIndex = sorted.indexOfFirst { it.id == selectedPlaylistId }.coerceAtLeast(0)
        binding.spinnerPlaylists.setSelection(selIndex, false)
        binding.spinnerPlaylists.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinner) {
                    suppressSpinner = false
                    return
                }
                val chosen = sorted.getOrNull(position) ?: return
                selectedPlaylistId = chosen.id
                renderPlaylist()
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        suppressSpinner = false

        binding.btnDeletePlaylist.visibility = View.VISIBLE
        binding.btnRenamePlaylist.contentDescription = if (selectedPlaylistId == PlaylistStore.MAIN_ID) "Rename / simpan sebagai playlist baru" else "Rename playlist"
        renderPlaylist()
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
        binding.btnPlayAll.visibility = if (empty) View.GONE else View.VISIBLE
        binding.tvCount.text = if (empty) "" else "${playlist.entries.size} lagu"
    }

    private fun playAll() {
        val playlist = currentPlaylist()
        if (playlist.entries.isEmpty()) return
        val idx = if (playlist.id == PlaylistStore.MAIN_ID) {
            PlaylistStore.currentIndex(this).takeIf { it >= 0 } ?: 0
        } else {
            playlist.currentIndex.takeIf { it in playlist.entries.indices } ?: 0
        }
        AudioStreamPlayerFacade.playFromPlaylist(this, playlist.id, idx)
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
                    PlaylistStore.addToPlaylist(this, target.id, entry)
                    Toast.makeText(this, "Ditambah ke ${target.name}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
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
        // Local item (folder import / existing download): if it is not MP3 yet, offer a
        // straight local convert instead of resolving the page again over the network.
        val localSource = entry.localPath?.takeIf { it.isNotBlank() }
            ?: entry.localUri?.takeIf { it.isNotBlank() }
        val suffix = localSource?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (localSource != null && suffix != "mp3") {
            AlertDialog.Builder(this)
                .setTitle(entry.title.ifBlank { "Item lokal" })
                .setMessage("File lokal (${suffix.uppercase()}) belum MP3.\n\nConvert ke MP3 ditempat (tanpa unduh ulang), atau unduh dari YouTube seperti biasa?")
                .setPositiveButton("Convert MP3") { _, _ -> convertLocalToMp3(entry, localSource) }
                .setNeutralButton("Download dari YouTube") { _, _ -> openDownloadSheet(entry) }
                .setNegativeButton("Batal", null)
                .show()
            return
        }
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

    private fun convertLocalToMp3(entry: PlaylistEntry, localSource: String) {
        val ctx = this
        val dialog = AlertDialog.Builder(this)
            .setTitle("Convert MP3")
            .setMessage("Menyiapkan...")
            .setCancelable(false)
            .show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val sourceFile = if (localSource.contains("://")) {
                    val tmp = java.io.File(cacheDir, "convert_source_${System.currentTimeMillis()}")
                    contentResolver.openInputStream(Uri.parse(localSource))?.use { input ->
                        tmp.outputStream().use { input.copyTo(it) }
                    } ?: throw IllegalStateException("Sumber tidak terbaca")
                    tmp
                } else {
                    java.io.File(localSource)
                }
                if (!sourceFile.exists() || sourceFile.length() == 0L) {
                    throw IllegalStateException("File lokal tidak ditemukan")
                }
                val base = entry.title.ifBlank { "audio" }
                val mp3Tmp = AudioToMp3Converter.convertToMp3(ctx, sourceFile, base, 192) { p ->
                    runOnUiThread { dialog.setMessage(p.message) }
                }
                val saved = com.example.uplay.download.SaveFolder.write(
                    ctx, mp3Tmp, "$base.mp3", "audio/mpeg"
                )
                PlaylistStore.upsertLocalDownload(
                    ctx,
                    entry.copy(localPath = saved.absolutePath, streamUrl = null)
                )
                withContext(Dispatchers.Main) {
                    dialog.dismiss()
                    Toast.makeText(ctx, "MP3 tersimpan", Toast.LENGTH_SHORT).show()
                    render()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    dialog.dismiss()
                    Toast.makeText(ctx, "Convert gagal: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun onPlayPauseAt(position: Int) {
        val playlist = currentPlaylist()
        val entry = playlist.entries.getOrNull(position) ?: return
        if (isVideoEntry(entry)) {
            openVideo(entry)
            return
        }
        val st = PlaybackStateHolder.state.value
        if (st.videoUrl == entry.videoUrl) {
            AudioStreamPlayerFacade.toggleCurrent(this)
        } else {
            AudioStreamPlayerFacade.playFromPlaylist(this, playlist.id, position)
        }
        adapter.refreshPlaybackState()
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
        adapter.refreshPlaybackState()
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
            adapter.notifyItemMoved(from, to)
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

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            val pos = viewHolder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) {
                adapter.notifyDataSetChanged()
                return
            }
            removeAt(pos)
        }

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
        items = newItems
        currentIndex = newCurrent
        isMain = main
        if (structuralChange) {
            notifyDataSetChanged()
        } else {
            if (oldCurrent in items.indices) notifyItemChanged(oldCurrent)
            if (newCurrent in items.indices && newCurrent != oldCurrent) notifyItemChanged(newCurrent)
        }
    }

    private var lastPlayingUrl: String? = null
    private var lastActivePositions: Set<Int> = emptySet()
    private var lastPlaybackFlags: PlaybackFlags? = null

    fun setProgress(map: Map<String, AudioPrefetcher.PrefetchProgress>) {
        val old = progress
        if (old == map) return
        progress = map
        // Update bar yang sedang terlihat saja, tanpa notifyItemChanged: notify penuh
        // memicu animasi change RecyclerView tiap chunk -> list berkedip.
        for (i in progressDirtyIndices(old, map, items)) {
            val holder = recyclerView.findViewHolderForAdapterPosition(i) as? VH ?: continue
            bindProgress(holder, progressForEntry(items[i], map))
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

    fun refreshPlaybackState() {
        val st = PlaybackStateHolder.state.value
        val positions = HashSet<Int>()
        items.forEachIndexed { i, e ->
            if (e.videoUrl == st.videoUrl || e.videoUrl == lastPlayingUrl) positions.add(i)
        }
        positions.addAll(lastActivePositions)
        if (positions.isEmpty() && currentIndex in items.indices) positions.add(currentIndex)
        val notify = positions + lastActivePositions
        val flags = PlaybackFlags(st.isPlaying, st.isLoading, st.isPaused)
        val needsRefresh = playbackRowsNeedRefresh(
            prevUrl = lastPlayingUrl,
            nextUrl = st.videoUrl,
            prevFlags = lastPlaybackFlags,
            nextFlags = flags,
            positionsChanged = positions != lastActivePositions
        )
        lastPlayingUrl = st.videoUrl
        lastActivePositions = positions
        lastPlaybackFlags = flags
        if (!needsRefresh) return
        notify.forEach { if (it in items.indices) notifyItemChanged(it) }
    }

    fun setCurrentIndex(newCurrent: Int) {
        if (newCurrent == currentIndex) return
        val old = currentIndex
        currentIndex = newCurrent
        if (old in items.indices) notifyItemChanged(old)
        if (newCurrent in items.indices) notifyItemChanged(newCurrent)
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvTitle: TextView = view.findViewById(R.id.tvTitle)
        val tvUploader: TextView = view.findViewById(R.id.tvUploader)
        val progressBar: ProgressBar = view.findViewById(R.id.progressBar)
        val btnPlayPause: ImageButton = view.findViewById(R.id.btnPlayPause)
        val btnVideo: ImageButton = view.findViewById(R.id.btnVideo)
        val btnDownload: ImageButton = view.findViewById(R.id.btnDownload)
        val btnAddToPlaylist: ImageButton = view.findViewById(R.id.btnAddToPlaylist)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_playlist, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val st = PlaybackStateHolder.state.value
        val isCurrent = if (isMain) {
            if (st.videoUrl != null) st.videoUrl == entry.videoUrl else position == currentIndex
        } else {
            st.videoUrl == entry.videoUrl
        }
        val activelyPlaying = isCurrent && (st.isPlaying || st.isLoading)

        holder.tvTitle.text = entry.title.ifBlank { entry.videoUrl }
        holder.tvUploader.text = entry.uploader
        holder.tvTitle.setTextColor(
            if (isCurrent) 0xFFE3E3E3.toInt() else 0xFF9E9E9E.toInt()
        )
        bindProgress(holder, progressForEntry(entry, progress))

        holder.btnPlayPause.setImageResource(
            if (activelyPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        holder.btnPlayPause.contentDescription = if (activelyPlaying) "Jeda" else "Putar"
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
