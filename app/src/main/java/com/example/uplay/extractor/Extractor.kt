package com.example.uplay.extractor

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.TimeUnit

/**
 * Central access point for NewPipeExtractor.
 * Uses direct YouTube extraction (no API key, no paid service).
 */
object Extractor {
    val service: StreamingService = ServiceList.YouTube
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(
                OkHttpDownloader(client),
                Localization("en", "US"),
                ContentCountry("US")
            )
            initialized = true
        }
    }

    fun getSearchSuggestions(query: String): List<String> {
        return try {
            val extractor = service.suggestionExtractor
            extractor.suggestionList(query).take(8)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun search(query: String, page: Page? = null): SearchResultBundle {
        val handler = service.searchQHFactory.fromQuery(
            query,
            listOf(YoutubeSearchQueryHandlerFactory.VIDEOS),
            ""
        )
        if (page == null) {
            val info = SearchInfo.getInfo(service, handler)
            val items = info.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideoItem() }
            return SearchResultBundle(items = items, nextPage = info.nextPage, correctedSearch = info.searchSuggestion)
        } else {
            val info = SearchInfo.getMoreItems(service, handler, page)
            val items = info.items.filterIsInstance<StreamInfoItem>().map { it.toVideoItem() }
            return SearchResultBundle(items = items, nextPage = info.nextPage, correctedSearch = null)
        }
    }

    fun getChannel(channelUrl: String): ChannelBundle {
        val info = ChannelInfo.getInfo(service, channelUrl)

        // Prefer the VIDEOS tab for a proper video list
        val videosTab = info.tabs.firstOrNull { tab ->
            val filters = tab.contentFilters
            filters.contains(org.schabi.newpipe.extractor.channel.tabs.ChannelTabs.VIDEOS) ||
            filters.contains("videos")
        }

        val (items, nextPage) = if (videosTab != null) {
            val tabInfo = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getInfo(service, videosTab)
            val vids = tabInfo.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideoItem() }
            vids to tabInfo.nextPage
        } else {
            // Fallback: try first available tab
            val firstTab = info.tabs.firstOrNull()
            if (firstTab != null) {
                val tabInfo = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getInfo(service, firstTab)
                val vids = tabInfo.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideoItem() }
                Pair(vids, tabInfo.nextPage)
            } else {
                Pair(emptyList(), null)
            }
        }

        return ChannelBundle(
            id = info.id,
            name = info.name,
            url = info.url,
            avatarUrl = info.avatars.maxByOrNull { it.height }?.url ?: info.avatars.lastOrNull()?.url,
            bannerUrl = info.banners.maxByOrNull { it.height }?.url ?: info.banners.lastOrNull()?.url,
            subscriberCount = info.subscriberCount,
            description = info.description,
            items = items,
            nextPage = nextPage,
            videosTabUrl = videosTab?.url
        )
    }

    fun getChannelMore(channelUrl: String, videosTabUrl: String?, page: Page): ChannelBundle {
        val (items, next) = if (!videosTabUrl.isNullOrBlank()) {
            val tabHandler = service.channelTabLHFactory.fromUrl(videosTabUrl)
            val info = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getMoreItems(service, tabHandler, page)
            val vids = info.items.filterIsInstance<StreamInfoItem>().map { it.toVideoItem() }
            vids to info.nextPage
        } else {
            // Fallback: try treating channelUrl as tab
            val tabHandler = service.channelTabLHFactory.fromUrl(channelUrl)
            val info = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getMoreItems(service, tabHandler, page)
            val vids = info.items.filterIsInstance<StreamInfoItem>().map { it.toVideoItem() }
            vids to info.nextPage
        }
        return ChannelBundle(
            id = "",
            name = "",
            url = channelUrl,
            avatarUrl = null,
            bannerUrl = null,
            subscriberCount = -1,
            description = null,
            items = items,
            nextPage = next,
            videosTabUrl = videosTabUrl
        )
    }

    fun getStream(videoUrl: String): StreamBundle {
        val info = StreamInfo.getInfo(service, videoUrl)
        val progressive = info.videoStreams
            .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream> { it.height }.thenByDescending { it.fps })
            .map {
                VideoOption(
                    label = "${it.height}p ${it.format?.name ?: ""}".trim(),
                    url = it.content,
                    formatSuffix = it.format?.suffix ?: "mp4",
                    mimeType = it.format?.mimeType ?: "video/mp4",
                    quality = it.resolution ?: "${it.height}p",
                    height = it.height,
                    isVideoOnly = false
                )
            }
        val videoOnly = info.videoOnlyStreams
            .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream> { it.height }.thenByDescending { it.fps })
            .map {
                VideoOption(
                    label = "${it.height}p ${it.format?.name ?: ""}".trim(),
                    url = it.content,
                    formatSuffix = it.format?.suffix ?: "mp4",
                    mimeType = it.format?.mimeType ?: "video/mp4",
                    quality = it.resolution ?: "${it.height}p",
                    height = it.height,
                    isVideoOnly = true
                )
            }
        val audio = info.audioStreams
            .sortedWith(
                compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> { it.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL }
                    .thenByDescending { it.averageBitrate }
            )
            .map {
                AudioOption(
                    label = buildAudioLabel(
                        bitrate = it.averageBitrate,
                        formatName = it.format?.name,
                        codec = it.codec,
                        locale = it.audioLocale,
                        trackType = it.audioTrackType,
                        trackName = it.audioTrackName
                    ),
                    url = it.content,
                    formatSuffix = it.format?.suffix ?: "m4a",
                    mimeType = it.format?.mimeType ?: "audio/mp4",
                    bitrate = it.averageBitrate,
                    codec = it.codec,
                    locale = it.audioLocale?.toLanguageTag(),
                    trackType = it.audioTrackType?.name,
                    trackName = it.audioTrackName
                )
            }
        return StreamBundle(
            id = info.id,
            title = info.name,
            url = info.url,
            thumbnailUrl = info.thumbnails.maxByOrNull { it.height }?.url ?: info.thumbnails.lastOrNull()?.url,
            uploaderName = info.uploaderName,
            uploaderUrl = info.uploaderUrl,
            uploaderAvatar = info.uploaderAvatars.maxByOrNull { it.height }?.url ?: info.uploaderAvatars.lastOrNull()?.url,
            durationSeconds = info.duration,
            viewCount = info.viewCount,
            progressiveVideos = progressive,
            videoOnly = videoOnly,
            audios = audio
        )
    }

    private fun StreamInfoItem.toVideoItem(): VideoItem {
        val thumb = thumbnails.maxByOrNull { it.height }?.url ?: thumbnails.lastOrNull()?.url
        val uploaderAvatar = uploaderAvatars.maxByOrNull { it.height }?.url ?: uploaderAvatars.lastOrNull()?.url
        return VideoItem(
            name = name ?: "(untitled)",
            url = url,
            thumbnailUrl = thumb,
            uploaderName = uploaderName ?: "",
            uploaderUrl = uploaderUrl ?: "",
            uploaderAvatarUrl = uploaderAvatar,
            durationSeconds = duration,
            viewCount = viewCount,
            textualUploadDate = textualUploadDate?.toString()
        )
    }
}

data class VideoItem(
    val name: String,
    val url: String,
    val thumbnailUrl: String?,
    val uploaderName: String,
    val uploaderUrl: String,
    val uploaderAvatarUrl: String?,
    val durationSeconds: Long,
    val viewCount: Long,
    val textualUploadDate: String?
)

data class SearchResultBundle(
    val items: List<VideoItem>,
    val nextPage: Page?,
    val correctedSearch: String?
)

data class ChannelBundle(
    val id: String,
    val name: String,
    val url: String,
    val avatarUrl: String?,
    val bannerUrl: String?,
    val subscriberCount: Long,
    val description: String?,
    val items: List<VideoItem>,
    val nextPage: Page?,
    val videosTabUrl: String? = null
)

data class VideoOption(
    val label: String,
    val url: String?,
    val formatSuffix: String,
    val mimeType: String,
    val quality: String,
    val height: Int,
    val isVideoOnly: Boolean
)

fun buildAudioLabel(
    bitrate: Int,
    formatName: String?,
    codec: String?,
    locale: java.util.Locale?,
    trackType: org.schabi.newpipe.extractor.stream.AudioTrackType?,
    trackName: String?
): String {
    val lang = locale?.getDisplayLanguage(java.util.Locale.ENGLISH)?.takeIf { it.isNotBlank() }
        ?: trackName?.takeIf { it.isNotBlank() }
    val type = when (trackType) {
        org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL -> "Original"
        org.schabi.newpipe.extractor.stream.AudioTrackType.DUBBED -> "Dubbed"
        org.schabi.newpipe.extractor.stream.AudioTrackType.DESCRIPTIVE -> "Descriptive"
        org.schabi.newpipe.extractor.stream.AudioTrackType.SECONDARY -> "Secondary"
        null -> null
    }
    val parts = mutableListOf<String>()
    parts.add("${bitrate}kbps")
    formatName?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    codec?.takeIf { it.isNotBlank() }?.let { parts.add("($it)") }
    lang?.let { parts.add("- $it") }
    type?.let { parts.add("[$it]") }
    return parts.joinToString(" ").trim()
}

// True when this option is the video's original-language track.
fun AudioOption.isOriginalLanguageTrack(): Boolean = trackType == "ORIGINAL"

// Highest-bitrate ORIGINAL track if present. When no track is explicitly ORIGINAL, prefer tracks
// the extractor could not classify (trackType == null) over ones explicitly marked DUBBED/
// DESCRIPTIVE/SECONDARY, so the bitrate fallback never picks a dub (root cause of wrong audio).
fun preferOriginalLanguage(audios: List<AudioOption>): AudioOption? {
    if (audios.isEmpty()) return null
    val originals = audios.filter { it.isOriginalLanguageTrack() }
    val pool = when {
        originals.isNotEmpty() -> originals
        audios.any { it.trackType == null } -> audios.filter { it.trackType == null }
        else -> audios
    }
    return pool.maxByOrNull { it.bitrate }
}

// Companion audio for a video-only stream: original-language track whose container pairs
// with the video (mp4<->m4a/mp4, webm<->webm). Returns null when no compatible audio exists.
fun isSignedStreamExpired(url: String, nowSec: Long): Boolean {
    val match = Regex("[?&]expire=(\\d+)").find(url) ?: return true
    val expireAt = match.groupValues[1].toLongOrNull() ?: return true
    return nowSec + 300L >= expireAt
}

fun isCachedStreamPlayable(url: String?, nowSec: Long): Boolean {
    if (url.isNullOrBlank()) return false
    val parsed = runCatching { java.net.URL(url) }.getOrNull() ?: return false
    if (parsed.protocol != "http" && parsed.protocol != "https") return false
    return !isSignedStreamExpired(url, nowSec)
}

fun isOfferedVideoFormat(formatSuffix: String): Boolean =
    formatSuffix.equals("webm", ignoreCase = true)

fun isMuxableCompanion(videoFormatSuffix: String, audio: AudioOption): Boolean {
    val v = videoFormatSuffix.lowercase()
    val mime = audio.mimeType.lowercase()
    val codec = (audio.codec ?: "").lowercase()
    return when (v) {
        "mp4", "m4v" -> mime.startsWith("audio/mp4") && !codec.contains("opus")
        "webm" -> mime.startsWith("audio/webm") && (codec.contains("opus") || codec.contains("vorbis"))
        else -> audio.formatSuffix.equals(v, ignoreCase = true)
    }
}

fun pickMuxableCompanionAudio(audios: List<AudioOption>, videoFormatSuffix: String): AudioOption? {
    if (audios.isEmpty()) return null
    val preferred = preferOriginalLanguage(audios)
    if (preferred != null && isMuxableCompanion(videoFormatSuffix, preferred)) return preferred
    return audios.firstOrNull { isMuxableCompanion(videoFormatSuffix, it) }
}

fun pickCompanionAudio(audios: List<AudioOption>, videoFormatSuffix: String): AudioOption? {
    if (audios.isEmpty()) return null
    fun matches(a: AudioOption): Boolean {
        val v = videoFormatSuffix.lowercase()
        val aFmt = a.formatSuffix.lowercase()
        val aMime = a.mimeType.lowercase()
        return when (v) {
            "mp4", "m4v" -> aFmt == "m4a" || aMime.startsWith("audio/mp4")
            "webm" -> aFmt == "webm" || aMime.startsWith("audio/webm")
            else -> aFmt == v
        }
    }
    val preferred = preferOriginalLanguage(audios)
    if (preferred != null && matches(preferred)) return preferred
    return audios.firstOrNull { matches(it) }
}

// Index of the preferred (original-language) option within [audios], -1 if none.
fun preferredOriginalIndex(audios: List<AudioOption>): Int {
    val best = preferOriginalLanguage(audios) ?: return -1
    return audios.indexOfFirst { it === best || (it.url == best.url && it.bitrate == best.bitrate && it.locale == best.locale && it.trackType == best.trackType) }
}

data class AudioOption(
    val label: String,
    val url: String?,
    val formatSuffix: String,
    val mimeType: String,
    val bitrate: Int,
    val codec: String?,
    val locale: String? = null,
    val trackType: String? = null,
    val trackName: String? = null
)

data class StreamBundle(
    val id: String,
    val title: String,
    val url: String,
    val thumbnailUrl: String?,
    val uploaderName: String,
    val uploaderUrl: String,
    val uploaderAvatar: String?,
    val durationSeconds: Long,
    val viewCount: Long,
    val progressiveVideos: List<VideoOption>,
    val videoOnly: List<VideoOption>,
    val audios: List<AudioOption>
)

class OkHttpDownloader(private val client: OkHttpClient) : Downloader() {
    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val builder = okhttp3.Request.Builder().url(url)
        headers.forEach { (name, values) ->
            values.forEach { value -> builder.addHeader(name, value) }
        }

        val body = if (dataToSend != null) {
            dataToSend.toRequestBody(null)
        } else if (method == "POST" || method == "PUT") {
            ByteArray(0).toRequestBody(null)
        } else null

        builder.method(method, body)

        client.newCall(builder.build()).execute().use { resp ->
            val respBody = resp.body?.string()
            // OkHttp3 Response headers to Map<String, List<String>>
            val respHeaders = resp.headers.toMultimap()
            val latestUrl = resp.request.url.toString()
            return Response(
                resp.code,
                resp.message,
                respHeaders,
                respBody,
                latestUrl
            )
        }
    }
}
