package com.example.ytdl

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.ytdl.databinding.ActivityPlaylistBinding
import kotlinx.coroutines.launch
import java.util.Collections

class PlaylistActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlaylistBinding
    private lateinit var adapter: PlaylistAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaylistBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        PlaylistStore.load(this)
        AudioPrefetcher.prefetchAll(this)

        adapter = PlaylistAdapter(
            onPlayClick = { position -> onPlayPauseAt(position) },
            onRemoveClick = { position ->
                PlaylistStore.removeAt(this, position)
                render()
            }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter

        ItemTouchHelper(PlaylistItemTouchHelper()).attachToRecyclerView(binding.recycler)

        lifecycleScope.launch {
            PlaylistStore.flow.collect { render() }
        }
        lifecycleScope.launch {
            PlaylistStore.currentIndexFlow.collect { idx -> adapter.setCurrentIndex(idx) }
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

        binding.btnPlayAll.setOnClickListener {
            val idx = PlaylistStore.currentIndex(this).takeIf { it >= 0 } ?: 0
            if (PlaylistStore.entries(this).isNotEmpty()) {
                AudioStreamPlayerFacade.playIndex(this, idx)
            }
        }
        binding.btnClearAll.setOnClickListener {
            PlaylistStore.clear(this)
            AudioStreamPlayerFacade.stop(this)
            render()
        }

        render()
    }

    override fun onResume() {
        super.onResume()
        PlaylistStore.load(this)
        render()
    }

    private fun render() {
        val entries = PlaylistStore.flow.value
        adapter.submit(entries, PlaylistStore.currentIndex(this))
        val empty = entries.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.recycler.visibility = if (empty) View.GONE else View.VISIBLE
        binding.btnClearAll.visibility = if (empty) View.GONE else View.VISIBLE
        binding.btnPlayAll.visibility = if (empty) View.GONE else View.VISIBLE
        binding.tvCount.text = if (empty) "" else "${entries.size} lagu"
    }

    private fun onPlayPauseAt(position: Int) {
        val entries = PlaylistStore.entries(this)
        if (position !in entries.indices) return
        val st = PlaybackStateHolder.state.value
        val entry = entries[position]
        val isCurrent = st.videoUrl == entry.videoUrl
        when {
            isCurrent && st.isPlaying -> AudioStreamPlayerFacade.pause(this)
            isCurrent && st.isPaused -> AudioStreamPlayerFacade.toggleCurrent(this)
            isCurrent && st.isLoading -> AudioStreamPlayerFacade.pause(this)
            else -> AudioStreamPlayerFacade.playIndex(this, position)
        }
        // Reflect immediately (service will also publish soon).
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
            PlaylistStore.move(this@PlaylistActivity, from, to)
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            // Swipe disabled (movement flags are drag-only); present for completeness.
        }

        override fun isLongPressDragEnabled(): Boolean = true
        override fun isItemViewSwipeEnabled(): Boolean = false
    }
}

class PlaylistAdapter(
    private val onPlayClick: (Int) -> Unit,
    private val onRemoveClick: (Int) -> Unit
) : RecyclerView.Adapter<PlaylistAdapter.VH>() {

    private var items: List<PlaylistEntry> = emptyList()
    private var currentIndex: Int = -1

    fun submit(newItems: List<PlaylistEntry>, newCurrent: Int) {
        items = newItems
        currentIndex = newCurrent
        notifyDataSetChanged()
    }

    fun refreshPlaybackState() {
        notifyDataSetChanged()
    }

    fun setCurrentIndex(newCurrent: Int) {
        if (newCurrent == currentIndex) return
        currentIndex = newCurrent
        notifyDataSetChanged()
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvNumber: TextView = view.findViewById(R.id.tvNumber)
        val tvTitle: TextView = view.findViewById(R.id.tvTitle)
        val tvUploader: TextView = view.findViewById(R.id.tvUploader)
        val btnPlayPause: ImageButton = view.findViewById(R.id.btnPlayPause)
        val btnRemove: ImageButton = view.findViewById(R.id.btnRemove)
        val ivDrag: ImageView = view.findViewById(R.id.ivDrag)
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
        val isCurrent = if (st.videoUrl != null) st.videoUrl == entry.videoUrl else position == currentIndex
        val activelyPlaying = isCurrent && (st.isPlaying || st.isLoading)

        holder.tvNumber.text = (position + 1).toString()
        holder.tvTitle.text = entry.title.ifBlank { entry.videoUrl }
        holder.tvUploader.text = entry.uploader
        holder.tvTitle.setTextColor(
            if (isCurrent) 0xFF4CAF50.toInt() else android.graphics.Color.WHITE
        )
        holder.ivPlayingEq.visibility = if (activelyPlaying) View.VISIBLE else View.GONE

        holder.btnPlayPause.setImageResource(
            if (activelyPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        holder.btnPlayPause.contentDescription = if (activelyPlaying) "Jeda" else "Putar"
        holder.btnPlayPause.setOnClickListener { onPlayClick(position) }
        holder.btnRemove.setOnClickListener { onRemoveClick(position) }
        holder.ivDrag.setOnClickListener { /* drag via long-press anywhere; handle kept for affordance */ }
        holder.itemView.setOnClickListener { onPlayClick(position) }
    }
}
