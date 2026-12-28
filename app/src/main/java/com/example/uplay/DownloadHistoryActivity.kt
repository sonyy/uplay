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
import com.example.uplay.download.progressViewFor
import com.example.uplay.download.shouldRebindProgress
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
            if (shouldRebindProgress(o, n)) {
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
        onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val task = items[position]
        val view = progressViewFor(task)

        holder.tvTitle.text = task.title
        holder.tvTitle.setTextColor(ContextCompat.getColor(holder.itemView.context, android.R.color.white))

        val fromFmt = task.sourceFormatSuffix.ifBlank { "audio" }.uppercase()
        val uploader = if (task.uploader.isNotBlank()) " \u2022 ${task.uploader}" else ""
        holder.tvMeta.text = "$fromFmt \u2192 MP3$uploader"
        holder.tvMeta.setTextColor(0xFF8A93A3.toInt())

        val stateColor = when (task.state) {
            com.example.uplay.download.DownloadState.COMPLETED -> 0xFFFFFFFF
            com.example.uplay.download.DownloadState.FAILED -> 0xFFBDBDBD
            com.example.uplay.download.DownloadState.DOWNLOADING, com.example.uplay.download.DownloadState.CONVERTING -> 0xFFE0E0E0
            com.example.uplay.download.DownloadState.PAUSED -> 0xFF616161
            com.example.uplay.download.DownloadState.QUEUED -> 0xFF616161
            com.example.uplay.download.DownloadState.CANCELED -> 0xFF616161
        }
        holder.tvProgress.text = view.text
        holder.tvProgress.setTextColor(stateColor.toInt())

        holder.progressBar.visibility = if (view.barVisible) View.VISIBLE else View.GONE
        holder.progressBar.isIndeterminate = view.indeterminate
        if (!view.indeterminate) holder.progressBar.progress = view.percent.coerceIn(0, 100)

        setupActionButtons(holder, task)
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
                    setImageResource(R.drawable.ic_pause2)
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
                    setImageResource(R.drawable.ic_play)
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