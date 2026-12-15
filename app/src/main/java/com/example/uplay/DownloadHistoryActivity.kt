package com.example.uplay

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import android.view.animation.AnimationUtils
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.uplay.databinding.ActivityDownloadHistoryBinding
import com.example.uplay.download.DownloadService
import com.example.uplay.download.DownloadState
import com.example.uplay.download.HistoryStore
import com.example.uplay.download.StoredFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DownloadHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDownloadHistoryBinding
    private lateinit var adapter: HistoryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)
        binding.btnHeaderHome.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
            overridePendingTransition(0, 0)
            finish()
        }
        binding.btnHeaderPlaylist.setOnClickListener {
            startActivity(Intent(this, PlaylistActivity::class.java))
            overridePendingTransition(0, 0)
        }
        binding.btnHeaderConvert.setOnClickListener { /* already here */ }
        binding.btnHeaderSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
            overridePendingTransition(0, 0)
        }

        binding.recycler.layoutManager = LinearLayoutManager(this)
        adapter = HistoryAdapter(onActionClick = { task, action ->
            onHistoryAction(task, action)
        })
        binding.recycler.adapter = adapter

        HistoryStore.primeDownloadsFlow(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HistoryStore.downloadsFlow.collect { items ->
                    renderItems(items)
                }
            }
        }
        loadHistory()

        binding.btnClearCompleted.setOnClickListener { clearCompleted() }

        lifecycleScope.launch {
            PlaybackStateHolder.state.collect { st -> binding.playerPanel.bind(st) }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.progress.collect { p -> binding.playerPanel.bindProgress(p) }
        }

        binding.contentContainer.startAnimation(
            AnimationUtils.loadAnimation(this, R.anim.slide_in_bottom)
        )
    }

    private fun loadHistory() {
        renderItems(HistoryStore.getDownloads(this))
    }

    private fun renderItems(allItems: List<com.example.uplay.download.DownloadTask>) {
        // This screen is the Convert list now: only MP3 conversions, newest first.
        val items = allItems
            .filter { it.kind == com.example.uplay.download.DownloadKind.AUDIO_MP3 }
            .sortedByDescending { it.createdAt }
        if (items.isEmpty()) {
            binding.emptyState.visibility = View.VISIBLE
            binding.recycler.visibility = View.GONE
            binding.btnClearCompleted.visibility = View.GONE
        } else {
            binding.emptyState.visibility = View.GONE
            binding.recycler.visibility = View.VISIBLE
            binding.btnClearCompleted.visibility = View.VISIBLE
            adapter.submitList(items)
        }
    }

    private fun onHistoryAction(task: com.example.uplay.download.DownloadTask, action: HistoryAction) {
        when (action) {
            HistoryAction.PAUSE -> DownloadService.pause(this, task.id)
            HistoryAction.RESUME -> DownloadService.resume(this, task.id)
            HistoryAction.CANCEL -> DownloadService.cancel(this, task.id)
            HistoryAction.RETRY -> DownloadService.resume(this, task.id)
            HistoryAction.REMOVE -> removeFromHistory(task.id)
            HistoryAction.OPEN_FILE -> openFile(task)
        }
    }

    private fun removeFromHistory(id: String) {
        val task = HistoryStore.getDownloads(this).firstOrNull { it.id == id }
        if (task != null && task.outputPath.isNotBlank()) {
            StoredFile.delete(this, task.outputPath)
        }
        HistoryStore.removeDownload(this, id)
        loadHistory()
        Toast.makeText(this, "Dihapus dari daftar convert", Toast.LENGTH_SHORT).show()
    }

    private fun clearCompleted() {
        val all = HistoryStore.getDownloads(this)
        val finished = all.filter { it.state == DownloadState.COMPLETED || it.state == DownloadState.CANCELED }
        if (finished.isEmpty()) {
            Toast.makeText(this, "Tidak ada convert selesai", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Hapus convert selesai?")
            .setMessage("File MP3 hasil convert akan dihapus dari penyimpanan.")
            .setPositiveButton("Hapus") { _, _ ->
                finished.forEach { task ->
                    if (task.outputPath.isNotBlank()) StoredFile.delete(this, task.outputPath)
                }
                val keep = all.filter { it.state != DownloadState.COMPLETED && it.state != DownloadState.CANCELED }
                HistoryStore.clearDownloads(this)
                keep.forEach { HistoryStore.upsertDownload(this, it) }
                loadHistory()
                Toast.makeText(this, "Convert selesai dibersihkan", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun openFile(task: com.example.uplay.download.DownloadTask) {
        if (task.outputPath.isBlank()) {
            Toast.makeText(this, "File belum tersedia", Toast.LENGTH_SHORT).show()
            return
        }
        val file = java.io.File(task.outputPath)
        if (!file.exists()) {
            Toast.makeText(this, "File tidak ditemukan", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            this,
            "${packageName}.provider",
            file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, task.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        } else {
            Toast.makeText(this, "Tidak ada aplikasi untuk membuka file ini", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        loadHistory()
    }
}

enum class HistoryAction { PAUSE, RESUME, CANCEL, RETRY, REMOVE, OPEN_FILE }

class HistoryAdapter(
    private val onActionClick: (com.example.uplay.download.DownloadTask, HistoryAction) -> Unit
) : RecyclerView.Adapter<HistoryAdapter.VH>() {

    private var items = emptyList<com.example.uplay.download.DownloadTask>()

    fun submitList(newItems: List<com.example.uplay.download.DownloadTask>) {
        val old = items
        items = newItems
        if (old.isEmpty() || old.size != newItems.size) {
            notifyDataSetChanged()
            return
        }
        for (i in newItems.indices) {
            val o = old[i]
            val n = newItems[i]
            if (o.id != n.id) {
                notifyDataSetChanged()
                return
            }
            val pctO = if (o.totalBytes > 0) ((o.bytesDownloaded * 100) / o.totalBytes).toInt() else -1
            val pctN = if (n.totalBytes > 0) ((n.bytesDownloaded * 100) / n.totalBytes).toInt() else -1
            if (o.state != n.state || pctO != pctN || o.message != n.message || o.title != n.title) {
                notifyItemChanged(i, "progress")
            }
        }
    }

    fun getItemCountSafe(): Int = items.size

    fun itemAt(position: Int): com.example.uplay.download.DownloadTask = items[position]

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvTitle: TextView = view.findViewById(R.id.tvTitle)
        val tvMeta: TextView = view.findViewById(R.id.tvMeta)
        val tvProgress: TextView = view.findViewById(R.id.tvProgress)
        val progressBar: ProgressBar = view.findViewById(R.id.progressBar)
        val btnAction1: ImageButton = view.findViewById(R.id.btnAction1)
        val btnAction2: ImageButton = view.findViewById(R.id.btnAction2)
        val btnAction3: ImageButton = view.findViewById(R.id.btnAction3)
        val divider: View = view.findViewById(R.id.divider)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains("progress")) {
            val task = items[position]
            val pct2 = if (task.totalBytes > 0) ((task.bytesDownloaded * 100) / task.totalBytes).toInt().coerceIn(0, 100) else -1
            val stateColor2 = when (task.state) {
                com.example.uplay.download.DownloadState.COMPLETED -> 0xFFFFFFFF
                com.example.uplay.download.DownloadState.FAILED -> 0xFFBDBDBD
                com.example.uplay.download.DownloadState.DOWNLOADING, com.example.uplay.download.DownloadState.CONVERTING -> 0xFFE0E0E0
                com.example.uplay.download.DownloadState.PAUSED -> 0xFF616161
                com.example.uplay.download.DownloadState.QUEUED -> 0xFF616161
                com.example.uplay.download.DownloadState.CANCELED -> 0xFF616161
            }
            val progressText2 = when (task.state) {
                com.example.uplay.download.DownloadState.COMPLETED -> "Selesai"
                com.example.uplay.download.DownloadState.FAILED -> "Gagal: ${task.message.removePrefix("Gagal: ")}"
                com.example.uplay.download.DownloadState.CANCELED -> "Dibatalkan"
                com.example.uplay.download.DownloadState.PAUSED -> if (pct2 >= 0) "Dijeda $pct2%" else "Dijeda"
                com.example.uplay.download.DownloadState.QUEUED -> "Menunggu..."
                com.example.uplay.download.DownloadState.DOWNLOADING -> if (pct2 >= 0) "Mengunduh $pct2%" else "Mengunduh..."
                com.example.uplay.download.DownloadState.CONVERTING -> if (task.message.contains("%")) task.message else "Mengonversi..."
            }
            holder.tvTitle.text = task.title
            holder.tvTitle.setTextColor(ContextCompat.getColor(holder.itemView.context, android.R.color.white))
            val from2 = task.sourceFormatSuffix.ifBlank { "audio" }.uppercase()
            val uploader2 = if (task.uploader.isNotBlank()) " \u2022 ${task.uploader}" else ""
            holder.tvMeta.text = "$from2 \u2192 MP3$uploader2"
            holder.tvMeta.setTextColor(0xFF8A93A3.toInt())
            holder.tvProgress.text = progressText2
            holder.tvProgress.setTextColor(stateColor2.toInt())
            bindProgress(holder, task, pct2)
            setupActionButtons(holder, task)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindProgress(holder: VH, task: com.example.uplay.download.DownloadTask, pct: Int) {
        when (task.state) {
            com.example.uplay.download.DownloadState.DOWNLOADING, com.example.uplay.download.DownloadState.CONVERTING, com.example.uplay.download.DownloadState.PAUSED -> {
                holder.progressBar.visibility = View.VISIBLE
                if (task.state == com.example.uplay.download.DownloadState.CONVERTING) {
                    holder.progressBar.isIndeterminate = true
                } else {
                    holder.progressBar.isIndeterminate = pct < 0
                    if (pct >= 0) holder.progressBar.progress = pct.coerceIn(0, 100)
                }
            }
            com.example.uplay.download.DownloadState.COMPLETED -> {
                holder.progressBar.visibility = View.GONE
                holder.progressBar.isIndeterminate = false
                holder.progressBar.progress = 100
            }
            else -> holder.progressBar.visibility = View.GONE
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val task = items[position]
        
        holder.tvTitle.text = task.title
        holder.tvTitle.setTextColor(ContextCompat.getColor(holder.itemView.context, android.R.color.white))
        
        val fromFmt = task.sourceFormatSuffix.ifBlank { "audio" }.uppercase()
        val uploader = if (task.uploader.isNotBlank()) " \u2022 ${task.uploader}" else ""
        holder.tvMeta.text = "$fromFmt \u2192 MP3$uploader"
        holder.tvMeta.setTextColor(0xFF8A93A3.toInt())
        
        val pct = if (task.totalBytes > 0) {
            ((task.bytesDownloaded * 100) / task.totalBytes).toInt().coerceIn(0, 100)
        } else -1
        
        val stateColor = when (task.state) {
            com.example.uplay.download.DownloadState.COMPLETED -> 0xFFFFFFFF
            com.example.uplay.download.DownloadState.FAILED -> 0xFFBDBDBD
            com.example.uplay.download.DownloadState.DOWNLOADING, com.example.uplay.download.DownloadState.CONVERTING -> 0xFFE0E0E0
            com.example.uplay.download.DownloadState.PAUSED -> 0xFF616161
            com.example.uplay.download.DownloadState.QUEUED -> 0xFF616161
            com.example.uplay.download.DownloadState.CANCELED -> 0xFF616161
        }
        
        val progressText = when (task.state) {
            com.example.uplay.download.DownloadState.COMPLETED -> "Selesai"
            com.example.uplay.download.DownloadState.FAILED -> "Gagal: ${task.message.removePrefix("Gagal: ")}"
            com.example.uplay.download.DownloadState.CANCELED -> "Dibatalkan"
            com.example.uplay.download.DownloadState.PAUSED -> if (pct >= 0) "Dijeda $pct%" else "Dijeda"
            com.example.uplay.download.DownloadState.QUEUED -> "Menunggu..."
            com.example.uplay.download.DownloadState.DOWNLOADING -> if (pct >= 0) "Mengunduh $pct%" else "Mengunduh..."
            com.example.uplay.download.DownloadState.CONVERTING -> if (task.message.contains("%")) task.message else "Mengonversi..."
        }
        holder.tvProgress.text = progressText
        holder.tvProgress.setTextColor(stateColor.toInt())

        bindProgress(holder, task, pct)
        
        // Setup action buttons based on state
        setupActionButtons(holder, task)
        
        // Show divider except for last item
        holder.divider.visibility = if (position == items.size - 1) View.GONE else View.VISIBLE
    }

    private fun setupActionButtons(holder: VH, task: com.example.uplay.download.DownloadTask) {
        val ctx = holder.itemView.context
        
        // Reset all buttons
        holder.btnAction1.visibility = View.GONE
        holder.btnAction2.visibility = View.GONE
        holder.btnAction3.visibility = View.GONE
        
        when (task.state) {
            com.example.uplay.download.DownloadState.DOWNLOADING, 
            com.example.uplay.download.DownloadState.QUEUED,
            com.example.uplay.download.DownloadState.CONVERTING -> {
                // Pause, Cancel
                holder.btnAction1.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_media_pause)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.PAUSE) }
                    contentDescription = "Jeda"
                }
                holder.btnAction2.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.CANCEL) }
                    contentDescription = "Batal"
                }
            }
            com.example.uplay.download.DownloadState.PAUSED -> {
                // Resume, Cancel
                holder.btnAction1.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_media_play)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.RESUME) }
                    contentDescription = "Lanjut"
                }
                holder.btnAction2.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.CANCEL) }
                    contentDescription = "Batal"
                }
            }
            com.example.uplay.download.DownloadState.FAILED -> {
                // Retry, Remove
                holder.btnAction1.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_popup_sync)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.RETRY) }
                    contentDescription = "Coba lagi"
                }
                holder.btnAction2.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_menu_delete)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.REMOVE) }
                    contentDescription = "Hapus"
                }
            }
            com.example.uplay.download.DownloadState.COMPLETED -> {
                // Open file, Remove
                holder.btnAction1.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_menu_view)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.OPEN_FILE) }
                    contentDescription = "Buka file"
                }
                holder.btnAction2.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_menu_delete)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.REMOVE) }
                    contentDescription = "Hapus"
                }
            }
            com.example.uplay.download.DownloadState.CANCELED -> {
                // Remove only
                holder.btnAction1.apply {
                    visibility = View.VISIBLE
                    setImageResource(android.R.drawable.ic_menu_delete)
                    setColorFilter(ContextCompat.getColor(ctx, android.R.color.white))
                    setOnClickListener { onActionClick(task, HistoryAction.REMOVE) }
                    contentDescription = "Hapus"
                }
            }
        }
    }
}