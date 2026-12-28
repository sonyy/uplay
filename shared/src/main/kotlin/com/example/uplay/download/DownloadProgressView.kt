package com.example.uplay.download

data class DownloadProgressView(
    val text: String,
    val percent: Int,
    val indeterminate: Boolean,
    val barVisible: Boolean
)

private fun downloadPercentOf(task: DownloadTask): Int =
    if (task.totalBytes > 0) ((task.bytesDownloaded * 100) / task.totalBytes).toInt().coerceIn(0, 100) else -1

fun progressViewFor(task: DownloadTask): DownloadProgressView {
    val dlPct = downloadPercentOf(task)
    return when (task.state) {
        DownloadState.COMPLETED -> DownloadProgressView("Selesai", 100, false, false)
        DownloadState.FAILED -> DownloadProgressView("Gagal: ${task.message.removePrefix("Gagal: ")}", -1, false, false)
        DownloadState.CANCELED -> DownloadProgressView("Dibatalkan", -1, false, false)
        DownloadState.PAUSED -> DownloadProgressView(
            text = if (dlPct >= 0) "Dijeda $dlPct%" else "Dijeda",
            percent = dlPct.coerceAtLeast(0),
            indeterminate = false,
            barVisible = false
        )
        DownloadState.QUEUED -> DownloadProgressView("Menunggu...", 0, false, false)
        DownloadState.DOWNLOADING -> DownloadProgressView(
            text = if (dlPct >= 0) "Mengunduh $dlPct%" else "Mengunduh...",
            percent = dlPct.coerceAtLeast(0),
            indeterminate = dlPct < 0,
            barVisible = true
        )
        DownloadState.CONVERTING -> {
            val cp = task.convertPercent.takeIf { it >= 0 }?.coerceIn(0, 100)
            DownloadProgressView(
                text = if (cp != null) "Mengonversi ke MP3... $cp%" else "Mengonversi ke MP3...",
                percent = cp ?: 0,
                indeterminate = cp == null,
                barVisible = true
            )
        }
    }
}

fun shouldRebindProgress(old: DownloadTask, new: DownloadTask): Boolean =
    old.state != new.state ||
        old.convertPercent != new.convertPercent ||
        downloadPercentOf(old) != downloadPercentOf(new) ||
        old.message != new.message ||
        old.title != new.title ||
        old.uploader != new.uploader ||
        old.sourceFormatSuffix != new.sourceFormatSuffix

fun estimateConvertPercent(
    presentationTimeUs: Long,
    durationUs: Long,
    bitrateBps: Int,
    inputSizeBytes: Long
): Int? {
    val effectiveDurationUs = when {
        durationUs > 0 -> durationUs
        bitrateBps > 0 && inputSizeBytes > 0 -> inputSizeBytes * 8_000_000L / bitrateBps
        else -> -1L
    }
    if (effectiveDurationUs <= 0L || presentationTimeUs < 0L) return null
    return ((presentationTimeUs * 100L) / effectiveDurationUs).toInt().coerceIn(0, 99)
}
