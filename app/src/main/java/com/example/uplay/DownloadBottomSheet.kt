package com.example.uplay

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.example.uplay.databinding.SheetDownloadBinding
import com.example.uplay.download.DownloadKind
import com.example.uplay.download.DownloadService
import com.example.uplay.download.DownloadTask
import com.example.uplay.extractor.AudioOption
import com.example.uplay.extractor.preferredOriginalIndex
import com.example.uplay.extractor.Extractor
import com.example.uplay.extractor.StreamBundle
import com.example.uplay.extractor.VideoOption
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class DownloadBottomSheet : BottomSheetDialogFragment() {

    private var _binding: SheetDownloadBinding? = null
    private val binding get() = _binding!!

    private var videoUrl: String = ""
    private var videoTitle: String = ""
    private var uploaderName: String = ""
    private var uploaderUrl: String = ""

    private var bundle: StreamBundle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            videoUrl = it.getString(ARG_URL, "")
            videoTitle = it.getString(ARG_TITLE, "")
            uploaderName = it.getString(ARG_UPLOADER, "")
            uploaderUrl = it.getString(ARG_UPLOADER_URL, "")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetDownloadBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.title.text = videoTitle.ifBlank { "Video" }
        binding.subtitle.text = uploaderName
        binding.btnOpenChannel.visibility = if (uploaderUrl.isNotBlank()) View.VISIBLE else View.GONE
        binding.btnOpenChannel.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val intent = android.content.Intent(ctx, ChannelActivity::class.java)
            intent.putExtra(ChannelActivity.EXTRA_CHANNEL_URL, uploaderUrl)
            intent.putExtra(ChannelActivity.EXTRA_CHANNEL_NAME, uploaderName)
            startActivity(intent)
        }

        binding.btnDownloadVideo.setOnClickListener { downloadSelectedVideo() }
        binding.btnDownloadAudio.setOnClickListener { downloadSelectedAudio(asMp3 = true) }
        binding.btnDownloadAudioOriginal.setOnClickListener { downloadSelectedAudio(asMp3 = false) }
        binding.btnCopyLink.setOnClickListener { copyLink() }

        loadStreams()
    }

    private fun loadStreams() {
        val b = _binding ?: return
        b.progress.visibility = View.VISIBLE
        b.optionsContainer.visibility = View.GONE
        b.errorText.visibility = View.GONE
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Extractor.getStream(videoUrl) }
                if (_binding == null) return@launch
                bundle = result
                bindOptions(result)
            } catch (e: Exception) {
                e.printStackTrace()
                val view = _binding ?: return@launch
                view.errorText.visibility = View.VISIBLE
                view.errorText.text = "Gagal mengambil link: ${e.message}"
            } finally {
                _binding?.progress?.visibility = View.GONE
            }
        }
    }

    private fun bindOptions(b: StreamBundle) {
        val binding = _binding ?: return
        binding.optionsContainer.visibility = View.VISIBLE

        val videoLabels = mutableListOf<String>()
        val videoOptions = mutableListOf<VideoOption>()
        fun webmOnly(o: VideoOption) = com.example.uplay.extractor.isOfferedVideoFormat(o.formatSuffix)
        b.progressiveVideos.forEach {
            if (!it.url.isNullOrBlank() && webmOnly(it)) { videoLabels.add(it.label); videoOptions.add(it) }
        }
        if (videoOptions.isEmpty()) {
            b.videoOnly.forEach {
                if (!it.url.isNullOrBlank() && webmOnly(it)) { videoLabels.add(it.label); videoOptions.add(it) }
            }
        }
        binding.videoSpinner.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, videoLabels.ifEmpty { listOf("Tidak ada stream video") })
        binding.btnDownloadVideo.isEnabled = videoOptions.any { !it.isVideoOnly ||
            com.example.uplay.extractor.pickMuxableCompanionAudio(b.audios, it.formatSuffix) != null }
        binding.videoSpinner.tag = videoOptions

        val audioLabels = mutableListOf<String>()
        val audioOptions = mutableListOf<AudioOption>()
        b.audios.forEach {
            if (!it.url.isNullOrBlank()) { audioLabels.add(it.label); audioOptions.add(it) }
        }
        binding.audioSpinner.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, audioLabels.ifEmpty { listOf("Tidak ada stream audio") })
        val prefIdx = preferredOriginalIndex(audioOptions)
        if (prefIdx >= 0) binding.audioSpinner.setSelection(prefIdx)
        binding.btnDownloadAudio.isEnabled = audioOptions.isNotEmpty()
        binding.btnDownloadAudioOriginal.isEnabled = audioOptions.isNotEmpty()
        binding.audioSpinner.tag = audioOptions

        binding.infoText.text = "Video: download langsung.\nAudio: bisa convert ke MP3 (lokal, tanpa layanan eksternal) atau simpan file asli.\nBahasa audio: track Original (bahasa asli video) dipilih otomatis; tetap bisa diganti di pilihan audio."
    }

    @Suppress("UNCHECKED_CAST")
    private fun copyLink() {
        val ctx = context ?: return
        val audioOptions = binding.audioSpinner.tag as? List<AudioOption>
        val streamUrl = audioOptions?.getOrNull(binding.audioSpinner.selectedItemPosition.coerceIn(0, (audioOptions.size - 1).coerceAtLeast(0)))?.url
        val link = streamUrl?.takeIf { it.isNotBlank() } ?: videoUrl
        if (link.isBlank()) {
            Toast.makeText(ctx, "Link belum tersedia", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("link", link))
        Toast.makeText(ctx, "Link disalin", Toast.LENGTH_SHORT).show()
    }

    @Suppress("UNCHECKED_CAST")
    private fun downloadSelectedVideo() {
        val options = binding.videoSpinner.tag as? List<VideoOption> ?: return
        val idx = binding.videoSpinner.selectedItemPosition.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        if (options.isEmpty()) return
        val opt = options[idx]
        val url = opt.url ?: return
        val base = sanitize(videoTitle.ifBlank { "video" })
        val filename = base + "_" + opt.quality + "." + opt.formatSuffix
        val companion = if (opt.isVideoOnly) {
            com.example.uplay.extractor.pickMuxableCompanionAudio(bundle?.audios.orEmpty(), opt.formatSuffix)
        } else null
        if (opt.isVideoOnly && companion == null) {
            Toast.makeText(requireContext(), "Tidak ada audio pendamping yang cocok untuk video ini", Toast.LENGTH_LONG).show()
            return
        }
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            videoPageUrl = videoUrl,
            title = videoTitle,
            uploader = uploaderName,
            kind = DownloadKind.VIDEO,
            label = opt.label,
            mimeType = opt.mimeType,
            formatSuffix = opt.formatSuffix,
            targetName = filename,
            sourceUrl = url,
            quality = opt.quality,
            height = opt.height,
            isVideoOnly = opt.isVideoOnly,
            companionAudioUrl = companion?.url.orEmpty(),
            companionAudioBitrate = companion?.bitrate ?: 0,
            companionAudioCodec = companion?.codec,
            companionAudioFormatSuffix = companion?.formatSuffix,
            companionAudioMimeType = companion?.mimeType,
            message = "Antri..."
        )
        DownloadService.start(requireContext(), task)
        Toast.makeText(requireContext(), "Download dimulai di background", Toast.LENGTH_SHORT).show()
        dismissAllowingStateLoss()
    }

    @Suppress("UNCHECKED_CAST")
    private fun downloadSelectedAudio(asMp3: Boolean) {
        val options = binding.audioSpinner.tag as? List<AudioOption> ?: return
        val idx = binding.audioSpinner.selectedItemPosition.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        if (options.isEmpty()) return
        val opt = options[idx]
        val url = opt.url ?: return
        val ext = opt.formatSuffix.ifBlank { "m4a" }
        val base = sanitize(videoTitle.ifBlank { "audio" })
        val targetName = if (asMp3) "$base.mp3" else base + "_" + opt.bitrate + "kbps." + ext
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            videoPageUrl = videoUrl,
            title = videoTitle,
            uploader = uploaderName,
            kind = if (asMp3) DownloadKind.AUDIO_MP3 else DownloadKind.AUDIO_ORIGINAL,
            label = opt.label,
            mimeType = if (asMp3) "audio/mpeg" else opt.mimeType,
            formatSuffix = if (asMp3) "mp3" else ext,
            targetName = targetName,
            sourceUrl = url,
            bitrate = opt.bitrate,
            codec = opt.codec,
            audioLocale = opt.locale,
            audioTrackType = opt.trackType,
            sourceFormatSuffix = if (asMp3) ext else "",
            message = "Antri..."
        )
        DownloadService.start(requireContext(), task)
        Toast.makeText(requireContext(), "Download dimulai di background", Toast.LENGTH_SHORT).show()
        dismissAllowingStateLoss()
    }

    private fun sanitize(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim().take(80)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_URL = "url"
        private const val ARG_TITLE = "title"
        private const val ARG_UPLOADER = "uploader"
        private const val ARG_UPLOADER_URL = "uploader_url"

        fun newInstance(url: String, title: String, uploader: String, uploaderUrl: String): DownloadBottomSheet {
            return DownloadBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_URL, url)
                    putString(ARG_TITLE, title)
                    putString(ARG_UPLOADER, uploader)
                    putString(ARG_UPLOADER_URL, uploaderUrl)
                }
            }
        }
    }
}
