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
    private var localUriArg: String = ""
    private var localPathArg: String = ""
    private var formatSuffixArg: String = ""

    private var bundle: StreamBundle? = null
    private var convertingLocal = false
    private var audioSelectionWatcher: android.widget.AdapterView.OnItemSelectedListener? = null
    private enum class LocalSheetMode { REMOTE, LOCAL_CONVERT, LOCAL_ALREADY_MP3 }

    private fun resolvedLocalUri(): String? = when {
        localUriArg.isNotBlank() -> localUriArg
        videoUrl.startsWith("content://") || videoUrl.startsWith("file://") -> videoUrl
        else -> null
    }

    private fun resolvedLocalPathFile(): java.io.File? {
        val p = localPathArg.takeIf { it.isNotBlank() } ?: return null
        val f = java.io.File(p)
        return if (f.exists() && f.canRead() && f.length() > 0L) f else null
    }

    private fun isLocalEntry(): Boolean =
        resolvedLocalUri() != null || resolvedLocalPathFile() != null ||
            localPathArg.isNotBlank() && java.io.File(localPathArg).exists()

    private fun localExtension(): String {
        val candidates = listOf(
            formatSuffixArg,
            AudioToMp3Converter.extensionOf(localPathArg),
            AudioToMp3Converter.extensionOf(resolvedLocalUri().orEmpty()),
            AudioToMp3Converter.extensionOf(videoTitle),
            AudioToMp3Converter.extensionOf(videoUrl)
        )
        return candidates.firstOrNull { it.isNotBlank() }?.lowercase().orEmpty()
    }

    private fun isLocalMp3(): Boolean = localExtension() == "mp3"

    private fun localMode(): LocalSheetMode = when {
        !isLocalEntry() -> LocalSheetMode.REMOTE
        isLocalMp3() -> LocalSheetMode.LOCAL_ALREADY_MP3
        else -> LocalSheetMode.LOCAL_CONVERT
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            videoUrl = it.getString(ARG_URL, "")
            videoTitle = it.getString(ARG_TITLE, "")
            uploaderName = it.getString(ARG_UPLOADER, "")
            uploaderUrl = it.getString(ARG_UPLOADER_URL, "")
            localUriArg = it.getString(ARG_LOCAL_URI, "")
            localPathArg = it.getString(ARG_LOCAL_PATH, "")
            formatSuffixArg = it.getString(ARG_FORMAT_SUFFIX, "")
        }
        // ponytail: PlaylistActivity (unowned here) still passes only url/title/uploader;
        // recover local pointers from the store by videoUrl until it forwards them like
        // MainActivity does, or until the sheet is launched from elsewhere.
        if (isLocalEntry().not() && (localUriArg.isBlank() && localPathArg.isBlank())) {
            val ctx = context ?: return
            val found = PlaylistStore.playlists(ctx).asSequence()
                .flatMap { it.entries.asSequence() }
                .firstOrNull { e ->
                    e.videoUrl == videoUrl ||
                        (!e.localUri.isNullOrBlank() && (e.localUri == videoUrl || e.videoUrl == videoUrl)) ||
                        (!e.localPath.isNullOrBlank() && e.localPath == videoUrl)
                }
            if (found != null) {
                if (found.localUri != null) localUriArg = found.localUri.orEmpty()
                if (found.localPath != null) localPathArg = found.localPath.orEmpty()
                if (localExtension().isEmpty()) formatSuffixArg = found.formatSuffix.orEmpty()
                if (found.formatSuffix != null && formatSuffixArg.isBlank()) formatSuffixArg = found.formatSuffix.orEmpty()
            }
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
        binding.btnConvertLocalMp3.setOnClickListener { convertLocalFileToMp3() }
        binding.btnOpenLocalFile.setOnClickListener { openLocalFile() }
        audioSelectionWatcher = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = updateFileNamePreview()
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        binding.audioSpinner.onItemSelectedListener = audioSelectionWatcher
        val isMp3 = isLocalMp3()
        binding.localStatusText.text = when (localMode()) {
            LocalSheetMode.LOCAL_ALREADY_MP3 -> "File ini sudah MP3 — tidak perlu diunduh ulang."
            LocalSheetMode.LOCAL_CONVERT -> "File lokal (.${localExtension().ifBlank { "lain" }}). Convert sekarang ke MP3."
            LocalSheetMode.REMOTE -> ""
        }
        binding.btnConvertLocalMp3.apply {
            isEnabled = !isMp3 && !convertingLocal
            alpha = if (isMp3) 0.45f else 1f
            text = if (isMp3) "Sudah MP3" else "Convert MP3"
        }
        binding.localConvertContainer.visibility = if (isLocalEntry()) View.VISIBLE else View.GONE
        bindLocalChrome()
        updateFileNamePreview()

        loadStreams()
    }

    private fun bindLocalChrome() {
        val binding = _binding ?: return
        val mode = localMode()
        if (mode == LocalSheetMode.REMOTE) return
        binding.localConvertContainer.visibility = View.VISIBLE
        binding.videoSpinner.visibility = View.GONE
        binding.btnDownloadVideo.visibility = View.GONE
        binding.audioSpinner.visibility = View.GONE
        binding.btnDownloadAudio.visibility = View.GONE
        binding.btnDownloadAudioOriginal.visibility = View.GONE
        binding.btnCopyLink.visibility = View.GONE
        binding.btnDownloadAudio.isEnabled = false
        binding.btnDownloadAudioOriginal.isEnabled = false
    }

    private fun loadStreams() {
        if (localMode() != LocalSheetMode.REMOTE) {
            val b = _binding ?: return
            b.progress.visibility = View.GONE
            b.optionsContainer.visibility = View.VISIBLE
            b.errorText.visibility = View.GONE
            bindLocalOptions()
            return
        }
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

    private fun bindLocalOptions() {
        val binding = _binding ?: return
        binding.optionsContainer.visibility = View.VISIBLE
        val mode = localMode()
        binding.infoText.text = if (mode == LocalSheetMode.LOCAL_ALREADY_MP3) {
            "File lokal sudah MP3. Unduh ulang tidak diperlukan — buka file langsung.\nHasil convert akan disimpan sebagai ${previewLocalMp3Name()}."
        } else {
            "Convert file lokal ke MP3 (lokal, tanpa layanan eksternal).\nFile sumber tidak diubah.\nHasil tersimpan sebagai ${previewLocalMp3Name()} di lokasi simpan Settings atau folder playlist terkait."
        }
        updateFileNamePreview()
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
        updateFileNamePreview()
    }

    private fun previewLocalMp3Name(): String {
        val base = sanitize(videoTitle.ifBlank { "audio" })
        val withoutExt = if (localExtension().isNotBlank() && base.lowercase().endsWith(".${localExtension()}")) {
            base.dropLast(localExtension().length + 1)
        } else base
        return "$withoutExt.mp3"
    }

    private fun updateFileNamePreview() {
        val binding = _binding ?: return
        if (localMode() != LocalSheetMode.REMOTE) {
            binding.tvFileNamePreview.text = "File hasil: ${previewLocalMp3Name()}"
            binding.tvFileNamePreview.visibility = View.VISIBLE
            return
        }
        val audioOptions = binding.audioSpinner.tag as? List<AudioOption>
        val idx = binding.audioSpinner.selectedItemPosition
        val opt = audioOptions?.getOrNull(idx)
        val base = sanitize(videoTitle.ifBlank { "audio" })
        val name = when {
            opt != null -> "$base.mp3 (MP3) • ${base}_${opt.bitrate}kbps.${opt.formatSuffix.ifBlank { "m4a" }} (asli)"
            else -> "$base.mp3"
        }
        binding.tvFileNamePreview.text = "File hasil: $name"
        binding.tvFileNamePreview.visibility = View.VISIBLE
    }

    private fun openLocalFile() {
        val ctx = context ?: return
        val pathFile = resolvedLocalPathFile()
        try {
            if (pathFile != null) {
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", pathFile)
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "audio/*")
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (intent.resolveActivity(ctx.packageManager) == null) {
                    Toast.makeText(ctx, "Tidak ada aplikasi untuk membuka file ini", Toast.LENGTH_SHORT).show()
                    return
                }
                startActivity(intent)
                return
            }
            val uriStr = resolvedLocalUri() ?: return
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(android.net.Uri.parse(uriStr), "audio/*")
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (intent.resolveActivity(ctx.packageManager) == null) {
                Toast.makeText(ctx, "Tidak ada aplikasi untuk membuka file ini", Toast.LENGTH_SHORT).show()
                return
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(ctx, "File tidak bisa dibuka", Toast.LENGTH_SHORT).show()
        }
    }

    private fun convertLocalFileToMp3() {
        if (convertingLocal) return
        if (isLocalMp3()) {
            Toast.makeText(requireContext(), "File ini sudah MP3", Toast.LENGTH_SHORT).show()
            return
        }
        val ctx = requireContext()
        val app = ctx.applicationContext
        convertingLocal = true
        val binding = _binding ?: return
        binding.btnConvertLocalMp3.isEnabled = false
        binding.btnConvertLocalMp3.text = "Mengonversi..."
        binding.localStatusText.text = "Menyiapkan file lokal..."

        val srcUriStr = resolvedLocalUri()
        val srcPathFile = resolvedLocalPathFile()

        val destinationSaver: (java.io.File, String) -> java.io.File = { tmpFile, displayBase ->
            val safeName = if (displayBase.endsWith(".mp3", true)) displayBase else "$displayBase.mp3"
            val linked = PlaylistStore.playlists(app)
                .firstOrNull { pl ->
                    audioDownloadDestination(pl) == AudioDownloadDestination.PLAYLIST_FOLDER &&
                        pl.entries.any { it.videoUrl == videoUrl }
                }
            val treeUriStr = linked?.sourceUri?.takeIf { it.isNotBlank() }
            if (treeUriStr != null) {
                val written = com.example.uplay.download.SaveFolder.writeToTree(
                    app, android.net.Uri.parse(treeUriStr), tmpFile, safeName, "audio/mpeg", linked.sourceDocId
                )
                java.io.File(written)
            } else {
                com.example.uplay.download.SaveFolder.write(app, tmpFile, safeName, "audio/mpeg")
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val saved: java.io.File = withContext(Dispatchers.IO) {
                    if (srcPathFile != null) {
                        AudioToMp3Converter.convertToMp3(
                            app, srcPathFile, sanitize(videoTitle.ifBlank { "audio" }),
                            bitrateKbps = 192,
                            onProgress = { p ->
                                binding.localStatusText.post {
                                    binding.localStatusText.text = p.message
                                }
                            },
                            save = destinationSaver
                        )
                    } else if (!srcUriStr.isNullOrBlank()) {
                        AudioToMp3Converter.convertToMp3(
                            app, android.net.Uri.parse(srcUriStr), sanitize(videoTitle.ifBlank { "audio" }),
                            bitrateKbps = 192,
                            onProgress = { p ->
                                binding.localStatusText.post {
                                    binding.localStatusText.text = p.message
                                }
                            },
                            save = destinationSaver
                        )
                    } else {
                        throw IllegalArgumentException("Sumber file lokal tidak ditemukan")
                    }
                }
                binding.localStatusText.text = "Selesai: ${saved.name}"
                Toast.makeText(ctx, "MP3 tersimpan: ${saved.name}", Toast.LENGTH_LONG).show()
                runCatching {
                    val refUrl = videoUrl
                    if (refUrl.isNotBlank()) {
                        PlaylistStore.updateLocalPath(app, refUrl, saved.absolutePath)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                binding.localStatusText.text = "Gagal convert: ${e.message}"
                Toast.makeText(ctx, "Convert gagal: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                convertingLocal = false
                _binding?.let {
                    it.btnConvertLocalMp3.isEnabled = !isLocalMp3()
                    it.btnConvertLocalMp3.text = if (isLocalMp3()) "Sudah MP3" else "Convert MP3"
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun copyLink() {
        val ctx = context ?: return
        val link = com.example.uplay.extractor.YoutubeLinks.watchUrl(videoUrl) ?: videoUrl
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
        private const val ARG_LOCAL_URI = "local_uri"
        private const val ARG_LOCAL_PATH = "local_path"
        private const val ARG_FORMAT_SUFFIX = "format_suffix"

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

        fun newInstance(
            url: String,
            title: String,
            uploader: String,
            uploaderUrl: String,
            localUri: String = "",
            localPath: String = "",
            formatSuffix: String = ""
        ): DownloadBottomSheet {
            return DownloadBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_URL, url)
                    putString(ARG_TITLE, title)
                    putString(ARG_UPLOADER, uploader)
                    putString(ARG_UPLOADER_URL, uploaderUrl)
                    putString(ARG_LOCAL_URI, localUri)
                    putString(ARG_LOCAL_PATH, localPath)
                    putString(ARG_FORMAT_SUFFIX, formatSuffix)
                }
            }
        }

        fun newInstance(entry: PlaylistEntry): DownloadBottomSheet {
            return newInstance(
                url = entry.videoUrl,
                title = entry.title,
                uploader = entry.uploader,
                uploaderUrl = "",
                localUri = entry.localUri.orEmpty(),
                localPath = entry.localPath.orEmpty(),
                formatSuffix = entry.formatSuffix.orEmpty()
            )
        }
    }
}
