package com.spoopify.music.audio

import java.io.File
import java.io.RandomAccessFile

/**
 * Validates progressive MP3 output files before allowing ExoPlayer to open/play.
 * Skips any ID3v2 header so playback never starts on metadata-only bytes and verifies
 * valid MPEG audio frame sync headers exist past the tag boundary.
 */
object Mp3FrameValidator {

    private val MPEG1_L3_BITRATES_KBPS = intArrayOf(
        0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0
    )
    private val MPEG2_L3_BITRATES_KBPS = intArrayOf(
        0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0
    )
    private val MPEG1_SAMPLE_RATES = intArrayOf(44100, 48000, 32000, 0)
    private val MPEG2_SAMPLE_RATES = intArrayOf(22050, 24000, 16000, 0)
    private val MPEG25_SAMPLE_RATES = intArrayOf(11025, 12000, 8000, 0)

    /**
     * Returns the byte offset immediately after an ID3v2 tag at offset 0, or 0 if no ID3v2 header exists.
     */
    fun parseId3v2HeaderSize(file: File): Long {
        if (!file.exists() || !file.canRead() || file.length() < 10L) return 0L
        return runCatching {
            val header = ByteArray(10)
            RandomAccessFile(file, "r").use { raf ->
                val read = raf.read(header, 0, 10)
                if (read < 10) return 0L
            }
            parseId3v2HeaderSize(header, 10)
        }.getOrDefault(0L)
    }

    fun parseId3v2HeaderSize(header: ByteArray, length: Int = header.size): Long {
        if (length < 10) return 0L
        if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
            return 0L
        }
        val b6 = header[6].toInt() and 0xFF
        val b7 = header[7].toInt() and 0xFF
        val b8 = header[8].toInt() and 0xFF
        val b9 = header[9].toInt() and 0xFF
        if ((b6 or b7 or b8 or b9) and 0x80 != 0) return 0L
        val tagSize = ((b6 and 0x7F) shl 21) or
            ((b7 and 0x7F) shl 14) or
            ((b8 and 0x7F) shl 7) or
            (b9 and 0x7F)
        val hasFooter = (header[5].toInt() and 0x10) != 0
        return 10L + tagSize.toLong() + if (hasFooter) 10L else 0L
    }

    fun isValidMpegFrameHeader(b0: Int, b1: Int, b2: Int): Boolean {
        if ((b0 and 0xFF) != 0xFF) return false
        if ((b1 and 0xE0) != 0xE0) return false
        val version = (b1 ushr 3) and 0x03
        val layer = (b1 ushr 1) and 0x03
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        if (version == 1 || layer == 0) return false
        if (bitrateIdx == 0 || bitrateIdx == 15) return false
        if (sampleRateIdx == 3) return false
        return true
    }

    fun estimateFrameSizeBytes(b0: Int, b1: Int, b2: Int): Int? {
        if (!isValidMpegFrameHeader(b0, b1, b2)) return null
        val version = (b1 ushr 3) and 0x03
        val layer = (b1 ushr 1) and 0x03
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        val padding = (b2 ushr 1) and 0x01
        val sampleRate = when (version) {
            3 -> MPEG1_SAMPLE_RATES[sampleRateIdx]
            2 -> MPEG2_SAMPLE_RATES[sampleRateIdx]
            0 -> MPEG25_SAMPLE_RATES[sampleRateIdx]
            else -> 0
        }
        if (sampleRate <= 0) return null
        if (layer == 1) {
            // Layer III (MP3)
            val kbps = if (version == 3) MPEG1_L3_BITRATES_KBPS[bitrateIdx] else MPEG2_L3_BITRATES_KBPS[bitrateIdx]
            if (kbps <= 0) return null
            val coeff = if (version == 3) 144_000 else 72_000
            return ((coeff * kbps) / sampleRate) + padding
        }
        return null
    }

    fun minimumReadyFileSize(file: File, minAudioBytes: Long): Long {
        return parseId3v2HeaderSize(file) + minAudioBytes.coerceAtLeast(0L)
    }

    fun hasId3Header(file: File): Boolean {
        return parseId3v2HeaderSize(file) > 0L
    }

    /**
     * Returns true when [file] contains an optional complete ID3v2 header, at least
     * [minAudioBytes] of audio payload past the tag, and at least one valid MPEG frame header
     * (plus consecutive frame verification when the calculated second frame fits in the probe window).
     */
    fun hasValidMp3Start(
        file: File,
        minAudioBytes: Long = GrowingFileInputStream.MIN_READY_BYTES
    ): Boolean {
        if (!file.exists() || !file.canRead()) return false
        val fileLen = file.length()
        if (fileLen < 16L) return false
        val audioStart = parseId3v2HeaderSize(file)
        if (fileLen < audioStart + minAudioBytes.coerceAtLeast(64L)) return false

        return runCatching {
            val probeLen = minOf(8192L, fileLen - audioStart).toInt()
            if (probeLen < 4) return false
            val buf = ByteArray(probeLen)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(audioStart)
                var totalRead = 0
                while (totalRead < probeLen) {
                    val r = raf.read(buf, totalRead, probeLen - totalRead)
                    if (r <= 0) break
                    totalRead += r
                }
                if (totalRead < 4) return false
                for (i in 0..(totalRead - 4)) {
                    val b0 = buf[i].toInt() and 0xFF
                    val b1 = buf[i + 1].toInt() and 0xFF
                    val b2 = buf[i + 2].toInt() and 0xFF
                    if (!isValidMpegFrameHeader(b0, b1, b2)) continue
                    val frameSize = estimateFrameSizeBytes(b0, b1, b2)
                    if (frameSize != null && frameSize >= 24 && i + frameSize + 3 <= totalRead) {
                        val n0 = buf[i + frameSize].toInt() and 0xFF
                        val n1 = buf[i + frameSize + 1].toInt() and 0xFF
                        val n2 = buf[i + frameSize + 2].toInt() and 0xFF
                        if (!isValidMpegFrameHeader(n0, n1, n2)) {
                            continue
                        }
                    }
                    return true
                }
                false
            }
        }.getOrDefault(false)
    }
}
