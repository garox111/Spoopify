package com.spoopify.music.desktop.audio

import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.GrowingFileInputStream
import com.spoopify.music.desktop.importer.DesktopMediaRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs

/**
 * Native FFmpeg-backed desktop PCM player feeding a real-time [DesktopPcmEffects] DSP pipeline
 * into a JVM [SourceDataLine]. Supports:
 * - Instant seek on completed local files (`-ss` input seek)
 * - Progressive playback of actively growing MP3 files via [GrowingFileInputStream]
 * - Unloaded HTTP Range seek directly via FFmpeg HTTP input (`-ss` + headers + reconnect)
 * - Seamless 0.5x–2.0x playback speed via FFmpeg `atempo`
 */
class DesktopAudioPlayer(
    private val runtime: DesktopMediaRuntime,
    val effects: DesktopPcmEffects,
    private val scope: CoroutineScope,
    private val listener: Listener
) {
    interface Listener {
        fun onFirstAudio(trackId: String, generation: Long)
        fun onStateChanged(trackId: String, isPlaying: Boolean, isBuffering: Boolean)
        fun onEnded(trackId: String, generation: Long)
        fun onError(trackId: String, message: String, generation: Long)
    }

    sealed class PlaySource {
        abstract val trackId: String

        data class LocalFile(override val trackId: String, val filePath: String) : PlaySource()
        data class GrowingFile(override val trackId: String, val filePath: String) : PlaySource()
        data class RemoteStream(
            override val trackId: String,
            val url: String,
            val headers: Map<String, String> = emptyMap()
        ) : PlaySource()
    }

    private val pcmFormat = AudioFormat(44100f, 16, 2, true, false)
    private val generationCounter = AtomicLong(0L)
    private val stateLock = Any()

    @Volatile
    private var activeSource: PlaySource? = null
    @Volatile
    private var activeGeneration: Long = 0L
    @Volatile
    private var activeProcess: Process? = null
    @Volatile
    private var activeFeederThread: Thread? = null
    @Volatile
    private var activeDecoderThread: Thread? = null
    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null
    @Volatile
    private var audioLine: SourceDataLine? = null

    @Volatile
    var isPlaying: Boolean = false
        private set
    @Volatile
    var isBuffering: Boolean = false
        private set
    @Volatile
    var playWhenReady: Boolean = false
        private set
    @Volatile
    var playbackSpeed: Float = 1.0f
        private set
    @Volatile
    var volume: Float = 1.0f

    @Volatile
    private var anchorPositionMs: Long = 0L
    @Volatile
    private var framesWrittenAfterAnchor: Long = 0L
    @Volatile
    private var lineBufferBytes: Int = 32768
    @Volatile
    private var firstAudioFired: Boolean = false

    fun currentPositionMs(): Long {
        val anchor = anchorPositionMs
        val written = framesWrittenAfterAnchor
        val line = audioLine
        val queuedFrames = if (line != null && line.isOpen) {
            val queuedBytes = (lineBufferBytes - line.available()).coerceAtLeast(0)
            queuedBytes / 4L
        } else 0L
        val playedFrames = (written - queuedFrames).coerceAtLeast(0L)
        val deltaMs = ((playedFrames * 1000.0 / 44100.0) * playbackSpeed).toLong()
        return (anchor + deltaMs).coerceAtLeast(0L)
    }

    fun load(
        source: PlaySource,
        startPosMs: Long,
        autoPlay: Boolean,
        speed: Float
    ): Long {
        val gen = generationCounter.incrementAndGet()
        val clampedPos = startPosMs.coerceAtLeast(0L)
        val clampedSpeed = speed.coerceIn(0.5f, 2.0f)

        stopInternal(closeAudioLine = false)

        synchronized(stateLock) {
            activeSource = source
            activeGeneration = gen
            anchorPositionMs = clampedPos
            framesWrittenAfterAnchor = 0L
            playbackSpeed = clampedSpeed
            playWhenReady = autoPlay
            isBuffering = true
            isPlaying = false
            firstAudioFired = false
        }
        effects.resetFilterHistory()
        listener.onStateChanged(source.trackId, isPlaying = false, isBuffering = true)

        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag

        val worker = Thread({
            runDecodeLoop(source, clampedPos, clampedSpeed, gen, cancelFlag)
        }, "SpoopifyDecoder-${gen}")
        worker.isDaemon = true
        activeDecoderThread = worker
        worker.start()
        return gen
    }

    fun play() {
        val src = activeSource ?: return
        synchronized(stateLock) {
            playWhenReady = true
            audioLine?.let { line ->
                if (line.isOpen && !line.isRunning) line.start()
            }
            if (!isBuffering) {
                isPlaying = true
            }
        }
        listener.onStateChanged(src.trackId, isPlaying = isPlaying, isBuffering = isBuffering)
    }

    fun pause() {
        val src = activeSource ?: return
        synchronized(stateLock) {
            playWhenReady = false
            isPlaying = false
            audioLine?.let { line ->
                if (line.isOpen && line.isRunning) line.stop()
            }
        }
        listener.onStateChanged(src.trackId, isPlaying = false, isBuffering = isBuffering)
    }

    fun seekTo(positionMs: Long, autoPlay: Boolean? = null) {
        val src = activeSource ?: return
        val targetPlay = autoPlay ?: playWhenReady
        load(src, positionMs.coerceAtLeast(0L), targetPlay, playbackSpeed)
    }

    fun setSpeed(newSpeed: Float) {
        val clamped = newSpeed.coerceIn(0.5f, 2.0f)
        if (abs(clamped - playbackSpeed) < 0.01f) return
        val src = activeSource
        if (src == null) {
            playbackSpeed = clamped
            return
        }
        val pos = currentPositionMs()
        load(src, pos, playWhenReady, clamped)
    }

    fun stop(clearSource: Boolean = true) {
        stopInternal(closeAudioLine = false)
        synchronized(stateLock) {
            if (clearSource) activeSource = null
            isPlaying = false
            isBuffering = false
            playWhenReady = false
            anchorPositionMs = 0L
            framesWrittenAfterAnchor = 0L
        }
    }

    fun release() {
        stopInternal(closeAudioLine = true)
    }

    private fun stopInternal(closeAudioLine: Boolean) {
        activeCancelFlag?.set(true)
        runCatching { activeProcess?.destroyForcibly() }
        activeProcess = null
        activeFeederThread?.interrupt()
        activeFeederThread = null
        activeDecoderThread?.interrupt()
        activeDecoderThread = null
        audioLine?.let { line ->
            runCatching {
                if (line.isRunning) line.stop()
                line.flush()
                if (closeAudioLine) {
                    line.close()
                    audioLine = null
                }
            }
        }
    }

    private fun ensureOpenLine(): SourceDataLine? {
        val existing = audioLine
        if (existing != null && existing.isOpen) return existing
        return runCatching {
            val info = DataLine.Info(SourceDataLine::class.java, pcmFormat)
            val line = AudioSystem.getLine(info) as SourceDataLine
            val desiredBytes = 44100 * 4 / 5 // ~200ms hardware buffer for crisp pause/seek + glitch-free playback
            line.open(pcmFormat, desiredBytes)
            lineBufferBytes = line.bufferSize
            audioLine = line
            effects.configureSampleRate(44100)
            line
        }.getOrNull()
    }

    private fun runDecodeLoop(
        source: PlaySource,
        startPosMs: Long,
        speed: Float,
        gen: Long,
        cancelFlag: AtomicBoolean
    ) {
        var totalFramesDecoded = 0L
        var proc: Process? = null
        try {
            val ffmpeg = runtime.getFfmpegPath() ?: run {
                val res = kotlinx.coroutines.runBlocking { runtime.ensureFfmpegReady() }
                res.getOrNull()?.absolutePath
            }
            if (ffmpeg.isNullOrBlank()) {
                if (!cancelFlag.get() && activeGeneration == gen) {
                    notifyError(source.trackId, "Audio engine (FFmpeg) is not available.", gen)
                }
                return
            }

            if (source is PlaySource.LocalFile) {
                val f = File(source.filePath)
                if (!f.exists() || !f.canRead() || f.length() < 32L) {
                    if (!cancelFlag.get() && activeGeneration == gen) {
                        notifyError(source.trackId, "Local audio file is missing or unreadable.", gen)
                    }
                    return
                }
            }

            val line = ensureOpenLine()
            if (line == null) {
                if (!cancelFlag.get() && activeGeneration == gen) {
                    notifyError(source.trackId, "No desktop audio output device available.", gen)
                }
                return
            }

            val cmd = buildFfmpegCommand(ffmpeg, source, startPosMs, speed)
            val pb = ProcessBuilder(cmd)
            pb.redirectErrorStream(false)
            proc = pb.start()
            activeProcess = proc

            // Drain stderr asynchronously so ffmpeg never blocks on a full stderr pipe
            val errBuf = StringBuilder()
            val errThread = Thread({
                runCatching {
                    proc.errorStream.bufferedReader().useLines { lines ->
                        lines.forEach { lineText ->
                            if (errBuf.length < 1500) {
                                errBuf.append(lineText).append('\n')
                            }
                        }
                    }
                }
            }, "SpoopifyFfmpegErr-$gen").apply {
                isDaemon = true
                start()
            }

            if (source is PlaySource.GrowingFile) {
                val feeder = Thread({
                    try {
                        val session = GrowingDownloadRegistry.getActiveStreamSessionForTrack(source.trackId)
                        GrowingFileInputStream(
                            file = File(source.filePath),
                            isDownloading = session?.isDownloading ?: AtomicBoolean(false),
                            isCancelled = session?.isCancelled ?: cancelFlag,
                            isFailed = session?.isFailed,
                            session = session
                        ).use { input ->
                            proc.outputStream.use { out ->
                                val buf = ByteArray(16 * 1024)
                                while (!cancelFlag.get() && activeGeneration == gen) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    if (n > 0) {
                                        out.write(buf, 0, n)
                                        out.flush()
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        runCatching { proc.outputStream.close() }
                    }
                }, "SpoopifyGrowingFeed-$gen")
                feeder.isDaemon = true
                activeFeederThread = feeder
                feeder.start()
            } else {
                runCatching { proc.outputStream.close() }
            }

            val stdout = proc.inputStream
            val chunk = ByteArray(8192)
            var leftover = 0
            while (!cancelFlag.get() && activeGeneration == gen) {
                val read = stdout.read(chunk, leftover, chunk.size - leftover)
                if (read < 0) break
                if (read == 0) continue

                val totalBytes = leftover + read
                val alignedBytes = (totalBytes / 4) * 4
                leftover = totalBytes - alignedBytes

                if (alignedBytes > 0) {
                    if (!firstAudioFired && !cancelFlag.get() && activeGeneration == gen) {
                        firstAudioFired = true
                        isBuffering = false
                        isPlaying = playWhenReady
                        if (playWhenReady && !line.isRunning) {
                            line.start()
                        }
                        GrowingDownloadRegistry.recordFirstAudioStarted(source.trackId)
                        notifyFirstAudio(source.trackId, gen)
                    }

                    // Pause gate: wait cleanly before pushing decoded PCM into audio hardware
                    while (!playWhenReady && !cancelFlag.get() && activeGeneration == gen) {
                        if (line.isRunning) line.stop()
                        if (isPlaying || isBuffering) {
                            isPlaying = false
                            isBuffering = false
                            notifyState(source.trackId, isPlaying = false, isBuffering = false)
                        }
                        Thread.sleep(30L)
                    }
                    if (cancelFlag.get() || activeGeneration != gen) break

                    if (!line.isRunning) line.start()
                    if (!isPlaying || isBuffering) {
                        isBuffering = false
                        isPlaying = true
                        notifyState(source.trackId, isPlaying = true, isBuffering = false)
                    }

                    effects.processS16LeStereoInPlace(chunk, alignedBytes, volume)
                    val written = line.write(chunk, 0, alignedBytes)
                    if (written > 0) {
                        val frames = written / 4L
                        framesWrittenAfterAnchor += frames
                        totalFramesDecoded += frames
                    }
                }
                if (leftover > 0) {
                    System.arraycopy(chunk, alignedBytes, chunk, 0, leftover)
                }
            }

            if (!cancelFlag.get() && activeGeneration == gen) {
                // Drain hardware audio buffer before reporting track ended
                if (totalFramesDecoded > 0L && playWhenReady) {
                    runCatching { line.drain() }
                }
                runCatching { proc.waitFor() }
                errThread.join(300)
                val exit = runCatching { proc.exitValue() }.getOrDefault(0)
                if (totalFramesDecoded == 0L && exit != 0) {
                    val msg = errBuf.toString().trim().ifBlank { "Unable to decode audio stream (exit $exit)" }
                    notifyError(source.trackId, msg.take(220), gen)
                } else {
                    synchronized(stateLock) {
                        isPlaying = false
                        isBuffering = false
                    }
                    notifyEnded(source.trackId, gen)
                }
            }
        } catch (t: InterruptedException) {
            // Normal cancellation on seek/stop
        } catch (t: Throwable) {
            if (!cancelFlag.get() && activeGeneration == gen) {
                notifyError(source.trackId, t.message ?: "Playback error", gen)
            }
        } finally {
            runCatching { proc?.destroyForcibly() }
            if (activeProcess === proc) activeProcess = null
        }
    }

    private fun buildFfmpegCommand(
        ffmpegPath: String,
        source: PlaySource,
        startPosMs: Long,
        speed: Float
    ): List<String> {
        val cmd = mutableListOf(ffmpegPath, "-hide_banner", "-loglevel", "error")
        val hasSeek = startPosMs > 150L
        val startSecStr = String.format(Locale.US, "%.3f", startPosMs / 1000.0)

        when (source) {
            is PlaySource.LocalFile -> {
                if (hasSeek) {
                    cmd += listOf("-ss", startSecStr)
                }
                cmd += listOf("-i", source.filePath)
            }
            is PlaySource.GrowingFile -> {
                cmd += listOf("-f", "mp3", "-i", "pipe:0")
                if (hasSeek) {
                    cmd += listOf("-ss", startSecStr)
                }
            }
            is PlaySource.RemoteStream -> {
                val ua = source.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                if (!ua.isNullOrBlank()) {
                    cmd += listOf("-user_agent", ua)
                }
                val otherHeaders = source.headers.entries
                    .filterNot { it.key.equals("User-Agent", ignoreCase = true) || it.key.equals("Range", ignoreCase = true) }
                    .joinToString("") { "${it.key}: ${it.value}\r\n" }
                if (otherHeaders.isNotBlank()) {
                    cmd += listOf("-headers", otherHeaders)
                }
                cmd += listOf("-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "2")
                if (hasSeek) {
                    cmd += listOf("-ss", startSecStr)
                }
                cmd += listOf("-i", source.url)
            }
        }

        cmd += listOf("-vn", "-acodec", "pcm_s16le", "-ar", "44100", "-ac", "2")
        if (abs(speed - 1.0f) >= 0.02f) {
            cmd += listOf("-filter:a", String.format(Locale.US, "atempo=%.3f", speed.coerceIn(0.5f, 2.0f)))
        }
        cmd += listOf("-f", "s16le", "pipe:1")
        return cmd
    }

    private fun notifyFirstAudio(trackId: String, gen: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            if (activeGeneration == gen) {
                listener.onFirstAudio(trackId, gen)
                listener.onStateChanged(trackId, isPlaying = playWhenReady, isBuffering = false)
            }
        }
    }

    private fun notifyState(trackId: String, isPlaying: Boolean, isBuffering: Boolean) {
        scope.launch(Dispatchers.Main.immediate) {
            if (activeSource?.trackId == trackId) {
                listener.onStateChanged(trackId, isPlaying, isBuffering)
            }
        }
    }

    private fun notifyEnded(trackId: String, gen: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            if (activeGeneration == gen) {
                listener.onEnded(trackId, gen)
            }
        }
    }

    private fun notifyError(trackId: String, message: String, gen: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            if (activeGeneration == gen) {
                isPlaying = false
                isBuffering = false
                listener.onError(trackId, message, gen)
            }
        }
    }
}
