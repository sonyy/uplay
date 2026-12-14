package com.example.uplay

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.uplay.extractor.VideoItem

class VideoAdapter(
    private val items: List<VideoItem>,
    private val onVideoClick: (VideoItem) -> Unit,
    private val onChannelClick: (VideoItem) -> Unit,
    private val onPlayClick: (VideoItem) -> Unit = {},
    private val onPlayVideoClick: (VideoItem) -> Unit = {},
    private val onAddToPlaylistClick: (VideoItem) -> Unit = {},
    private val playingUrlProvider: () -> String? = { null },
    private val isActivelyPlayingProvider: () -> Boolean = { false }
) : RecyclerView.Adapter<VideoAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val title: TextView = v.findViewById(R.id.title)
        val channel: TextView = v.findViewById(R.id.channel)
        val meta: TextView = v.findViewById(R.id.meta)
        val duration: TextView = v.findViewById(R.id.duration)
        val channelAvatar: ImageView = v.findViewById(R.id.channelAvatar)
        val btnPlay: ImageButton = v.findViewById(R.id.btnPlay)
        val btnVideo: ImageButton = v.findViewById(R.id.btnVideo)
        val btnAddPlaylist: ImageButton = v.findViewById(R.id.btnAddPlaylist)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false)
        return VH(v)
    }

    fun refreshPlayingIcons() {
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.title.text = item.name
        holder.channel.text = item.uploaderName
        val metaParts = mutableListOf<String>()
        if (item.viewCount >= 0) metaParts.add(formatCount(item.viewCount) + " views")
        item.textualUploadDate?.let { if (it.isNotBlank()) metaParts.add(it) }
        holder.meta.text = metaParts.joinToString(" • ")
        holder.duration.text = formatDuration(item.durationSeconds)
        holder.duration.visibility = if (item.durationSeconds > 0) View.VISIBLE else View.GONE

        holder.thumb.load(item.thumbnailUrl) {
            crossfade(true)
            placeholder(R.drawable.thumb_placeholder)
            error(R.drawable.thumb_placeholder)
        }
        if (!item.uploaderAvatarUrl.isNullOrBlank()) {
            holder.channelAvatar.visibility = View.VISIBLE
            holder.channelAvatar.load(item.uploaderAvatarUrl) {
                transformations(CircleCropTransformation())
                placeholder(R.drawable.ic_person)
                error(R.drawable.ic_person)
            }
        } else {
            holder.channelAvatar.setImageResource(R.drawable.ic_person)
        }

        val isCurrent = playingUrlProvider() == item.url
        val activelyPlaying = isCurrent && isActivelyPlayingProvider()
        holder.btnPlay.setImageResource(
            if (activelyPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        holder.btnPlay.contentDescription = if (activelyPlaying) "Jeda audio" else "Putar audio"
        holder.btnPlay.setOnClickListener { onPlayClick(item) }
        holder.btnVideo.setOnClickListener { onPlayVideoClick(item) }
        holder.btnAddPlaylist.setOnClickListener { onAddToPlaylistClick(item) }

        // Row tap = watch the video now (autoplay fullscreen). The old behaviour routed
        // it to the download sheet, so watching cost an extra tap inside the sheet.
        // Long-press keeps the original action for adding/downloading.
        holder.itemView.setOnClickListener { onPlayVideoClick(item) }
        holder.itemView.setOnLongClickListener { onVideoClick(item); true }
        holder.channel.setOnClickListener { onChannelClick(item) }
        holder.channelAvatar.setOnClickListener { onChannelClick(item) }
    }

    private fun formatDuration(seconds: Long): String {
        if (seconds <= 0) return ""
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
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
