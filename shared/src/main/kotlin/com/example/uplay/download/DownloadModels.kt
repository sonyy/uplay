package com.example.uplay.download

import org.json.JSONObject

enum class DownloadKind { VIDEO, AUDIO_ORIGINAL, AUDIO_MP3 }

enum class DownloadState { QUEUED, DOWNLOADING, CONVERTING, PAUSED, COMPLETED, FAILED, CANCELED }

data class DownloadTask(
    val id: String,
    val videoPageUrl: String,
    val title: String,
    val uploader: String,
    val kind: DownloadKind,
    val label: String,
    val mimeType: String,
    val formatSuffix: String,
    val targetName: String,
    var sourceUrl: String = "",
    val bitrate: Int = 0,
    val codec: String? = null,
    val quality: String? = null,
    val height: Int = 0,
    val isVideoOnly: Boolean = false,
    val audioLocale: String? = null,
    val audioTrackType: String? = null,
    var companionAudioUrl: String = "",
    val companionAudioBitrate: Int = 0,
    val companionAudioCodec: String? = null,
    val companionAudioFormatSuffix: String? = null,
    val companionAudioMimeType: String? = null,
    /** Original container the MP3 was converted from (e.g. webm/m4a); empty for plain downloads. */
    val sourceFormatSuffix: String = "",
    var state: DownloadState = DownloadState.QUEUED,
    var bytesDownloaded: Long = 0L,
    var totalBytes: Long = -1L,
    var convertPercent: Int = -1,
    var message: String = "",
    var outputPath: String = "",
    var createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("videoPageUrl", videoPageUrl)
        put("title", title)
        put("uploader", uploader)
        put("kind", kind.name)
        put("label", label)
        put("mimeType", mimeType)
        put("formatSuffix", formatSuffix)
        put("targetName", targetName)
        put("sourceUrl", sourceUrl)
        put("bitrate", bitrate)
        put("codec", codec)
        put("quality", quality)
        put("height", height)
        put("isVideoOnly", isVideoOnly)
        put("audioLocale", audioLocale)
        put("audioTrackType", audioTrackType)
        put("companionAudioUrl", companionAudioUrl)
        put("companionAudioBitrate", companionAudioBitrate)
        put("companionAudioCodec", companionAudioCodec)
        put("companionAudioFormatSuffix", companionAudioFormatSuffix)
        put("companionAudioMimeType", companionAudioMimeType)
        put("sourceFormatSuffix", sourceFormatSuffix)
        put("state", state.name)
        put("bytesDownloaded", bytesDownloaded)
        put("totalBytes", totalBytes)
        put("convertPercent", convertPercent)
        put("message", message)
        put("outputPath", outputPath)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadTask = DownloadTask(
            id = o.optString("id"),
            videoPageUrl = o.optString("videoPageUrl"),
            title = o.optString("title"),
            uploader = o.optString("uploader"),
            kind = runCatching { DownloadKind.valueOf(o.optString("kind")) }.getOrDefault(DownloadKind.AUDIO_MP3),
            label = o.optString("label"),
            mimeType = o.optString("mimeType"),
            formatSuffix = o.optString("formatSuffix"),
            targetName = o.optString("targetName"),
            sourceUrl = o.optString("sourceUrl"),
            bitrate = o.optInt("bitrate", 0),
            codec = o.optString("codec").takeIf { it.isNotBlank() && it != "null" },
            quality = o.optString("quality").takeIf { it.isNotBlank() && it != "null" },
            height = o.optInt("height", 0),
            isVideoOnly = o.optBoolean("isVideoOnly", false),
            sourceFormatSuffix = o.optString("sourceFormatSuffix"),
            audioLocale = o.optString("audioLocale").takeIf { it.isNotBlank() && it != "null" },
            audioTrackType = o.optString("audioTrackType").takeIf { it.isNotBlank() && it != "null" },
            companionAudioUrl = o.optString("companionAudioUrl"),
            companionAudioBitrate = o.optInt("companionAudioBitrate", 0),
            companionAudioCodec = o.optString("companionAudioCodec").takeIf { it.isNotBlank() && it != "null" },
            companionAudioFormatSuffix = o.optString("companionAudioFormatSuffix").takeIf { it.isNotBlank() && it != "null" },
            companionAudioMimeType = o.optString("companionAudioMimeType").takeIf { it.isNotBlank() && it != "null" },
            state = runCatching { DownloadState.valueOf(o.optString("state")) }.getOrDefault(DownloadState.QUEUED),
            bytesDownloaded = o.optLong("bytesDownloaded", 0L),
            totalBytes = o.optLong("totalBytes", -1L),
            convertPercent = o.optInt("convertPercent", -1),
            message = o.optString("message"),
            outputPath = o.optString("outputPath"),
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
        )
    }
}
