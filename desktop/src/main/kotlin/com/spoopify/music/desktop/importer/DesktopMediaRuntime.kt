package com.spoopify.music.desktop.importer

import com.spoopify.music.desktop.data.DesktopPaths
import com.spoopify.music.importer.HttpRangeStreamFetcher
import com.spoopify.music.importer.MediaRuntimeProvider
import com.spoopify.music.importer.YtDlpDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class YtDlpRuntimeStatus {
    NOT_INITIALIZED,
    INITIALIZING,
    READY,
    UNAVAILABLE,
    ERROR
}

data class YtDlpRuntimeInfo(
    val status: YtDlpRuntimeStatus = YtDlpRuntimeStatus.NOT_INITIALIZED,
    val ytDlpVersion: String? = null,
    val ffmpegAvailable: Boolean = false,
    val supportedAbis: List<String> = emptyList(),
    val errorMessage: String? = null
)

/**
 * Unpacks and manages the bundled native `ffmpeg` binary (from `jave-nativebin-*` or system PATH)
 * and bundled `ytdlp_bundle` Python zipapp for Spoopify Desktop.
 */
class DesktopMediaRuntime(
    private val paths: DesktopPaths,
    private val httpClient: OkHttpClient
) : MediaRuntimeProvider {

    private val initMutex = Mutex()
    private val updateMutex = Mutex()

    private val _runtimeInfo = MutableStateFlow(
        YtDlpRuntimeInfo(
            status = YtDlpRuntimeStatus.NOT_INITIALIZED,
            supportedAbis = listOfNotNull(System.getProperty("os.arch"))
        )
    )
    val runtimeInfo: StateFlow<YtDlpRuntimeInfo> = _runtimeInfo.asStateFlow()

    @Volatile
    private var resolvedFfmpegFile: File? = null
    @Volatile
    private var resolvedPythonCmd: String? = null
    @Volatile
    private var resolvedYtDlpFile: File? = null
    @Volatile
    private var resolvedYtDlpStandalone: Boolean = false

    private fun isWindowsOs(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun bundledAppBinDir(): File? {
        val explicitAppDir = (System.getProperty("spoopify.app.dir")?.takeIf { it.isNotBlank() }
            ?: System.getenv("SPOOPIFY_APP_DIR")?.takeIf { it.isNotBlank() })
            ?.let { File(it, "bin") }
        if (explicitAppDir != null && explicitAppDir.isDirectory) return explicitAppDir
        val javaHomeParent = System.getProperty("java.home")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it).parentFile?.let { root -> File(root, "bin") } }
        return javaHomeParent?.takeIf { it.isDirectory }
    }

    suspend fun ensureFfmpegReady(): Result<File> = withContext(Dispatchers.IO) {
        resolvedFfmpegFile?.takeIf { it.exists() && it.canExecute() }?.let {
            return@withContext Result.success(it)
        }
        initMutex.withLock {
            resolvedFfmpegFile?.takeIf { it.exists() && it.canExecute() }?.let {
                return@withContext Result.success(it)
            }
            _runtimeInfo.value = _runtimeInfo.value.copy(status = YtDlpRuntimeStatus.INITIALIZING, errorMessage = null)
            runCatching {
                val ff = resolveOrUnpackFfmpeg()
                    ?: throw IllegalStateException("FFmpeg binary could not be initialized on this desktop.")
                resolvedFfmpegFile = ff
                ensurePythonAndYtDlpLocked()
                val ver = readYtDlpVersionLocked()
                _runtimeInfo.value = YtDlpRuntimeInfo(
                    status = YtDlpRuntimeStatus.READY,
                    ytDlpVersion = ver,
                    ffmpegAvailable = true,
                    supportedAbis = listOfNotNull(System.getProperty("os.arch")),
                    errorMessage = null
                )
                ff
            }.onFailure { err ->
                _runtimeInfo.value = _runtimeInfo.value.copy(
                    status = YtDlpRuntimeStatus.ERROR,
                    errorMessage = err.message ?: "Audio engine unavailable"
                )
            }
        }
    }

    suspend fun ensureYtDlpReady(): Result<Unit> = withContext(Dispatchers.IO) {
        val ff = ensureFfmpegReady()
        if (ff.isFailure) return@withContext Result.failure(ff.exceptionOrNull()!!)
        initMutex.withLock {
            ensurePythonAndYtDlpLocked()
            Result.success(Unit)
        }
    }

    suspend fun updateEngine(): Result<String> = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            runCatching {
                ensureYtDlpReady()
                val win = isWindowsOs()
                val writableTarget = if (win) File(paths.binDir, "yt-dlp.exe") else File(paths.binDir, "yt-dlp")
                val canUpdate = win || (resolvedPythonCmd != null && resolvedYtDlpFile != null)
                if (!canUpdate) {
                    return@runCatching "Native FFmpeg ready (${resolvedFfmpegFile?.name ?: "ok"})"
                }
                val latestUrl = if (win) {
                    "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe"
                } else {
                    "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp"
                }
                val req = Request.Builder().url(latestUrl).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Update check returned HTTP ${resp.code}")
                    }
                    val bytes = resp.body?.bytes() ?: throw IllegalStateException("Empty update payload")
                    if (bytes.size < 1_000_000) throw IllegalStateException("Unexpected updater size")
                    val tmp = File(paths.binDir, "${writableTarget.name}.tmp")
                    tmp.writeBytes(bytes)
                    if (writableTarget.exists()) writableTarget.delete()
                    if (!tmp.renameTo(writableTarget)) {
                        tmp.copyTo(writableTarget, overwrite = true)
                        tmp.delete()
                    }
                    writableTarget.setExecutable(true)
                }
                resolvedYtDlpFile = writableTarget
                resolvedYtDlpStandalone = win
                val ver = readYtDlpVersionLocked() ?: "latest"
                _runtimeInfo.value = _runtimeInfo.value.copy(
                    status = YtDlpRuntimeStatus.READY,
                    ytDlpVersion = ver,
                    ffmpegAvailable = resolvedFfmpegFile?.exists() == true,
                    errorMessage = null
                )
                "Engine updated ($ver)"
            }
        }
    }

    fun getFfmpegPath(): String? = resolvedFfmpegFile?.takeIf { it.exists() }?.absolutePath
    fun getPythonCommand(): String? = resolvedPythonCmd
    fun getYtDlpPath(): String? = resolvedYtDlpFile?.takeIf { it.exists() }?.absolutePath

    fun buildYtDlpCommandPrefix(): List<String>? {
        val bin = resolvedYtDlpFile?.takeIf { it.exists() } ?: return null
        if (resolvedYtDlpStandalone || bin.name.endsWith(".exe", ignoreCase = true)) {
            return listOf(bin.absolutePath)
        }
        val py = resolvedPythonCmd ?: return null
        return listOf(py, "-u", bin.absolutePath)
    }

    private fun resolveOrUnpackFfmpeg(): File? {
        val win = isWindowsOs()
        val exeName = if (win) "ffmpeg.exe" else "ffmpeg"

        // 0. Check pre-bundled native executable packaged beside Spoopify.exe (avoids duplicating into APPDATA)
        bundledAppBinDir()?.let { appBin ->
            val bundled = File(appBin, exeName)
            if (bundled.exists() && bundled.length() > 500_000L && bundled.canExecute()) {
                return bundled
            }
        }

        val cached = File(paths.binDir, exeName)
        if (cached.exists() && cached.length() > 500_000L && cached.canExecute()) {
            return cached
        }

        // 1. Unpack static binary shipped in `ws.schild:jave-nativebin-*` classpath resource
        val resourceCandidates = if (win) {
            listOf(
                "ws/schild/jave/nativebin/ffmpeg-amd64.exe",
                "ws/schild/jave/nativebin/ffmpeg-x86_64.exe",
                "ws/schild/jave/nativebin/ffmpeg-arm64.exe"
            )
        } else {
            listOf(
                "ws/schild/jave/nativebin/ffmpeg-amd64",
                "ws/schild/jave/nativebin/ffmpeg-x86_64",
                "ws/schild/jave/nativebin/ffmpeg-arm64",
                "ws/schild/jave/nativebin/ffmpeg-amd64.exe"
            )
        }
        val cl = DesktopMediaRuntime::class.java.classLoader
        for (resPath in resourceCandidates) {
            val stream = cl.getResourceAsStream(resPath) ?: continue
            val tmp = File(paths.binDir, "$exeName.tmp")
            runCatching {
                stream.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out, bufferSize = 65_536) }
                }
                if (tmp.length() > 500_000L) {
                    if (cached.exists()) cached.delete()
                    if (!tmp.renameTo(cached)) {
                        tmp.copyTo(cached, overwrite = true)
                        tmp.delete()
                    }
                    cached.setExecutable(true)
                    return cached
                } else {
                    tmp.delete()
                }
            }
        }

        // 2. Fallback to system PATH `ffmpeg`
        val extraDirs = if (win) {
            listOfNotNull(
                System.getenv("ProgramFiles")?.let { "$it\\ffmpeg\\bin" },
                System.getenv("LOCALAPPDATA")?.let { "$it\\Microsoft\\WinGet\\Links" }
            )
        } else {
            listOf("/usr/bin", "/usr/local/bin", "/opt/homebrew/bin")
        }
        val sysPaths = (System.getenv("PATH").orEmpty().split(File.pathSeparator) + extraDirs)
            .filter { it.isNotBlank() }
            .distinct()
        for (dir in sysPaths) {
            val cand = File(dir, exeName)
            if (cand.exists() && cand.canExecute()) return cand
        }
        return null
    }

    private fun ensurePythonAndYtDlpLocked() {
        val win = isWindowsOs()
        if (win) {
            // Prefer standalone `yt-dlp.exe` in writable APPDATA bin (user updates) or bundled app bin (zero Python required)
            val userExe = File(paths.binDir, "yt-dlp.exe")
            val bundledExe = bundledAppBinDir()?.let { File(it, "yt-dlp.exe") }
            val pathExe = System.getenv("PATH").orEmpty()
                .split(File.pathSeparator)
                .filter { it.isNotBlank() }
                .map { File(it, "yt-dlp.exe") }
                .firstOrNull { it.exists() && it.length() > 1_000_000L }

            val chosenExe = listOfNotNull(userExe, bundledExe, pathExe)
                .firstOrNull { it.exists() && it.length() > 1_000_000L }
            if (chosenExe != null) {
                resolvedYtDlpFile = chosenExe
                resolvedYtDlpStandalone = true
                return
            }
        }

        if (resolvedPythonCmd == null) {
            val pyCandidates = if (win) {
                listOf("python", "python3", "py")
            } else {
                listOf("python3", "/usr/bin/python3", "/usr/local/bin/python3", "python")
            }
            resolvedPythonCmd = pyCandidates.firstOrNull { cmd ->
                runCatching {
                    val p = ProcessBuilder(cmd, "--version").redirectErrorStream(true).start()
                    p.waitFor() == 0
                }.getOrDefault(false)
            }
        }
        val target = File(paths.binDir, "yt-dlp")
        if (!target.exists() || target.length() < 1_000_000L) {
            DesktopMediaRuntime::class.java.classLoader.getResourceAsStream("ytdlp_bundle")?.use { input ->
                val tmp = File(paths.binDir, "yt-dlp.tmp")
                tmp.outputStream().use { out -> input.copyTo(out, bufferSize = 32_768) }
                if (tmp.length() >= 1_000_000L) {
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    target.setExecutable(true)
                } else {
                    tmp.delete()
                }
            }
        }
        if (target.exists() && target.length() >= 1_000_000L) {
            resolvedYtDlpFile = target
            resolvedYtDlpStandalone = false
        }
    }

    private fun readYtDlpVersionLocked(): String? {
        val prefix = buildYtDlpCommandPrefix() ?: return null
        return runCatching {
            val p = ProcessBuilder(prefix + "--version").redirectErrorStream(true).start()
            val ver = p.inputStream.bufferedReader().readText().trim().lines().firstOrNull()?.trim()
            if (p.waitFor() == 0 && !ver.isNullOrBlank()) ver else null
        }.getOrNull()
    }
}

/**
 * Desktop [YtDlpDownloader.YtDlpExecutor] using native bundled FFmpeg for instantaneous
 * progressive audio transcoding/piping plus local Python `ytdlp_bundle` as Stage-2 fallback.
 */
class DesktopYtDlpExecutor(
    private val runtime: DesktopMediaRuntime,
    private val isLowDataMode: () -> Boolean = { false },
    private val streamBitrateKbps: () -> Int = { 192 }
) : YtDlpDownloader.YtDlpExecutor {

    private val runningProcesses = ConcurrentHashMap<String, Process>()

    override val managesFfmpegAndJsInternally: Boolean
        get() = false

    override suspend fun ensureReady(): Result<Unit> = runtime.ensureYtDlpReady()
    override suspend fun ensureFfmpegReady(): Result<Unit> = runtime.ensureFfmpegReady().map { Unit }
    override fun ffmpegLocation(): String? = runtime.getFfmpegPath()

    override fun cancelProcessById(processId: String) {
        runningProcesses.remove(processId)?.let { p ->
            runCatching { p.destroyForcibly() }
        }
    }

    override fun execute(
        target: String,
        options: List<Pair<String, String?>>,
        processId: String?,
        cancelToken: AtomicBoolean?,
        onLine: ((Float, String) -> Unit)?
    ): YtDlpDownloader.ExecutionOutput {
        val prefix = runtime.buildYtDlpCommandPrefix()
            ?: return YtDlpDownloader.ExecutionOutput(1, "", "yt-dlp fallback unavailable")
        val cmd = prefix.toMutableList().apply { add("--no-update") }
        for ((flag, value) in options) {
            cmd.add(flag)
            if (value != null) cmd.add(value)
        }
        cmd.add(target)

        val pid = processId ?: "desktop_yt_${UUID.randomUUID()}"
        val proc = ProcessBuilder(cmd).start()
        runningProcesses[pid] = proc
        if (cancelToken?.get() == true) {
            runCatching { proc.destroyForcibly() }
        }
        val errBuf = StringBuilder()
        drainStreamAsync(proc.errorStream, errBuf, "Desktop-YtdlpErr")
        val outBuf = StringBuilder()
        BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (cancelToken?.get() == true) {
                    runCatching { proc.destroyForcibly() }
                    break
                }
                val ln = line.orEmpty()
                if (outBuf.isNotEmpty()) outBuf.append('\n')
                outBuf.append(ln)
                val pct = parsePercent(ln) ?: -1f
                onLine?.invoke(pct, ln)
            }
        }
        val exit = runCatching { proc.waitFor() }.getOrDefault(1)
        runningProcesses.remove(pid)
        if (cancelToken?.get() == true) {
            throw InterruptedException("Download cancelled by user")
        }
        return YtDlpDownloader.ExecutionOutput(exitCode = exit, stdout = outBuf.toString(), stderr = synchronized(errBuf) { errBuf.toString() })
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
        val out = runCatching {
            execute(
                target = target,
                options = listOf(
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
                ),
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
        val ff = runtime.getFfmpegPath() ?: throw IllegalStateException("FFmpeg binary unavailable")
        val targetKbps = bitrateKbps.coerceIn(8, 320)
        val extLower = inputExt.trim().lowercase()
        val cmd = mutableListOf(ff, "-y", "-fflags", "+nobuffer", "-loglevel", "error", "-nostdin")
        when (extLower) {
            "webm", "ogg" -> cmd.addAll(listOf("-probesize", "32768", "-analyzeduration", "300000", "-f", extLower))
            "mp3", "aac" -> cmd.addAll(listOf("-probesize", "32768", "-analyzeduration", "300000"))
            else -> cmd.addAll(listOf("-probesize", "98304", "-analyzeduration", "500000"))
        }
        cmd.addAll(listOf("-i", "pipe:0", "-f", "mp3", "-vn", "-b:a", "${targetKbps}k"))
        if (durationMs > 0L) {
            cmd.addAll(listOf("-id3v2_version", "3", "-metadata", "TLEN=$durationMs"))
        }
        cmd.addAll(listOf("-write_xing", "0", "-flush_packets", "1", "pipe:1"))
        val proc = ProcessBuilder(cmd).start()
        val errTail = StringBuilder()
        drainStreamAsync(proc.errorStream, errTail, "Desktop-FfmpegPipeErr")
        return YtDlpDownloader.FfmpegPipeProcess(
            process = proc,
            inputStream = proc.outputStream,
            outputStream = proc.inputStream,
            errorSummaryProvider = { synchronized(errTail) { errTail.toString().trim() } }
        )
    }

    override fun startStreamPipeline(
        target: String,
        outputFile: File,
        cancelToken: AtomicBoolean
    ): YtDlpDownloader.StreamProcesses = startStreamPipeline(target, outputFile, cancelToken, 0L)

    override fun startStreamPipeline(
        target: String,
        outputFile: File,
        cancelToken: AtomicBoolean,
        durationMs: Long
    ): YtDlpDownloader.StreamProcesses {
        val prefix = runtime.buildYtDlpCommandPrefix() ?: throw IllegalStateException("yt-dlp runtime unavailable")
        val ff = runtime.getFfmpegPath() ?: throw IllegalStateException("FFmpeg unavailable")
        val lowData = isLowDataMode()
        val formatSpec = if (lowData) "bestaudio[abr<=96]/bestaudio[abr<=128]/bestaudio/best" else "bestaudio/best"
        val bufSize = if (lowData) "8K" else "16K"
        val targetKbps = streamBitrateKbps().coerceIn(8, 192)

        val ytCmd = prefix + listOf(
            "--no-cache-dir", "--no-update",
            "--no-playlist", "--no-warnings", "--no-part",
            "--buffer-size", bufSize, "--socket-timeout", "10",
            "--retries", "5", "--fragment-retries", "5", "--retry-sleep", "1",
            "--http-chunk-size", HttpRangeStreamFetcher.DEFAULT_CHUNK_SIZE_BYTES.toString(),
            "--concurrent-fragments", "3",
            "-q", "-f", formatSpec, "-o", "-", target
        )
        val ffCmd = mutableListOf(
            ff, "-y", "-probesize", "262144", "-analyzeduration", "2000000",
            "-i", "pipe:0", "-f", "mp3", "-vn", "-b:a", "${targetKbps}k"
        )
        if (durationMs > 0L) {
            ffCmd.addAll(listOf("-id3v2_version", "3", "-metadata", "TLEN=$durationMs"))
        }
        ffCmd.addAll(listOf("-write_xing", "0", "-flush_packets", "1", outputFile.absolutePath))

        val p1 = ProcessBuilder(ytCmd).start()
        val p2 = ProcessBuilder(ffCmd).start()
        val ytErr = StringBuilder()
        val ffErr = StringBuilder()
        drainStreamAsync(p1.errorStream, ytErr, "Desktop-YtdlpStreamErr")
        drainStreamAsync(p2.errorStream, ffErr, "Desktop-FfmpegStreamErr")

        val pipeThread = Thread({
            try {
                p1.inputStream.use { input ->
                    p2.outputStream.use { out ->
                        val buf = ByteArray(16384)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            if (cancelToken.get()) break
                            out.write(buf, 0, n)
                            out.flush()
                        }
                    }
                }
            } catch (_: IOException) {
            } finally {
                runCatching { p2.outputStream.close() }
                runCatching { p1.inputStream.close() }
            }
        }, "Desktop-YtdlpFfmpegPipe").apply { isDaemon = true; start() }

        return YtDlpDownloader.StreamProcesses(
            ytdlpProcess = p1,
            ffmpegProcess = p2,
            pipeThread = pipeThread,
            errorSummaryProvider = {
                listOf(synchronized(ytErr) { ytErr.toString().trim() }, synchronized(ffErr) { ffErr.toString().trim() })
                    .filter { it.isNotBlank() }
                    .joinToString(" | ")
            }
        )
    }

    private fun parsePercent(line: String): Float? {
        val pctIdx = line.indexOf('%')
        if (pctIdx <= 0) return null
        val spaceIdx = line.lastIndexOf(' ', pctIdx - 1)
        if (spaceIdx < 0) return null
        return line.substring(spaceIdx + 1, pctIdx).trim().toFloatOrNull()
    }

    private fun drainStreamAsync(stream: InputStream, sink: StringBuilder, name: String) {
        Thread({
            runCatching {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                    var ln: String?
                    while (reader.readLine().also { ln = it } != null) {
                        val clean = ln?.trim().orEmpty()
                        if (clean.isEmpty()) continue
                        synchronized(sink) {
                            if (sink.isNotEmpty()) sink.append('\n')
                            sink.append(clean)
                            if (sink.length > 1500) sink.delete(0, sink.length - 1500)
                        }
                    }
                }
            }
        }, name).apply { isDaemon = true; start() }
    }
}
