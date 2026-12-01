package com.spoopify.music.importer

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.spoopify.music.domain.model.AudioQualityProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/**
 * Pure Kotlin PCM DSP helpers (downmixing & linear resampling) so low-bitrate
 * audio encoders (8–24 kbps) receive clean mono 16–22 kHz audio.
 */
object PcmProcessor {
    fun downmixToMono(pcm16: ShortArray, sampleCount: Int, channels: Int): ShortArray {
        if (channels <= 1) return pcm16.copyOf(sampleCount)
        val frames = sampleCount / channels
        val mono = ShortArray(frames)
        for (i in 0 until frames) {
            var sum = 0
            val base = i * channels
            for (c in 0 until channels) {
                sum += pcm16[base + c].toInt()
            }
            mono[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return mono
    }

    fun resampleMono(monoPcm: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (srcRate <= 0 || dstRate <= 0 || srcRate == dstRate || monoPcm.isEmpty()) {
            return monoPcm
        }
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = ((monoPcm.size / ratio).roundToInt()).coerceAtLeast(1)
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, monoPcm.lastIndex)
            val idx1 = (idx0 + 1).coerceIn(0, monoPcm.lastIndex)
            val frac = srcPos - idx0
            val sample = monoPcm[idx0] * (1.0 - frac) + monoPcm[idx1] * frac
            out[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    fun toLittleEndianBytes(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)
        return bytes
    }
}

data class TranscodeTargetSpec(
    val mimeType: String,
    val extension: String,
    val muxerFormat: Int,
    val bitrateBps: Int,
    val sampleRateHz: Int,
    val channels: Int = 1
)

data class TranscodeResult(
    val outputFile: File,
    val extension: String,
    val mimeType: String
)

/**
 * Native Android MediaExtractor + MediaCodec + MediaMuxer audio transcoder
 * supporting genuine 8, 12, 16, and 24 kbps encoding without external ffmpeg binaries.
 */
object AudioTranscoder {

    fun selectCandidateSpecs(profile: AudioQualityProfile, apiLevel: Int = Build.VERSION.SDK_INT): List<TranscodeTargetSpec> {
        if (!profile.isLowBitrate) return emptyList()
        val candidates = mutableListOf<TranscodeTargetSpec>()

        // Opus in OGG container (API 29+) excels at 8-24 kbps music/speech
        if (apiLevel >= Build.VERSION_CODES.Q) {
            candidates.add(
                TranscodeTargetSpec(
                    mimeType = MediaFormat.MIMETYPE_AUDIO_OPUS,
                    extension = "ogg",
                    muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
                    bitrateBps = profile.bitrateBps,
                    sampleRateHz = profile.targetSampleRateHz,
                    channels = 1
                )
            )
        }

        // AAC-LC Mono in M4A container works universally for 16-24 kbps (and many HALs accept 12 kbps too)
        if (profile.bitrateBps >= 12_000) {
            candidates.add(
                TranscodeTargetSpec(
                    mimeType = MediaFormat.MIMETYPE_AUDIO_AAC,
                    extension = "m4a",
                    muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                    bitrateBps = profile.bitrateBps,
                    sampleRateHz = profile.targetSampleRateHz,
                    channels = 1
                )
            )
        }

        // AMR-WB in 3GP container (16 kHz mono) natively supports 6.6 - 23.85 kbps on all API 26+ devices
        val amrBitrate = when {
            profile.bitrateBps <= 9_000 -> 8_850
            profile.bitrateBps <= 13_000 -> 12_650
            profile.bitrateBps <= 17_000 -> 15_850
            else -> 23_850
        }
        candidates.add(
            TranscodeTargetSpec(
                mimeType = MediaFormat.MIMETYPE_AUDIO_AMR_WB,
                extension = "3gp",
                muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP,
                bitrateBps = amrBitrate,
                sampleRateHz = 16_000,
                channels = 1
            )
        )

        return candidates
    }

    suspend fun transcodeToLowBitrate(
        inputFile: File,
        outputDir: File,
        outputBaseName: String,
        profile: AudioQualityProfile,
        onProgress: (Float) -> Unit = {}
    ): TranscodeResult = withContext(Dispatchers.IO) {
        require(profile.isLowBitrate) { "Target profile must be 8-24 kbps." }
        val candidates = selectCandidateSpecs(profile)
        var lastError: Throwable? = null

        for (spec in candidates) {
            coroutineContext.ensureActive()
            val outFile = File(outputDir, "$outputBaseName.${spec.extension}")
            try {
                runTranscodePipeline(inputFile, outFile, spec, onProgress)
                if (outFile.exists() && outFile.length() > 64L) {
                    return@withContext TranscodeResult(outFile, spec.extension, spec.mimeType)
                }
            } catch (ce: CancellationException) {
                runCatching { outFile.delete() }
                throw ce
            } catch (t: Throwable) {
                lastError = t
                runCatching { outFile.delete() }
            }
        }
        throw IllegalStateException("Unable to encode audio at ${profile.displayName}: ${lastError?.message ?: "No compatible encoder"}", lastError)
    }

    private suspend fun runTranscodePipeline(
        inputFile: File,
        outputFile: File,
        spec: TranscodeTargetSpec,
        onProgress: (Float) -> Unit
    ) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null

        try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIdx = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || inputFormat == null) {
                error("No audio track found in source file")
            }
            extractor.selectTrack(audioTrackIdx)

            val srcMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: error("Missing audio MIME type")
            val srcSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else 44100
            val srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else 2
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L

            decoder = MediaCodec.createDecoderByType(srcMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val encFormat = MediaFormat.createAudioFormat(spec.mimeType, spec.sampleRateHz, spec.channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, spec.bitrateBps)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32768)
                if (spec.mimeType == MediaFormat.MIMETYPE_AUDIO_AAC) {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                }
            }
            encoder = MediaCodec.createEncoderByType(spec.mimeType)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(outputFile.absolutePath, spec.muxerFormat)
            var muxerTrackIdx = -1
            var muxerStarted = false

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var extractorDone = false
            var decoderDone = false
            var encoderInputDone = false
            var encoderDone = false
            var encodedSamplesCount = 0L
            var activeSrcRate = srcSampleRate
            var activeSrcChannels = srcChannels

            val pcmRing = PcmByteRingBuffer(initialCapacity = 262_144)

            while (!encoderDone) {
                coroutineContext.ensureActive()

                // 1. Feed compressed packets into decoder (apply backpressure if ring already buffers >= 1MB)
                if (!extractorDone && pcmRing.size < 1_048_576) {
                    val inIdx = decoder.dequeueInputBuffer(5000)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            val pts = extractor.sampleTime
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            if (durationUs > 0L && pts > 0L) {
                                onProgress((pts.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.98f))
                            }
                            extractor.advance()
                        }
                    }
                }

                // 2. Drain decoded PCM from decoder -> downmix + resample -> queue raw bytes without boxing
                if (!decoderDone && pcmRing.size < 2_097_152) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5000)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            activeSrcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            activeSrcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                        }
                    } else if (outIdx >= 0) {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && decInfo.size > 0) {
                            outBuf.position(decInfo.offset)
                            outBuf.limit(decInfo.offset + decInfo.size)
                            val rawBytes = ByteArray(decInfo.size)
                            outBuf.get(rawBytes)
                            val shortCount = rawBytes.size / 2
                            val rawShorts = ShortArray(shortCount)
                            ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(rawShorts)
                            val mono = PcmProcessor.downmixToMono(rawShorts, shortCount, activeSrcChannels)
                            val resampled = PcmProcessor.resampleMono(mono, activeSrcRate, spec.sampleRateHz)
                            val finalBytes = PcmProcessor.toLittleEndianBytes(resampled)
                            pcmRing.write(finalBytes)
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true
                        }
                    }
                }

                // 3. Feed resampled mono PCM into encoder
                while (!encoderInputDone && (pcmRing.size >= 2 || decoderDone)) {
                    val encInIdx = encoder.dequeueInputBuffer(2000)
                    if (encInIdx < 0) break
                    val encInBuf = encoder.getInputBuffer(encInIdx)!!
                    encInBuf.clear()
                    if (pcmRing.size < 2 && decoderDone) {
                        pcmRing.clear()
                        val ptsUs = (encodedSamplesCount * 1_000_000L) / spec.sampleRateHz
                        encoder.queueInputBuffer(encInIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderInputDone = true
                        break
                    } else {
                        val available = minOf(encInBuf.remaining(), pcmRing.size)
                        val maxWrite = available - (available % 2)
                        if (maxWrite < 2) {
                            break
                        }
                        val chunk = ByteArray(maxWrite)
                        pcmRing.read(chunk, maxWrite)
                        encInBuf.put(chunk)
                        val ptsUs = (encodedSamplesCount * 1_000_000L) / spec.sampleRateHz
                        encodedSamplesCount += (maxWrite / 2)
                        encoder.queueInputBuffer(encInIdx, 0, maxWrite, ptsUs, 0)
                    }
                }

                // 4. Drain encoded frames into MediaMuxer
                while (true) {
                    val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 2000)
                    if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            muxerTrackIdx = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    } else if (encOutIdx >= 0) {
                        val encOutBuf = encoder.getOutputBuffer(encOutIdx)
                        if (encOutBuf != null && encInfo.size > 0 && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                            encOutBuf.position(encInfo.offset)
                            encOutBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxerTrackIdx, encOutBuf, encInfo)
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoderDone = true
                            break
                        }
                    } else {
                        break
                    }
                }
            }
            onProgress(1f)
        } finally {
            runCatching { extractor.release() }
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            runCatching { muxer?.stop(); muxer?.release() }
        }
    }

    /**
     * Unboxed circular byte buffer for transcoded PCM frames so multi-minute tracks never box
     * tens of millions of heap Byte objects.
     */
    internal class PcmByteRingBuffer(initialCapacity: Int = 65_536) {
        private var buffer = ByteArray(initialCapacity.coerceAtLeast(1024))
        private var head = 0
        private var tail = 0
        var size: Int = 0
            private set

        fun write(src: ByteArray, offset: Int = 0, length: Int = src.size - offset) {
            if (length <= 0) return
            ensureCapacity(size + length)
            val firstCopy = minOf(length, buffer.size - tail)
            System.arraycopy(src, offset, buffer, tail, firstCopy)
            val secondCopy = length - firstCopy
            if (secondCopy > 0) {
                System.arraycopy(src, offset + firstCopy, buffer, 0, secondCopy)
            }
            tail = (tail + length) % buffer.size
            size += length
        }

        fun read(dst: ByteArray, length: Int): Int {
            val toRead = minOf(length, size, dst.size)
            if (toRead <= 0) return 0
            val firstCopy = minOf(toRead, buffer.size - head)
            System.arraycopy(buffer, head, dst, 0, firstCopy)
            val secondCopy = toRead - firstCopy
            if (secondCopy > 0) {
                System.arraycopy(buffer, 0, dst, firstCopy, secondCopy)
            }
            head = (head + toRead) % buffer.size
            size -= toRead
            return toRead
        }

        fun clear() {
            head = 0
            tail = 0
            size = 0
        }

        private fun ensureCapacity(required: Int) {
            if (required <= buffer.size) return
            var nextCap = buffer.size
            while (nextCap < required) {
                nextCap *= 2
            }
            val next = ByteArray(nextCap)
            if (size > 0) {
                val firstCopy = minOf(size, buffer.size - head)
                System.arraycopy(buffer, head, next, 0, firstCopy)
                val secondCopy = size - firstCopy
                if (secondCopy > 0) {
                    System.arraycopy(buffer, 0, next, firstCopy, secondCopy)
                }
            }
            buffer = next
            head = 0
            tail = size
        }
    }
}
