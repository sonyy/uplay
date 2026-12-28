package com.example.uplay.extractor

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
import org.json.JSONArray
import org.json.JSONObject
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

    const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var initialized = false

    fun init() {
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

    fun resolveVideo(videoUrl: String): VideoItem {
        val info = StreamInfo.getInfo(service, videoUrl)
        val thumb = info.thumbnails.maxByOrNull { it.height }?.url ?: info.thumbnails.lastOrNull()?.url
        return VideoItem(
            name = info.name ?: "(untitled)",
            url = info.url,
            thumbnailUrl = thumb,
            uploaderName = info.uploaderName ?: "",
            uploaderUrl = info.uploaderUrl ?: "",
            uploaderAvatarUrl = null,
            durationSeconds = info.duration,
            viewCount = info.viewCount,
            textualUploadDate = info.textualUploadDate?.toString()
        )
    }

    fun getRelatedVideos(videoUrl: String): List<VideoItem> {
        return try {
            val info = StreamInfo.getInfo(service, videoUrl)
            info.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideoItem() }
        } catch (_: Exception) {
            emptyList()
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
        val primary = try {
            newPipeStream(videoUrl)
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            if (!isTransientStreamFailure(message)) throw e
            return fallbackStream(videoUrl) ?: throw e
        }
        // A video that only comes back as a low/blurry preview is still a failure for
        // playback: try the fallback instances for the full streams first.
        val hasVideo = primary.progressiveVideos.isNotEmpty() || primary.videoOnly.isNotEmpty()
        if (!hasVideo) {
            fallbackStream(videoUrl)?.let { fb ->
                if (fb.progressiveVideos.isNotEmpty() || fb.videoOnly.isNotEmpty()) return fb
            }
            return primary
        }
        // Primary has video but no subtitles: borrow them from a fallback instance.
        if (primary.subtitles.isEmpty()) {
            fallbackStream(videoUrl)?.let { fb ->
                if (fb.subtitles.isNotEmpty()) return primary.copy(subtitles = fb.subtitles)
            }
        }
        return primary
    }

    fun getAudioStream(videoUrl: String): StreamBundle {
        val primary = try {
            newPipeStream(videoUrl)
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            if (!isTransientStreamFailure(message)) throw e
            return fallbackAudioOnly(videoUrl) ?: throw e
        }
        if (primary.audios.isNotEmpty()) return primary
        return fallbackAudioOnly(videoUrl) ?: primary
    }

    private fun fallbackAudioOnly(videoUrl: String): StreamBundle? {
        val fb = fallbackStream(videoUrl) ?: return null
        return fb.takeIf { it.audios.isNotEmpty() }
    }

    private fun newPipeStream(videoUrl: String): StreamBundle {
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
        val subtitles = info.subtitles
            .filter { it.content.isNotBlank() }
            .map { stream ->
                SubtitleOption(
                    label = stream.displayLanguageName ?: stream.name ?: "Subtitle",
                    url = stream.content,
                    languageCode = stream.languageTag,
                    mimeType = stream.format?.mimeType ?: "application/ttml+xml"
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
            audios = audio,
            subtitles = subtitles
        )
    }

    private fun fallbackStream(videoUrl: String): StreamBundle? {
        val videoId = extractVideoId(videoUrl) ?: return null
        for (base in PIPED_INSTANCES) {
            val root = runCatching {
                JSONObject(fetchJsonText("$base/streams/$videoId") ?: return@runCatching null)
            }.getOrNull() ?: continue
            val audios = parsePipedAudios(root)
            val (progressive, videoOnly) = parsePipedVideos(root)
            val subs = parsePipedSubtitles(root)
            if (audios.isNotEmpty() || progressive.isNotEmpty() || videoOnly.isNotEmpty()) {
                return StreamBundle(
                    id = videoId,
                    title = "",
                    url = videoUrl,
                    thumbnailUrl = null,
                    uploaderName = "",
                    uploaderUrl = "",
                    uploaderAvatar = null,
                    durationSeconds = 0,
                    viewCount = 0,
                    progressiveVideos = progressive,
                    videoOnly = videoOnly,
                    audios = audios.sortedByDescending { it.bitrate },
                    subtitles = subs
                )
            }
        }
        for (base in INVIDIOUS_INSTANCES) {
            val root = runCatching {
                JSONObject(fetchJsonText("$base/api/v1/videos/$videoId?local=true") ?: return@runCatching null)
            }.getOrNull() ?: continue
            val audios = parseInvidiousAudios(root, base)
            val (progressive, videoOnly) = parseInvidiousVideos(root, base)
            val subs = parseInvidiousSubtitles(root, base)
            if (audios.isNotEmpty() || progressive.isNotEmpty() || videoOnly.isNotEmpty()) {
                return StreamBundle(
                    id = videoId,
                    title = "",
                    url = videoUrl,
                    thumbnailUrl = null,
                    uploaderName = "",
                    uploaderUrl = "",
                    uploaderAvatar = null,
                    durationSeconds = 0,
                    viewCount = 0,
                    progressiveVideos = progressive,
                    videoOnly = videoOnly,
                    audios = audios.sortedByDescending { it.bitrate },
                    subtitles = subs
                )
            }
        }
        return null
    }

    private fun fetchJsonText(url: String): String? {
        val req = okhttp3.Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", UA)
            .get()
            .build()
        return client.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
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

// ponytail: public fallback instances; if they die, NewPipe path stays primary.
private val PIPED_INSTANCES = listOf(
    "https://api.piped.private.coffee", "https://pipedapi.reallyaweso.me",
    "https://pipedapi.kavin.rocks", "https://piped.video"
)
private val INVIDIOUS_INSTANCES = listOf(
    "https://inv.nadeko.net", "https://invidious.privacyredirect.com"
)

private fun extractVideoId(videoUrl: String): String? {
    val patterns = listOf("v=", "/shorts/", "/embed/", "/live/", "youtu.be/")
    for (p in patterns) {
        val i = videoUrl.indexOf(p)
        if (i >= 0) {
            val id = videoUrl.substring(i + p.length).takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' }
            if (id.length == 11) return id
        }
    }
    return null
}

fun parsePipedSubtitles(root: JSONObject): List<SubtitleOption> {
    val arr = root.optJSONArray("subtitles") ?: return emptyList()
    val out = ArrayList<SubtitleOption>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val url = o.optString("url").takeIf { it.isNotBlank() } ?: continue
        val mime = o.optString("mimeType").ifBlank { "application/ttml+xml" }
        val label = o.optString("name").ifBlank { o.optString("code").ifBlank { "Subtitle" } }
        val code = o.optString("code").ifBlank { null }
        out.add(SubtitleOption(label = label, url = url, languageCode = code, mimeType = mime))
    }
    return out
}

fun parseInvidiousSubtitles(root: JSONObject, base: String): List<SubtitleOption> {
    val arr = root.optJSONArray("captions") ?: return emptyList()
    val out = ArrayList<SubtitleOption>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        var url = o.optString("url").takeIf { it.isNotBlank() } ?: continue
        if (url.startsWith("/")) url = base.trimEnd('/') + url
        val label = o.optString("label").ifBlank { o.optString("languageCode").ifBlank { "Subtitle" } }
        val code = o.optString("languageCode").ifBlank { null }
        out.add(SubtitleOption(label = label, url = url, languageCode = code))
    }
    return out
}

internal fun parsePipedAudios(root: JSONObject): List<AudioOption> {
    val arr = root.optJSONArray("audioStreams") ?: return emptyList()
    val out = ArrayList<AudioOption>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val url = o.optString("url").takeIf { it.isNotBlank() } ?: continue
        val mime = o.optString("mimeType")
        val fmt = o.optString("format").lowercase().ifBlank { mime.substringAfter('/', "") }
        out.add(
            AudioOption(
                label = buildAudioLabel(o.optInt("bitrate"), fmt, o.optString("codec").ifBlank { null }, null, null, null),
                url = url, formatSuffix = fmt, mimeType = mime,
                bitrate = o.optInt("bitrate"), codec = o.optString("codec").ifBlank { null },
                locale = o.optString("language").ifBlank { null }
            )
        )
    }
    return out
}

fun parsePipedVideos(root: JSONObject): Pair<List<VideoOption>, List<VideoOption>> {
    fun parse(key: String, videoOnly: Boolean): List<VideoOption> {
        val arr = root.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<VideoOption>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").takeIf { it.isNotBlank() } ?: continue
            val mime = o.optString("mimeType")
            val fmt = o.optString("format").lowercase().ifBlank { mime.substringAfter('/', "") }
            // Some instances backfill height=0 and only carry it in the quality label.
            val height = o.optInt("width").takeIf { it > 0 }?.let { w ->
                o.optInt("height").takeIf { it > 0 } ?: (w * 9 / 16)
            } ?: o.optInt("height").takeIf { it > 0 }
                ?: o.optString("quality").filter { it.isDigit() }.toIntOrNull()
                ?: continue
            val quality = o.optString("quality").ifBlank { "${height}p" }
            out.add(
                VideoOption(
                    label = quality, url = url, formatSuffix = fmt, mimeType = mime,
                    quality = quality, height = height, isVideoOnly = videoOnly
                )
            )
        }
        return out
    }
    return parse("videoStreams", false) to parse("videoStreams", true)
}

internal fun parseInvidiousVideos(root: JSONObject, base: String): Pair<List<VideoOption>, List<VideoOption>> {
    val arr = root.optJSONArray("adaptiveFormats") ?: return emptyList<VideoOption>() to emptyList()
    val formats = root.optJSONArray("formatStreams")
    val progressive = ArrayList<VideoOption>()
    val videoOnly = ArrayList<VideoOption>()
    fun add(o: JSONObject, target: MutableList<VideoOption>) {
        val mime = o.optString("type")
        var url = o.optString("url").takeIf { it.isNotBlank() } ?: return
        if (url.startsWith("/")) url = base.trimEnd('/') + url
        val height = o.optInt("resolution").takeIf { it > 0 }
            ?: o.optString("qualityLabel").filter { it.isDigit() }.toIntOrNull()
            ?: return
        val quality = o.optString("qualityLabel").ifBlank { "${height}p" }
        target.add(
            VideoOption(
                label = quality, url = url,
                formatSuffix = mime.substringAfter('/', "").substringBefore(';'),
                mimeType = mime, quality = quality, height = height,
                isVideoOnly = target === videoOnly
            )
        )
    }
    if (formats != null) for (i in 0 until formats.length()) formats.optJSONObject(i)?.let { add(it, progressive) }
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val mime = o.optString("type")
        if (mime.startsWith("video/")) add(o, videoOnly)
    }
    return progressive to videoOnly
}

internal fun parseInvidiousAudios(root: JSONObject, base: String): List<AudioOption> {
    val arr = root.optJSONArray("adaptiveFormats") ?: return emptyList()
    val out = ArrayList<AudioOption>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val mime = o.optString("type")
        if (!mime.startsWith("audio/")) continue
        var url = o.optString("url").takeIf { it.isNotBlank() } ?: continue
        if (url.startsWith("/")) url = base.trimEnd('/') + url
        val fmt = mime.substringAfter('/', "").substringBefore(';')
        val bitrate = o.optInt("bitrate")
        out.add(
            AudioOption(
                label = buildAudioLabel(bitrate, fmt, null, null, null, null),
                url = url, formatSuffix = fmt, mimeType = mime, bitrate = bitrate, codec = null
            )
        )
    }
    return out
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

fun isTransientStreamFailure(message: String?): Boolean {
    val m = message?.uppercase() ?: return true
    if (m.contains("PRIVATE") || m.contains("PAID VIDEO") || m.contains("AGE-RESTRICTED") ||
        m.contains("AGE RESTRICTED") || m.contains("MEMBERS ONLY") || m.contains("ONLY AVAILABLE FOR MEMBERS")) return false
    if (m.contains("UNPLAYABLE")) return true
    if (m.contains("LOGIN_REQUIRED")) return true
    if (m.contains("NOT A BOT")) return true
    if (m.contains("VISIONOS PLAYER RESPONSE IS NOT VALID")) return true
    return true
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

data class SubtitleOption(
    val label: String,
    val url: String,
    val languageCode: String?,
    val mimeType: String = "application/ttml+xml"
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
    val audios: List<AudioOption>,
    val subtitles: List<SubtitleOption> = emptyList()
)

class OkHttpDownloader(private val client: OkHttpClient) : Downloader() {
    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val builder = okhttp3.Request.Builder().url(url)
        for ((name, headerValues) in headers) {
            for (value in headerValues) builder.addHeader(name, value)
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
