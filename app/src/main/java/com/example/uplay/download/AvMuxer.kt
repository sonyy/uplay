package com.example.uplay.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

// ponytail: stream-copy mux only (no re-encode). Output container follows the VIDEO
// container: mp4 video + audio/mp4 audio -> MPEG_4; webm video + audio/webm (opus/vorbis)
// -> WEBM. Cross-container pairs (e.g. mp4 video + webm audio) are rejected by the caller
// picking a container-matched companion audio; if they reach here we fail loudly instead
// of writing a corrupt file.
// Upgrade path: re-encode to AAC when a compatible companion cannot be found.
object AvMuxer {

    fun muxVideoAudio(videoFile: File, audioFile: File, outFile: File, videoFormatSuffix: String) {
        if (!videoFile.exists() || videoFile.length() == 0L) throw IOException("File video kosong")
        if (!audioFile.exists() || audioFile.length() == 0L) throw IOException("File audio pendamping kosong")

        val outFormat = when (videoFormatSuffix.lowercase()) {
            "mp4", "m4v" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            "webm" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        }

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrack = pickTrack(videoExtractor, videoOnly = true)
                ?: throw IOException("Tidak ada track video di file video")
            val audioTrack = pickTrack(audioExtractor, videoOnly = false)
                ?: throw IOException("Tidak ada track audio di file audio")

            val videoFormat = videoExtractor.getTrackFormat(videoTrack)
            val audioFormat = audioExtractor.getTrackFormat(audioTrack)

            muxer = MediaMuxer(outFile.absolutePath, outFormat)
            val videoOutTrack = muxer.addTrack(videoFormat)
            val audioOutTrack = muxer.addTrack(audioFormat)
            muxer.start()
            started = true

            copyTrack(videoExtractor, muxer, videoTrack, videoOutTrack)
            copyTrack(audioExtractor, muxer, audioTrack, audioOutTrack)

            muxer.stop()
            started = false
            if (!outFile.exists() || outFile.length() == 0L) throw IOException("Hasil mux kosong")
        } catch (e: Exception) {
            if (started) runCatching { muxer?.stop() }
            runCatching { if (outFile.exists()) outFile.delete() }
            throw e
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
            runCatching { muxer?.release() }
        }
    }

    private fun pickTrack(extractor: MediaExtractor, videoOnly: Boolean): Int? {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            val isVideo = mime.startsWith("video/")
            val isAudio = mime.startsWith("audio/")
            if (videoOnly && isVideo) return i
            if (!videoOnly && isAudio) return i
        }
        return null
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        track: Int,
        outTrack: Int
    ) {
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val maxInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else {
            1024 * 1024
        }
        var buffer = ByteBuffer.allocate(maxInputSize.coerceAtLeast(1024 * 1024))
        val bufferInfo = MediaCodec.BufferInfo()
        while (true) {
            buffer.clear()
            var size = try {
                extractor.readSampleData(buffer, 0)
            } catch (_: IllegalArgumentException) {
                -2
            }
            if (size == -2 || size > buffer.capacity()) {
                val needed = if (size > 0) size else buffer.capacity() * 2
                buffer = ByteBuffer.allocate((needed + 64 * 1024).coerceAtLeast(buffer.capacity() * 2))
                buffer.clear()
                size = extractor.readSampleData(buffer, 0)
            }
            if (size < 0) break
            bufferInfo.offset = 0
            bufferInfo.size = size
            bufferInfo.presentationTimeUs = extractor.sampleTime
            bufferInfo.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                MediaCodec.BUFFER_FLAG_SYNC_FRAME
            } else {
                0
            }
            buffer.position(0)
            buffer.limit(size)
            muxer.writeSampleData(outTrack, buffer, bufferInfo)
            extractor.advance()
        }
    }
}
