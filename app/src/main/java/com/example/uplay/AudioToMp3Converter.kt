package com.example.uplay

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import com.example.uplay.download.SaveFolder
import com.example.uplay.download.estimateConvertPercent
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Decodes an audio file (m4a/webm/opus/aac) using Android MediaCodec
 * and encodes to MP3 using jump3r (pure Java LAME port). No external services.
 */
object AudioToMp3Converter {

    fun extensionOf(source: String?): String {
        if (source.isNullOrBlank()) return ""
        val name = source.substringAfterLast('/').substringAfterLast('\\')
        val ext = name.substringAfterLast('.', "").lowercase().trim()
        return if (ext.isNotBlank() && ext.length <= 6 && ext != name.lowercase()) ext else ""
    }

    fun isMp3(source: String?): Boolean = extensionOf(source) == "mp3"

    data class Progress(val percent: Int, val message: String)

    fun convertToMp3(
        context: Context,
        inputUri: Uri,
        outputDisplayName: String,
        bitrateKbps: Int = 192,
        onProgress: (Progress) -> Unit,
        save: ((tmpFile: File, displayBase: String) -> File)? = null
    ): File {
        onProgress(Progress(1, "Menyiapkan file lokal..."))
        val tmpIn = File(context.cacheDir, "conv_in_${System.nanoTime()}.bin")
        context.contentResolver.openInputStream(inputUri)?.use { inp ->
            tmpIn.outputStream().use { out -> inp.copyTo(out) }
        } ?: throw IllegalArgumentException("Tidak bisa membaca file sumber")
        if (!tmpIn.exists() || tmpIn.length() <= 0L) {
            tmpIn.delete()
            throw IllegalArgumentException("File sumber kosong")
        }
        return try {
            convertToMp3(context, tmpIn, outputDisplayName, bitrateKbps, onProgress, save)
        } finally {
            runCatching { tmpIn.delete() }
        }
    }

    fun convertToMp3(
        context: Context,
        inputFile: File,
        outputDisplayName: String,
        bitrateKbps: Int = 192,
        onProgress: (Progress) -> Unit,
        save: ((tmpFile: File, displayBase: String) -> File)? = null
    ): File {
        onProgress(Progress(1, "Menyiapkan decoder..."))

        val extractor = MediaExtractor()
        extractor.setDataSource(inputFile.absolutePath)

        var audioTrackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                format = f
                break
            }
        }
        if (audioTrackIndex < 0 || format == null) {
            extractor.release()
            throw IllegalArgumentException("Tidak ada audio track dalam file")
        }

        extractor.selectTrack(audioTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
        val bitrateBps = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) format.getInteger(MediaFormat.KEY_BIT_RATE) else 0

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val safeBase = outputDisplayName.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").trim().take(80).ifBlank { "audio" }
        val tmpOut = File(context.cacheDir, "mp3_${System.nanoTime()}_$safeBase.tmp.mp3")
        val mp3Out = BufferedOutputStream(FileOutputStream(tmpOut), 256 * 1024)

        val encoder = JavaLameBridge(channels, sampleRate, bitrateKbps)

        val bufferInfo = MediaCodec.BufferInfo()
        var sawInputEOS = false
        var sawOutputEOS = false

        return try {
            while (!sawOutputEOS) {
                if (!sawInputEOS) {
                    val inputBufIndex = codec.dequeueInputBuffer(10_000)
                    if (inputBufIndex >= 0) {
                        val inputBuf = codec.getInputBuffer(inputBufIndex)!!
                        val sampleSize = extractor.readSampleData(inputBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inputBufIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEOS = true
                        } else {
                            val presentationTimeUs = extractor.sampleTime
                            codec.queueInputBuffer(inputBufIndex, 0, sampleSize, presentationTimeUs, 0)
                            extractor.advance()
                        }
                    }
                }

                val outputBufIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputBufIndex >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outputBufIndex)
                        if (bufferInfo.size > 0 && outBuf != null) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = java.nio.ByteBuffer.allocateDirect(outBuf.remaining())
                            chunk.put(outBuf)
                            chunk.flip()

                            val mp3Bytes = encoder.encodePcm(chunk)
                            if (mp3Bytes.isNotEmpty()) mp3Out.write(mp3Bytes)

                            estimateConvertPercent(bufferInfo.presentationTimeUs, durationUs, bitrateBps, inputFile.length())?.let { pct ->
                                val p = pct.coerceIn(1, 99)
                                onProgress(Progress(p, "Mengonversi ke MP3... $p%"))
                            }
                        }
                        codec.releaseOutputBuffer(outputBufIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEOS = true
                        }
                    }
                    outputBufIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    outputBufIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                }
            }

            val tail = encoder.flush()
            if (tail.isNotEmpty()) mp3Out.write(tail)
            mp3Out.flush()

            onProgress(Progress(99, "Menyimpan..."))
            val saved = save?.invoke(tmpOut, safeBase)
                ?: saveToDownloads(context, tmpOut, safeBase)
            onProgress(Progress(100, "Selesai"))
            saved
        } finally {
            try { mp3Out.close() } catch (_: Exception) {}
            runCatching { encoder.close() }
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
            runCatching { if (tmpOut.exists()) tmpOut.delete() }
        }
    }

    private fun saveToDownloads(context: Context, src: File, displayBase: String): File {
        if (!src.exists() || src.length() <= 0L) {
            throw IllegalStateException("File MP3 sementara kosong")
        }
        val safeName = if (displayBase.endsWith(".mp3", true)) displayBase else "$displayBase.mp3"
        return SaveFolder.write(context, src, safeName, "audio/mpeg")
    }

    private fun resolveDisplayName(resolver: android.content.ContentResolver, uri: android.net.Uri): String? {
        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
            val idx = c.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) return c.getString(idx)
        }
        return null
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }
}

/**
 * Minimal bridge around jump3r LameEncoder.
 * jump3r LameEncoder API (byte-oriented):
 *   constructor(AudioFormat, bitrateKbps, channelMode, quality, vbr)
 *   encodeBuffer(byte[] pcm, int offset, int length, byte[] mp3Out): Int
 *   encodeFinish(byte[] mp3Out): Int
 *   close()
 */
class JavaLameBridge(channels: Int, sampleRate: Int, bitrateKbps: Int) {
    private val encoder: de.sciss.jump3r.lowlevel.LameEncoder
    private val mp3Buffer: ByteArray

    init {
        val audioFormat = javax.sound.sampled.AudioFormat(
            sampleRate.toFloat(),
            16,
            channels,
            true,
            false // little endian PCM from Android decoder
        )
        encoder = de.sciss.jump3r.lowlevel.LameEncoder(
            audioFormat,
            bitrateKbps,
            de.sciss.jump3r.lowlevel.LameEncoder.CHANNEL_MODE_AUTO,
            de.sciss.jump3r.lowlevel.LameEncoder.QUALITY_MIDDLE,
            false
        )
        val bufSize = try { encoder.getPCMBufferSize() } catch (_: Throwable) { 8192 }
        mp3Buffer = ByteArray((bufSize.coerceAtLeast(8192)) * 2 + 7200)
    }

    fun encodePcm(pcmBytes: ByteArray): ByteArray {
        if (pcmBytes.isEmpty()) return ByteArray(0)
        val outLen = encoder.encodeBuffer(pcmBytes, 0, pcmBytes.size, mp3Buffer)
        return if (outLen > 0) mp3Buffer.copyOf(outLen) else ByteArray(0)
    }

    fun encodePcm(chunk: java.nio.ByteBuffer): ByteArray {
        if (chunk.remaining() <= 0) return ByteArray(0)
        val bytes = ByteArray(chunk.remaining())
        chunk.get(bytes)
        val outLen = encoder.encodeBuffer(bytes, 0, bytes.size, mp3Buffer)
        return if (outLen > 0) mp3Buffer.copyOf(outLen) else ByteArray(0)
    }

    fun flush(): ByteArray {
        return try {
            val outLen = encoder.encodeFinish(mp3Buffer)
            if (outLen > 0) mp3Buffer.copyOf(outLen) else ByteArray(0)
        } catch (_: Throwable) {
            ByteArray(0)
        } finally {
            close()
        }
    }

    fun close() {
        try { encoder.close() } catch (_: Throwable) {}
    }
}
