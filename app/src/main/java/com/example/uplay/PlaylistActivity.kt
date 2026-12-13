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
    }

    private lateinit var binding: ActivityPlaylistBinding
    private lateinit var adapter: PlaylistAdapter
    private var selectedPlaylistId: String = PlaylistStore.MAIN_ID
    private var suppressSpinner = false
    private var importFolderLauncher: ActivityResultLauncher<Intent>? = null
    private var createPlaylistFromFolderLauncher: ActivityResultLauncher<Intent>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(EXTRA_PLAYLIST_ID)?.takeIf { it.isNotBlank() }?.let { selectedPlaylistId = it }
        importFolderLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val treeUri = result.data?.data ?: return@registerForActivityResult
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
                lifecycleScope.launch(Dispatchers.IO) {
                    val targetPlaylist = selectedPlaylistId
                    if (targetPlaylist == PlaylistStore.MAIN_ID || targetPlaylist.isBlank()) {
                        runOnUiThread {
                            Toast.makeText(this@PlaylistActivity, "Pilih playlist tujuan dulu (bukan Main)", Toast.LENGTH_SHORT).show()
                        }
                        return@launch
                    }
                    val added = runCatching { LocalFolderImporter.importMediaInto(this@PlaylistActivity, treeUri, targetPlaylist) }
                        .getOrDefault(0)
                    withContext(Dispatchers.Main) {
                        if (added > 0) {
                            Toast.makeText(this@PlaylistActivity, "Ditambah ke playlist aktif: $added file", Toast.LENGTH_SHORT).show()
                            render()
                        } else {
                            Toast.makeText(this@PlaylistActivity, "Tidak ada file audio/video baru di folder itu", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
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
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
                lifecycleScope.launch(Dispatchers.IO) {
                    val imported = runCatching { LocalFolderImporter.importTree(this@PlaylistActivity, treeUri) }
                        .getOrDefault(0)
                    withContext(Dispatchers.Main) {
                        if (imported > 0) {
                            Toast.makeText(this@PlaylistActivity, "Playlist baru dibuat: $imported file", Toast.LENGTH_SHORT).show()
                            render()
                        } else {
                            Toast.makeText(this@PlaylistActivity, "Tidak ada file audio/video di folder itu", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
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
            onPlayClick = { position -> onPlayPauseAt(position) },
            onRemoveClick = { position -> removeAt(position) },
            onAddToOtherClick = { position -> addItemToOtherPlaylist(position) },
            onDownloadClick = { position -> showDownloadSheet(position) }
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
        binding.btnImportPlaylist.setOnClickListener {
            val targetPlaylist = selectedPlaylistId
            if (targetPlaylist == PlaylistStore.MAIN_ID || targetPlaylist.isBlank()) {
                Toast.makeText(this, "Pilih playlist tujuan dulu (bukan Main)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val treeIntent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
            importFolderLauncher?.launch(treeIntent)
        }
        binding.btnRenamePlaylist.setOnClickListener { promptRenamePlaylist() }
        binding.btnDeletePlaylist.setOnClickListener { confirmDeletePlaylist() }

        render()
    }

    override fun onResume() {
        super.onResume()
        PlaylistStore.load(this)
        render()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT_FOLDER || resultCode != Activity.RESULT_OK) return
        val treeUri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val imported = runCatching { LocalFolderImporter.importTree(this@PlaylistActivity, treeUri) }
                .getOrDefault(0)
            withContext(Dispatchers.Main) {
                if (imported > 0) {
                    Toast.makeText(this@PlaylistActivity, "Import selesai: $imported file", Toast.LENGTH_SHORT).show()
                    render()
                } else {
                    Toast.makeText(this@PlaylistActivity, "Tidak ada file audio/video di folder itu", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchImportFolder() {
        val targetPlaylist = selectedPlaylistId
        if (targetPlaylist == PlaylistStore.MAIN_ID || targetPlaylist.isBlank()) {
            Toast.makeText(this, "Pilih playlist tujuan dulu (bukan Main)", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        importFolderLauncher?.launch(intent)
    }

    private fun currentPlaylist(): NamedPlaylist {
        val all = PlaylistStore.playlists(this)
        return all.firstOrNull { it.id == selectedPlaylistId } ?: all.firstOrNull { it.id == PlaylistStore.MAIN_ID }
            ?: NamedPlaylist(PlaylistStore.MAIN_ID, PlaylistStore.MAIN_DEFAULT_NAME, emptyList())
    }

    private fun render() {
        val playlists = PlaylistStore.playlists(this)
        if (playlists.none { it.id == selectedPlaylistId }) selectedPlaylistId = PlaylistStore.MAIN_ID

        val names = playlists.map { it.name }
        val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        suppressSpinner = true
        binding.spinnerPlaylists.adapter = spinnerAdapter
        val selIndex = playlists.indexOfFirst { it.id == selectedPlaylistId }.coerceAtLeast(0)
        binding.spinnerPlaylists.setSelection(selIndex, false)
        binding.spinnerPlaylists.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinner) {
                    suppressSpinner = false
                    return
                }
                val chosen = playlists.getOrNull(position) ?: return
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
        val view = layoutInflater.inflate(R.layout.dialog_new_playlist, null)
        val etName = view.findViewById<EditText>(R.id.etName)
        val btnBrowse = view.findViewById<Button>(R.id.btnBrowse)

        btnBrowse.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            createPlaylistFromFolderLauncher?.launch(intent)
        }

        AlertDialog.Builder(this)
            .setTitle("Playlist baru")
            .setView(view)
            .setPositiveButton("Simpan") { _, _ ->
                val name = etName.text?.toString()?.trim().orEmpty()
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
        val st = PlaybackStateHolder.state.value
        when {
            st.videoUrl == entry.videoUrl && st.isPlaying -> AudioStreamPlayerFacade.pause(this)
            st.videoUrl == entry.videoUrl && st.isLoading -> AudioStreamPlayerFacade.pause(this)
            st.videoUrl == entry.videoUrl && st.isPaused -> AudioStreamPlayerFacade.toggleCurrent(this)
            else -> AudioStreamPlayerFacade.playFromPlaylist(this, playlist.id, position)
        }
        adapter.refreshPlaybackState()
    }

    inner class PlaylistItemTouchHelper : ItemTouchHelper.Callback() {
        override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            val dragFlags = ItemTouchHelper.UP or ItemTouchHelper.DOWN
            return makeMovementFlags(dragFlags, 0)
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

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun isLongPressDragEnabled(): Boolean = true
        override fun isItemViewSwipeEnabled(): Boolean = false
    }
}

class PlaylistAdapter(
    private val onPlayClick: (Int) -> Unit,
    private val onRemoveClick: (Int) -> Unit,
    private val onAddToOtherClick: (Int) -> Unit,
    private val onDownloadClick: (Int) -> Unit
) : RecyclerView.Adapter<PlaylistAdapter.VH>() {

    private var items: List<PlaylistEntry> = emptyList()
    private var currentIndex: Int = -1
    private var isMain: Boolean = true
    private var progress: Map<String, AudioPrefetcher.PrefetchProgress> = emptyMap()

    fun submit(newItems: List<PlaylistEntry>, newCurrent: Int, main: Boolean) {
        val structuralChange = items.map { it.videoUrl } != newItems.map { it.videoUrl } ||
            items.size != newItems.size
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

    fun setProgress(map: Map<String, AudioPrefetcher.PrefetchProgress>) {
        val changed = HashSet<Int>()
        for ((url, _) in map) {
            items.forEachIndexed { i, e -> if (e.videoUrl == url) changed.add(i) }
        }
        if (changed.isEmpty()) return
        progress = map
        changed.forEach { if (it in items.indices) notifyItemChanged(it) }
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
        val unchanged = st.videoUrl == lastPlayingUrl && positions == lastActivePositions
        lastPlayingUrl = st.videoUrl
        lastActivePositions = positions
        if (unchanged) return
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
        val btnDownload: ImageButton = view.findViewById(R.id.btnDownload)
        val btnAddToPlaylist: ImageButton = view.findViewById(R.id.btnAddToPlaylist)
        val btnRemove: ImageButton = view.findViewById(R.id.btnRemove)
        val ivPlayingEq: ImageView = view.findViewById(R.id.ivPlayingEq)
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
            if (isCurrent) 0xFF4CAF50.toInt() else android.graphics.Color.WHITE
        )
        holder.ivPlayingEq.visibility = if (activelyPlaying) View.VISIBLE else View.GONE

        val itemProgress = progress[entry.videoUrl]
        if (itemProgress != null) {
            holder.progressBar.visibility = View.VISIBLE
            if (itemProgress.total > 0) {
                holder.progressBar.isIndeterminate = false
                holder.progressBar.progress = ((itemProgress.downloaded * 100) / itemProgress.total).toInt().coerceIn(0, 100)
            } else {
                holder.progressBar.isIndeterminate = true
            }
        } else {
            holder.progressBar.visibility = View.GONE
        }

        holder.btnPlayPause.setImageResource(
            if (activelyPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        holder.btnPlayPause.contentDescription = if (activelyPlaying) "Jeda" else "Putar"
        holder.btnPlayPause.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onPlayClick(pos)
        }
        holder.btnDownload.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onDownloadClick(pos)
        }
        holder.btnAddToPlaylist.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onAddToOtherClick(pos)
        }
        holder.btnRemove.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onRemoveClick(pos)
        }
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onPlayClick(pos)
        }
    }
}
