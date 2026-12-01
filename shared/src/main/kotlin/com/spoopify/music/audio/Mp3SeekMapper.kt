package com.spoopify.music.audio

/**
 * Maps timestamps <-> byte offsets for progressive MP3 seeking across:
 * - ID3v2 headers (skipped cleanly so metadata bytes do not skew bitrate/offset math)
 * - VBR headers (Xing / Info 100-entry TOC and VBRI cumulative byte TOC)
 * - CBR / proportional size or bitrate estimation
 * - Consecutive MPEG frame header sync verification
 * Also includes [SparseByteRangeTracker] for thread-safe interval tracking.
 */
object Mp3SeekMapper {

    enum class VbrType {
        NONE,
        XING,
        INFO,
        VBRI
    }

    data class ParsedMp3SeekInfo(
        val id3SizeBytes: Long,
        val firstFrameOffset: Long,
        val bitrateKbps: Int,
        val sampleRateHz: Int,
        val samplesPerFrame: Int,
        val frameSizeBytes: Int,
        val vbrType: VbrType,
        val totalFrames: Long,
        val totalBytes: Long,
        val durationMs: Long,
        val xingToc: IntArray? = null,
        val vbriCumulativeOffsets: LongArray? = null
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ParsedMp3SeekInfo) return false
            return id3SizeBytes == other.id3SizeBytes &&
                firstFrameOffset == other.firstFrameOffset &&
                bitrateKbps == other.bitrateKbps &&
                sampleRateHz == other.sampleRateHz &&
                samplesPerFrame == other.samplesPerFrame &&
                frameSizeBytes == other.frameSizeBytes &&
                vbrType == other.vbrType &&
                totalFrames == other.totalFrames &&
                totalBytes == other.totalBytes &&
                durationMs == other.durationMs
        }

        override fun hashCode(): Int {
            var result = id3SizeBytes.hashCode()
            result = 31 * result + firstFrameOffset.hashCode()
            result = 31 * result + bitrateKbps
            result = 31 * result + vbrType.hashCode()
            result = 31 * result + durationMs.hashCode()
            return result
        }
    }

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
     * Parses ID3v2 header, first MPEG frame parameters, and optional Xing/Info/VBRI VBR seek tables.
     */
    fun parseHeader(
        headerBytes: ByteArray,
        knownTotalBytes: Long = -1L,
        fallbackDurationMs: Long = 0L,
        fallbackBitrateKbps: Int = 192
    ): ParsedMp3SeekInfo {
        val safeKbps = fallbackBitrateKbps.coerceIn(8, 320)
        val id3Size = Mp3FrameValidator.parseId3v2HeaderSize(headerBytes, headerBytes.size)
        val scanStart = id3Size.coerceIn(0L, headerBytes.size.toLong()).toInt()
        val firstFrameRel = if (scanStart < headerBytes.size - 4) {
            findValidFrameSyncOffset(headerBytes, scanStart, headerBytes.size - scanStart)
        } else {
            -1
        }

        if (firstFrameRel < 0) {
            return ParsedMp3SeekInfo(
                id3SizeBytes = id3Size,
                firstFrameOffset = id3Size,
                bitrateKbps = safeKbps,
                sampleRateHz = 44100,
                samplesPerFrame = 1152,
                frameSizeBytes = 0,
                vbrType = VbrType.NONE,
                totalFrames = -1L,
                totalBytes = knownTotalBytes,
                durationMs = fallbackDurationMs
            )
        }

        val b0 = headerBytes[firstFrameRel].toInt() and 0xFF
        val b1 = headerBytes[firstFrameRel + 1].toInt() and 0xFF
        val b2 = headerBytes[firstFrameRel + 2].toInt() and 0xFF
        val b3 = headerBytes[firstFrameRel + 3].toInt() and 0xFF

        val version = (b1 ushr 3) and 0x03
        val layer = (b1 ushr 1) and 0x03
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        val channelMode = (b3 ushr 6) and 0x03
        val isMono = channelMode == 3

        val kbps = if (layer == 1) {
            if (version == 3) MPEG1_L3_BITRATES_KBPS[bitrateIdx] else MPEG2_L3_BITRATES_KBPS[bitrateIdx]
        } else {
            safeKbps
        }.takeIf { it > 0 } ?: safeKbps

        val sampleRate = when (version) {
            3 -> MPEG1_SAMPLE_RATES[sampleRateIdx]
            2 -> MPEG2_SAMPLE_RATES[sampleRateIdx]
            0 -> MPEG25_SAMPLE_RATES[sampleRateIdx]
            else -> 44100
        }.takeIf { it > 0 } ?: 44100

        val samplesPerFrame = when {
            layer == 3 -> 384 // Layer I
            version == 3 -> 1152 // MPEG1 Layer II & III
            layer == 2 -> 1152 // MPEG2 Layer II
            else -> 576 // MPEG2/2.5 Layer III
        }

        val frameSize = Mp3FrameValidator.estimateFrameSizeBytes(b0, b1, b2) ?: 0
        val firstOffset = firstFrameRel.toLong()

        // Try Xing / Info VBR frame first
        val sideInfoSize = when {
            version == 3 -> if (isMono) 17 else 32
            else -> if (isMono) 9 else 17
        }
        val xingOffset = firstFrameRel + 4 + sideInfoSize
        if (xingOffset + 8 <= headerBytes.size) {
            val tag = asciiTag4(headerBytes, xingOffset)
            if (tag == "Xing" || tag == "Info") {
                val flags = readIntBe(headerBytes, xingOffset + 4)
                var cursor = xingOffset + 8
                var frames = -1L
                var bytes = knownTotalBytes
                var toc: IntArray? = null

                if ((flags and 0x01) != 0 && cursor + 4 <= headerBytes.size) {
                    frames = readUInt32Be(headerBytes, cursor)
                    cursor += 4
                }
                if ((flags and 0x02) != 0 && cursor + 4 <= headerBytes.size) {
                    val headerBytesCount = readUInt32Be(headerBytes, cursor)
                    if (headerBytesCount > 0L) {
                        bytes = if (knownTotalBytes > 0L) minOf(knownTotalBytes, firstOffset + headerBytesCount) else firstOffset + headerBytesCount
                    }
                    cursor += 4
                }
                if ((flags and 0x04) != 0 && cursor + 100 <= headerBytes.size) {
                    toc = IntArray(100) { i -> headerBytes[cursor + i].toInt() and 0xFF }
                    cursor += 100
                }
                val vbrDurationMs = if (frames > 0L) {
                    (frames * samplesPerFrame.toLong() * 1000L) / sampleRate.toLong()
                } else {
                    fallbackDurationMs
                }
                return ParsedMp3SeekInfo(
                    id3SizeBytes = id3Size,
                    firstFrameOffset = firstOffset,
                    bitrateKbps = kbps,
                    sampleRateHz = sampleRate,
                    samplesPerFrame = samplesPerFrame,
                    frameSizeBytes = frameSize,
                    vbrType = if (tag == "Xing") VbrType.XING else VbrType.INFO,
                    totalFrames = frames,
                    totalBytes = bytes,
                    durationMs = vbrDurationMs,
                    xingToc = toc
                )
            }
        }

        // Try VBRI VBR header (Fraunhofer encoder: always 32 bytes after 4-byte MPEG header)
        val vbriOffset = firstFrameRel + 4 + 32
        if (vbriOffset + 26 <= headerBytes.size && asciiTag4(headerBytes, vbriOffset) == "VBRI") {
            val vbriBytesCount = readUInt32Be(headerBytes, vbriOffset + 10)
            val vbriFramesCount = readUInt32Be(headerBytes, vbriOffset + 14)
            val entryCount = readUInt16Be(headerBytes, vbriOffset + 18)
            val scaleFactor = readUInt16Be(headerBytes, vbriOffset + 20)
            val bytesPerEntry = readUInt16Be(headerBytes, vbriOffset + 22)
            val framesPerEntry = readUInt16Be(headerBytes, vbriOffset + 24)
            var cumulativeOffsets: LongArray? = null
            val tableStart = vbriOffset + 26
            if (entryCount > 0 && bytesPerEntry in 1..4 &&
                tableStart + (entryCount * bytesPerEntry) <= headerBytes.size
            ) {
                var running = firstOffset
                val arr = LongArray(entryCount + 1)
                arr[0] = running
                var idx = tableStart
                for (i in 1..entryCount) {
                    var seg = 0L
                    for (b in 0 until bytesPerEntry) {
                        seg = (seg shl 8) or (headerBytes[idx++].toInt() and 0xFF).toLong()
                    }
                    running += seg * scaleFactor.coerceAtLeast(1)
                    arr[i] = running
                }
                cumulativeOffsets = arr
            }
            val totalB = when {
                knownTotalBytes > 0L -> knownTotalBytes
                vbriBytesCount > 0L -> firstOffset + vbriBytesCount
                else -> -1L
            }
            val durMs = when {
                vbriFramesCount > 0L -> (vbriFramesCount * samplesPerFrame.toLong() * 1000L) / sampleRate.toLong()
                entryCount > 0 && framesPerEntry > 0 ->
                    (entryCount.toLong() * framesPerEntry.toLong() * samplesPerFrame.toLong() * 1000L) / sampleRate.toLong()
                else -> fallbackDurationMs
            }
            return ParsedMp3SeekInfo(
                id3SizeBytes = id3Size,
                firstFrameOffset = firstOffset,
                bitrateKbps = kbps,
                sampleRateHz = sampleRate,
                samplesPerFrame = samplesPerFrame,
                frameSizeBytes = frameSize,
                vbrType = VbrType.VBRI,
                totalFrames = vbriFramesCount,
                totalBytes = totalB,
                durationMs = durMs,
                vbriCumulativeOffsets = cumulativeOffsets
            )
        }

        // Standard CBR / proportional byte estimation
        val estDurMs = when {
            fallbackDurationMs > 0L -> fallbackDurationMs
            knownTotalBytes > firstOffset && kbps > 0 ->
                ((knownTotalBytes - firstOffset) * 8L) / kbps.toLong()
            else -> 0L
        }
        return ParsedMp3SeekInfo(
            id3SizeBytes = id3Size,
            firstFrameOffset = firstOffset,
            bitrateKbps = kbps,
            sampleRateHz = sampleRate,
            samplesPerFrame = samplesPerFrame,
            frameSizeBytes = frameSize,
            vbrType = VbrType.NONE,
            totalFrames = -1L,
            totalBytes = knownTotalBytes,
            durationMs = estDurMs
        )
    }

    /**
     * Computes the target byte offset for [targetMs], handling Xing/VBRI VBR tables,
     * ID3v2 header skip, proportional total-byte sizing, and CBR bitrate fallback.
     */
    fun mapTimeMsToByteOffset(
        seekInfo: ParsedMp3SeekInfo,
        targetMs: Long,
        knownTotalBytes: Long = -1L,
        knownDurationMs: Long = 0L
    ): Long {
        val audioStart = maxOf(seekInfo.id3SizeBytes, seekInfo.firstFrameOffset).coerceAtLeast(0L)
        val effDuration = knownDurationMs.takeIf { it > 0L } ?: seekInfo.durationMs
        val effTotalBytes = knownTotalBytes.takeIf { it > 0L } ?: seekInfo.totalBytes
        val clampedTarget = if (effDuration > 0L) targetMs.coerceIn(0L, effDuration) else targetMs.coerceAtLeast(0L)
        if (clampedTarget <= 0L) return audioStart

        val maxEnd = if (effTotalBytes > audioStart + 128L) effTotalBytes - 128L else Long.MAX_VALUE

        // 1. Xing / Info VBR 100-entry TOC interpolation
        val xingToc = seekInfo.xingToc
        if (xingToc != null && xingToc.size == 100 && effDuration > 0L && effTotalBytes > audioStart) {
            val pct = (clampedTarget.toDouble() * 100.0) / effDuration.toDouble()
            val scaled = pct.coerceIn(0.0, 99.999)
            val fa = scaled.toInt().coerceIn(0, 99)
            val fb = minOf(fa + 1, 99)
            val fracA = xingToc[fa].toDouble()
            val fracB = if (fb > fa && fa < 99) xingToc[fb].toDouble() else 256.0
            val interp = fracA + (fracB - fracA) * (scaled - fa)
            val dataBytes = (effTotalBytes - audioStart).coerceAtLeast(0L)
            val offset = audioStart + ((interp / 256.0) * dataBytes).toLong()
            return offset.coerceIn(audioStart, maxEnd)
        }

        // 2. VBRI cumulative byte table interpolation
        val vbri = seekInfo.vbriCumulativeOffsets
        if (vbri != null && vbri.size >= 2 && effDuration > 0L) {
            val segCount = vbri.size - 1
            val pos = (clampedTarget.toDouble() / effDuration.toDouble()) * segCount
            val idx = pos.toInt().coerceIn(0, segCount - 1)
            val frac = (pos - idx).coerceIn(0.0, 1.0)
            val startB = vbri[idx]
            val endB = vbri[idx + 1]
            val interpolated = startB + ((endB - startB) * frac).toLong()
            return interpolated.coerceIn(audioStart, maxEnd)
        }

        // 3. Exact proportional byte ratio if total byte size and duration are known
        if (effTotalBytes > audioStart && effDuration > 0L) {
            val payloadBytes = (effTotalBytes - audioStart).coerceAtLeast(0L)
            val ratio = (clampedTarget.toDouble() / effDuration.toDouble()).coerceIn(0.0, 1.0)
            val raw = audioStart + (payloadBytes * ratio).toLong()
            return alignFrameBoundaryEstimate(raw, audioStart, seekInfo.frameSizeBytes, maxEnd)
        }

        // 4. Pure CBR bitrate calculation
        val kbps = seekInfo.bitrateKbps.coerceIn(8, 320).toLong()
        val raw = audioStart + ((clampedTarget * kbps) / 8L)
        return alignFrameBoundaryEstimate(raw, audioStart, seekInfo.frameSizeBytes, maxEnd)
    }

    /**
     * Reverse maps a downloaded byte offset back into an approximate timestamp (ms).
     */
    fun estimateTimeMsForByteOffset(
        seekInfo: ParsedMp3SeekInfo,
        byteOffset: Long,
        knownTotalBytes: Long = -1L,
        knownDurationMs: Long = 0L
    ): Long {
        val audioStart = maxOf(seekInfo.id3SizeBytes, seekInfo.firstFrameOffset).coerceAtLeast(0L)
        val effDuration = knownDurationMs.takeIf { it > 0L } ?: seekInfo.durationMs
        val effTotalBytes = knownTotalBytes.takeIf { it > 0L } ?: seekInfo.totalBytes
        if (byteOffset <= audioStart) return 0L

        if (effTotalBytes > audioStart && effDuration > 0L) {
            val payloadBytes = (effTotalBytes - audioStart).coerceAtLeast(1L)
            val rel = (byteOffset - audioStart).coerceIn(0L, payloadBytes)
            return ((rel.toDouble() / payloadBytes.toDouble()) * effDuration).toLong()
        }
        val kbps = seekInfo.bitrateKbps.coerceIn(8, 320).toLong()
        return (((byteOffset - audioStart) * 8L) / kbps).coerceAtLeast(0L)
    }

    /**
     * Scans [buffer] inside `[offset, offset + length)` for a verified MPEG audio frame boundary
     * (requires at least 2 consecutive valid MPEG frame headers when the second fits in the window).
     * Returns index within [buffer] or -1 if no valid frame sync was found.
     */
    fun findValidFrameSyncOffset(
        buffer: ByteArray,
        offset: Int = 0,
        length: Int = buffer.size - offset
    ): Int {
        val start = offset.coerceIn(0, buffer.size)
        val end = (start + length).coerceAtMost(buffer.size)
        if (end - start < 4) return -1

        var i = start
        while (i <= end - 4) {
            val b0 = buffer[i].toInt() and 0xFF
            if (b0 != 0xFF) {
                i++
                continue
            }
            val b1 = buffer[i + 1].toInt() and 0xFF
            val b2 = buffer[i + 2].toInt() and 0xFF
            if (!Mp3FrameValidator.isValidMpegFrameHeader(b0, b1, b2)) {
                i++
                continue
            }
            val frameSize = Mp3FrameValidator.estimateFrameSizeBytes(b0, b1, b2)
            if (frameSize == null || frameSize < 24) {
                i++
                continue
            }
            val nextIdx = i + frameSize
            if (nextIdx + 3 < end) {
                val n0 = buffer[nextIdx].toInt() and 0xFF
                val n1 = buffer[nextIdx + 1].toInt() and 0xFF
                val n2 = buffer[nextIdx + 2].toInt() and 0xFF
                if (Mp3FrameValidator.isValidMpegFrameHeader(n0, n1, n2)) {
                    return i
                }
            } else if (end - i >= 64) {
                return i
            }
            i++
        }
        return -1
    }

    private fun alignFrameBoundaryEstimate(raw: Long, audioStart: Long, frameSize: Int, maxEnd: Long): Long {
        val aligned = if (frameSize > 16) {
            val rel = (raw - audioStart).coerceAtLeast(0L)
            audioStart + ((rel / frameSize.toLong()) * frameSize.toLong())
        } else {
            raw
        }
        return aligned.coerceIn(audioStart, maxEnd)
    }

    private fun asciiTag4(b: ByteArray, offset: Int): String {
        return String(
            charArrayOf(
                (b[offset].toInt() and 0xFF).toChar(),
                (b[offset + 1].toInt() and 0xFF).toChar(),
                (b[offset + 2].toInt() and 0xFF).toChar(),
                (b[offset + 3].toInt() and 0xFF).toChar()
            )
        )
    }

    private fun readIntBe(b: ByteArray, offset: Int): Int {
        return ((b[offset].toInt() and 0xFF) shl 24) or
            ((b[offset + 1].toInt() and 0xFF) shl 16) or
            ((b[offset + 2].toInt() and 0xFF) shl 8) or
            (b[offset + 3].toInt() and 0xFF)
    }

    private fun readUInt32Be(b: ByteArray, offset: Int): Long {
        return readIntBe(b, offset).toLong() and 0xFFFF_FFFFL
    }

    private fun readUInt16Be(b: ByteArray, offset: Int): Int {
        return ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)
    }
}

/**
 * Thread-safe sorted interval set tracking downloaded `[startInclusive, endExclusive)` byte intervals.
 * Used to coordinate range seeks, avoid duplicate range downloads, and verify contiguous file completion.
 */
class SparseByteRangeTracker {
    data class ByteInterval(val start: Long, val endExclusive: Long)

    private val lock = Any()
    private val intervals = mutableListOf<ByteInterval>()

    fun addRange(startInclusive: Long, length: Long) {
        if (length <= 0L || startInclusive < 0L) return
        val newEnd = startInclusive + length
        synchronized(lock) {
            intervals.add(ByteInterval(startInclusive, newEnd))
            intervals.sortBy { it.start }
            val merged = mutableListOf<ByteInterval>()
            for (iv in intervals) {
                if (merged.isEmpty() || merged.last().endExclusive < iv.start) {
                    merged.add(iv)
                } else {
                    val last = merged.removeAt(merged.lastIndex)
                    merged.add(ByteInterval(last.start, maxOf(last.endExclusive, iv.endExclusive)))
                }
            }
            intervals.clear()
            intervals.addAll(merged)
        }
    }

    fun availableBytesFrom(offset: Long): Long {
        if (offset < 0L) return 0L
        synchronized(lock) {
            for (iv in intervals) {
                if (offset in iv.start until iv.endExclusive) {
                    return iv.endExclusive - offset
                }
                if (iv.start > offset) break
            }
            return 0L
        }
    }

    fun hasRange(offset: Long, length: Long): Boolean {
        if (length <= 0L) return true
        return availableBytesFrom(offset) >= length
    }

    fun nextDownloadedStartAfter(offset: Long): Long? {
        synchronized(lock) {
            for (iv in intervals) {
                if (iv.endExclusive > offset) {
                    return if (iv.start <= offset) offset else iv.start
                }
            }
            return null
        }
    }

    fun firstMissingOffset(fromOffset: Long = 0L, totalLength: Long = -1L): Long {
        var cursor = fromOffset.coerceAtLeast(0L)
        synchronized(lock) {
            for (iv in intervals) {
                if (cursor in iv.start until iv.endExclusive) {
                    cursor = iv.endExclusive
                } else if (iv.start > cursor) {
                    break
                }
            }
        }
        return if (totalLength > 0L) minOf(cursor, totalLength) else cursor
    }

    fun totalDownloadedBytes(): Long = synchronized(lock) {
        var sum = 0L
        for (iv in intervals) {
            sum += (iv.endExclusive - iv.start)
        }
        sum
    }

    fun snapshot(): List<ByteInterval> = synchronized(lock) { intervals.toList() }

    fun isComplete(totalLength: Long): Boolean {
        if (totalLength <= 0L) return false
        return synchronized(lock) {
            intervals.any { it.start == 0L && it.endExclusive >= totalLength }
        }
    }

    fun clear() {
        synchronized(lock) { intervals.clear() }
    }
}
