package com.spoopify.music.importer

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android runtime executor backed by youtubedl-android (`YoutubeDL` + bundled Python + QuickJS + FFmpeg).
 */
class AndroidYtDlpExecutor(
    private val runtime: YtDlpAndroidRuntime?,
    private val isLowDataMode: () -> Boolean = { false },
    private val streamBitrateKbps: () -> Int = { 192 }
) : YtDlpDownloader.YtDlpExecutor {

    override val managesFfmpegAndJsInternally: Boolean
        get() = true

    override suspend fun ensureReady(): Result<Unit> {
        val rt = runtime ?: return Result.failure(IllegalStateException("YtDlpAndroidRuntime not configured"))
        return rt.ensureYtDlpReady().map { Unit }
    }

    override suspend fun ensureFfmpegReady(): Result<Unit> {
        val rt = runtime ?: return Result.failure(IllegalStateException("YtDlpAndroidRuntime not configured"))
        return rt.ensureFfmpegReady()
    }

    override suspend fun refreshExtractorIfNeeded(): Boolean {
        return runtime?.refreshYtDlpIfStale(force = true) == true
    }

    override fun ffmpegLocation(): String? = runtime?.getFfmpegExecutable()
    override fun cancelProcessById(processId: String) { runCatching { YoutubeDL.getInstance().destroyProcessById(processId) } }

    override fun execute(
        target: String,
        options: List<Pair<String, String?>>,
        processId: String?,
        cancelToken: AtomicBoolean?,
        onLine: ((Float, String) -> Unit)?
    ): YtDlpDownloader.ExecutionOutput {
        val request = YoutubeDLRequest(target)
        var hasNoUpdate = false
        for ((flag, value) in options) {
            if (flag == "--no-update") hasNoUpdate = true
            if (value != null) {
                request.addOption(flag, value)
            } else {
                request.addOption(flag)
            }
        }
        if (!hasNoUpdate) {
            request.addOption("--no-update")
        }
        val pid = processId ?: "ytdlp_${UUID.randomUUID()}"
        return try {
            val resp = YoutubeDL.getInstance().execute(request, pid) { progress, _, line ->
                if (cancelToken?.get() == true) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
                }
                onLine?.invoke(progress, line)
            }
            YtDlpDownloader.ExecutionOutput(
                exitCode = resp.exitCode,
                stdout = resp.out,
                stderr = resp.err
            )
        } catch (ce: YoutubeDL.CanceledException) {
            throw InterruptedException("Download cancelled by user")
        } catch (ie: InterruptedException) {
            throw ie
        } catch (ye: YoutubeDLException) {
            if (cancelToken?.get() == true) {
                throw InterruptedException("Download cancelled by user")
            }
            YtDlpDownloader.ExecutionOutput(
                exitCode = 1,
                stdout = "",
                stderr = ye.message ?: "yt-dlp failed"
            )
        }
    }

    override fun extractStreamSpec(
        target: String,
        lowData: Boolean,
        cancelToken: AtomicBoolean
    ): YtDlpDownloader.ExtractedStreamSpec? {
        if (cancelToken.get()) return null
        val formatSpec = if (lowData) {
            "bestaudio[protocol^=https][abr<=96]/bestaudio[protocol^=https][abr<=128]/bestaudio/best"
        } else {
            "bestaudio[protocol^=https][ext=webm]/bestaudio[protocol^=https][acodec=opus]/bestaudio[protocol^=https][ext=mp3]/bestaudio[protocol^=https][ext=m4a]/bestaudio/best"
        }
        val opts = mutableListOf<Pair<String, String?>>(
            "--no-playlist" to null,
            "--no-warnings" to null,
            "--ignore-config" to null,
            "--no-check-formats" to null,
            "--no-write-subs" to null,
            "--socket-timeout" to "10",
            "--extractor-retries" to "1",
            "--extractor-args" to "youtube:skip=hls,dash,translated_subs",
            "-f" to formatSpec,
            "-j" to null
        )
        runtime?.getCachedPaths()?.quickJsBin?.takeIf { it.exists() }?.let { qjs ->
            opts.add("--js-runtimes" to "quickjs:${qjs.absolutePath}")
        }
        val out = runCatching {
            execute(
                target = target,
                options = opts,
                processId = "extract_${UUID.randomUUID()}",
                cancelToken = cancelToken
            )
        }.getOrNull() ?: return null
        if (cancelToken.get() || out.exitCode != 0) return null
        return YtDlpDownloader.parseExtractedStreamJson(out.stdout)
    }

    override fun startFfmpegPipe(
        inputExt: String,
        bitrateKbps: Int,
        durationMs: Long,
        cancelToken: AtomicBoolean
    ): YtDlpDownloader.FfmpegPipeProcess? {
        if (cancelToken.get()) return null
        val paths = runtime?.getCachedPaths()
            ?: throw IllegalStateException("YtDlpAndroidRuntime not initialized")
        if (!paths.ffmpegBin.exists()) {
            throw IllegalStateException("FFmpeg binary is missing at ${paths.ffmpegBin.absolutePath}")
        }
        val targetKbps = bitrateKbps.coerceIn(8, 320)
        val extLower = inputExt.trim().lowercase()
        val cmd = mutableListOf(
            paths.ffmpegBin.absolutePath,
            "-y",
            "-fflags", "+nobuffer",
            "-loglevel", "error",
            "-nostdin"
        )
        when (extLower) {
            "webm", "ogg" -> {
                // Header sits at byte 0 (< 4 KB); small probe emits first MP3 frames immediately
                cmd.addAll(listOf("-probesize", "32768", "-analyzeduration", "300000", "-f", extLower))
            }
            "mp3", "aac" -> {
                cmd.addAll(listOf("-probesize", "32768", "-analyzeduration", "300000"))
            }
            else -> {
                // M4A/MP4 moov atoms may be larger; keep reliable probe while avoiding 256 KB buffer stall
                cmd.addAll(listOf("-probesize", "98304", "-analyzeduration", "500000"))
            }
        }
        cmd.addAll(
            listOf(
                "-i", "pipe:0",
                "-f", "mp3",
                "-vn",
                "-b:a", "${targetKbps}k"
            )
        )
        if (durationMs > 0L) {
            cmd.add("-id3v2_version")
            cmd.add("3")
            cmd.add("-metadata")
            cmd.add("TLEN=$durationMs")
        }
        cmd.addAll(
            listOf(
                "-write_xing", "0",
                "-flush_packets", "1",
                "pipe:1"
            )
        )
        val process = ProcessBuilder(cmd).apply {
            environment().putAll(paths.env)
            redirectErrorStream(false)
        }.start()
        val errTail = StringBuilder()
        drainStreamTailAsync(process.errorStream, errTail, "Spoopify-FfmpegPipeErr")
        return YtDlpDownloader.FfmpegPipeProcess(
            process = process,
            inputStream = process.outputStream,
            outputStream = process.inputStream,
            errorSummaryProvider = {
                synchronized(errTail) { errTail.toString().trim() }
            }
        )
    }

    override fun startStreamPipeline(
        target: String,
        outputFile: File,
        cancelToken: AtomicBoolean
    ): YtDlpDownloader.StreamProcesses = startStreamPipeline(target, outputFile, cancelToken, durationMs = 0L)

    override fun startStreamPipeline(
        target: String,
        outputFile: File,
        cancelToken: AtomicBoolean,
        durationMs: Long
    ): YtDlpDownloader.StreamProcesses {
        val paths = runtime?.getCachedPaths()
            ?: throw IllegalStateException("YtDlpAndroidRuntime not initialized")
        if (!paths.ffmpegBin.exists()) {
            throw IllegalStateException("FFmpeg binary is missing at ${paths.ffmpegBin.absolutePath}")
        }

        val ytdlpCmd = mutableListOf(
            paths.pythonBin.absolutePath,
            "-u",
            paths.ytdlpScript.absolutePath,
            "--no-cache-dir",
            "--no-update"
        )
        paths.quickJsBin?.let { qjs ->
            if (qjs.exists()) {
                ytdlpCmd.add("--js-runtimes")
                ytdlpCmd.add("quickjs:${qjs.absolutePath}")
            }
        }
        val lowData = isLowDataMode()
        val formatSpec = if (lowData) {
            "bestaudio[abr<=96]/bestaudio[abr<=128]/bestaudio/best"
        } else {
            "bestaudio/best"
        }
        val bufSize = if (lowData) "8K" else "16K"
        val targetKbps = streamBitrateKbps().coerceIn(8, 192)

        ytdlpCmd.addAll(
            listOf(
                "--no-playlist",
                "--no-warnings",
                "--no-part",
                "--buffer-size",
                bufSize,
                "--socket-timeout",
                "10",
                "--retries",
                "5",
                "--fragment-retries",
                "5",
                "--retry-sleep",
                "1",
                "--http-chunk-size",
                HttpRangeStreamFetcher.DEFAULT_CHUNK_SIZE_BYTES.toString(),
                "--concurrent-fragments",
                "3",
                "-q",
                "-f",
                formatSpec,
                "-o",
                "-",
                target
            )
        )

        val ffmpegCmd = mutableListOf(
            paths.ffmpegBin.absolutePath,
            "-y",
            "-probesize",
            "262144",
            "-analyzeduration",
            "2000000",
            "-i",
            "pipe:0",
            "-f",
            "mp3",
            "-vn",
            "-b:a",
            "${targetKbps}k"
        )
        if (durationMs > 0L) {
            // Embed ID3v2 TLEN tag up front so Media3 IndexSeeker knows duration & allows seeking from byte 0
            ffmpegCmd.add("-id3v2_version")
            ffmpegCmd.add("3")
            ffmpegCmd.add("-metadata")
            ffmpegCmd.add("TLEN=$durationMs")
        }
        ffmpegCmd.addAll(
            listOf(
                "-write_xing",
                "0",
                "-flush_packets",
                "1",
                outputFile.absolutePath
            )
        )

        val pb1 = ProcessBuilder(ytdlpCmd).apply {
            environment().putAll(paths.env)
            redirectErrorStream(false)
        }
        val pb2 = ProcessBuilder(ffmpegCmd).apply {
            environment().putAll(paths.env)
            redirectErrorStream(false)
        }

        val p1 = pb1.start()
        val p2 = pb2.start()

        val ytdlpErrTail = StringBuilder()
        val ffmpegErrTail = StringBuilder()
        drainStreamTailAsync(p1.errorStream, ytdlpErrTail, "Spoopify-YtdlpErr")
        drainStreamTailAsync(p2.errorStream, ffmpegErrTail, "Spoopify-FfmpegErr")

        val pipeThread = Thread({
            try {
                p1.inputStream.use { input ->
                    p2.outputStream.use { output ->
                        val buf = ByteArray(16384)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            if (cancelToken.get()) break
                            output.write(buf, 0, read)
                            output.flush()
                        }
                    }
                }
            } catch (_: IOException) {
            } finally {
                runCatching { p2.outputStream.close() }
                runCatching { p1.inputStream.close() }
            }
        }, "Spoopify-YtdlpFfmpegPipe").apply {
            isDaemon = true
            start()
        }

        return YtDlpDownloader.StreamProcesses(
            ytdlpProcess = p1,
            ffmpegProcess = p2,
            pipeThread = pipeThread,
            errorSummaryProvider = {
                val yt = synchronized(ytdlpErrTail) { ytdlpErrTail.toString().trim() }
                val ff = synchronized(ffmpegErrTail) { ffmpegErrTail.toString().trim() }
                listOf(yt, ff).filter { it.isNotBlank() }.joinToString(" | ")
            }
        )
    }

    private fun drainStreamTailAsync(stream: InputStream, sink: StringBuilder, threadName: String) {
        Thread({
            try {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val trimmed = line?.trim().orEmpty()
                        if (trimmed.isEmpty()) continue
                        synchronized(sink) {
                            if (sink.isNotEmpty()) sink.append('\n')
                            sink.append(trimmed)
                            if (sink.length > 1500) {
                                sink.delete(0, sink.length - 1500)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }, threadName).apply {
            isDaemon = true
            start()
        }
    }
}
