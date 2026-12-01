package com.spoopify.music.importer

import android.content.Context
import android.os.Build
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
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
    val supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty(),
    val errorMessage: String? = null
)

data class YtDlpBinaryPaths(
    val pythonBin: File,
    val ytdlpScript: File,
    val ffmpegBin: File,
    val quickJsBin: File?,
    val env: Map<String, String>
)

/**
 * Manages Android-native yt-dlp (Python + QuickJS) and FFmpeg binaries per ABI.
 * Separates yt-dlp initialization from FFmpeg extraction so search is never blocked
 * by FFmpeg's 35MB native bundle unzipping on cold start.
 */
class YtDlpAndroidRuntime(context: Context) : MediaRuntimeProvider {

    private val appContext = context.applicationContext
    private val ytDlpInitMutex = Mutex()
    private val ffmpegInitMutex = Mutex()
    private val updateMutex = Mutex()
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val sessionAutoRefreshAttempted = AtomicBoolean(false)

    private val _runtimeInfo = MutableStateFlow(YtDlpRuntimeInfo())
    val runtimeInfo: StateFlow<YtDlpRuntimeInfo> = _runtimeInfo.asStateFlow()

    @Volatile
    private var cachedPaths: YtDlpBinaryPaths? = null
    @Volatile
    private var ffmpegInitialized = false

    suspend fun ensureYtDlpReady(): Result<YtDlpBinaryPaths> = withContext(Dispatchers.IO) {
        cachedPaths?.let { paths ->
            if (paths.pythonBin.exists() && paths.ytdlpScript.exists()) {
                return@withContext Result.success(paths)
            }
        }

        ytDlpInitMutex.withLock {
            cachedPaths?.let { paths ->
                if (paths.pythonBin.exists() && paths.ytdlpScript.exists()) {
                    return@withContext Result.success(paths)
                }
            }

            _runtimeInfo.value = _runtimeInfo.value.copy(
                status = YtDlpRuntimeStatus.INITIALIZING,
                errorMessage = null
            )

            runCatching {
                val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
                val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)
                val pythonBin = File(nativeDir, "libpython.so")
                val ffmpegBin = File(nativeDir, "libffmpeg.so")
                val quickJsBin = File(nativeDir, "libqjs.so").takeIf { it.exists() }

                if (!pythonBin.exists()) {
                    _runtimeInfo.value = YtDlpRuntimeInfo(
                        status = YtDlpRuntimeStatus.UNAVAILABLE,
                        ffmpegAvailable = ffmpegBin.exists(),
                        supportedAbis = abis,
                        errorMessage = "Audio engine unavailable for ABI ${abis.joinToString()}."
                    )
                    error("Audio engine is unavailable for device ABI (${abis.joinToString()}).")
                }

                YoutubeDL.getInstance().init(appContext)

                val baseDir = File(appContext.noBackupFilesDir, "youtubedl-android")
                val packagesDir = File(baseDir, "packages")
                val pythonDir = File(packagesDir, "python")
                val ffmpegDir = File(packagesDir, "ffmpeg")
                val aria2cDir = File(packagesDir, "aria2c")
                val ytdlpScript = File(File(baseDir, "yt-dlp"), "yt-dlp")

                installBundledYtDlpIfNewer(ytdlpScript)

                if (!ytdlpScript.exists()) {
                    error("Audio extractor failed to initialize at ${ytdlpScript.absolutePath}")
                }

                val ldLibraryPath = listOf(
                    "${pythonDir.absolutePath}/usr/lib",
                    "${ffmpegDir.absolutePath}/usr/lib",
                    "${aria2cDir.absolutePath}/usr/lib",
                    nativeDir.absolutePath
                ).joinToString(":")

                val sslCertFile = "${pythonDir.absolutePath}/usr/etc/tls/cert.pem"
                val pythonHome = "${pythonDir.absolutePath}/usr"
                val sysPath = System.getenv("PATH").orEmpty()
                val fullPath = if (sysPath.isNotBlank()) "$sysPath:${nativeDir.absolutePath}" else nativeDir.absolutePath

                val env = mapOf(
                    "LD_LIBRARY_PATH" to ldLibraryPath,
                    "SSL_CERT_FILE" to sslCertFile,
                    "PYTHONHOME" to pythonHome,
                    "HOME" to pythonHome,
                    "TMPDIR" to appContext.cacheDir.absolutePath,
                    "PATH" to fullPath,
                    "PYTHONIOENCODING" to "utf-8"
                )

                val rawVersion = runCatching { YoutubeDL.getInstance().versionName(appContext) }
                    .getOrNull()
                    ?: runCatching { YoutubeDL.getInstance().version(appContext) }.getOrNull()
                val version = if (rawVersion.isNullOrBlank() || isVersionOlderThan(rawVersion, BUNDLED_YTDLP_VERSION)) {
                    prefs.getString(KEY_BUNDLED_VERSION, null) ?: BUNDLED_YTDLP_VERSION
                } else {
                    rawVersion
                }

                val paths = YtDlpBinaryPaths(
                    pythonBin = pythonBin,
                    ytdlpScript = ytdlpScript,
                    ffmpegBin = ffmpegBin,
                    quickJsBin = quickJsBin,
                    env = env
                )
                cachedPaths = paths
                _runtimeInfo.value = YtDlpRuntimeInfo(
                    status = YtDlpRuntimeStatus.READY,
                    ytDlpVersion = version,
                    ffmpegAvailable = ffmpegBin.exists() && ffmpegBin.canExecute(),
                    supportedAbis = abis,
                    errorMessage = null
                )
                paths
            }.onFailure { err ->
                val root = err.cause ?: err
                val readable = root.message?.takeIf { it.isNotBlank() }
                    ?: err.message?.takeIf { it.isNotBlank() }
                    ?: "Failed to initialize audio engine"
                if (_runtimeInfo.value.status != YtDlpRuntimeStatus.UNAVAILABLE) {
                    _runtimeInfo.value = _runtimeInfo.value.copy(
                        status = YtDlpRuntimeStatus.ERROR,
                        errorMessage = readable
                    )
                }
            }
        }
    }

    suspend fun ensureFfmpegReady(): Result<Unit> = withContext(Dispatchers.IO) {
        if (ffmpegInitialized) return@withContext Result.success(Unit)
        val base = ensureYtDlpReady()
        if (base.isFailure) return@withContext Result.failure(base.exceptionOrNull()!!)

        ffmpegInitMutex.withLock {
            if (ffmpegInitialized) return@withContext Result.success(Unit)
            runCatching {
                val ffmpegBin = File(appContext.applicationInfo.nativeLibraryDir, "libffmpeg.so")
                if (ffmpegBin.exists()) {
                    FFmpeg.getInstance().init(appContext)
                }
                ffmpegInitialized = true
                _runtimeInfo.value = _runtimeInfo.value.copy(
                    ffmpegAvailable = ffmpegBin.exists() && ffmpegBin.canExecute()
                )
            }
        }
    }

    suspend fun ensureInitialized(): Result<YtDlpBinaryPaths> {
        val pathsRes = ensureYtDlpReady()
        if (pathsRes.isSuccess) {
            ensureFfmpegReady()
        }
        return pathsRes
    }

    suspend fun updateYtDlp(): Result<String> = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            runCatching {
                ensureYtDlpReady().getOrThrow()
                val status = YoutubeDL.getInstance().updateYoutubeDL(
                    appContext,
                    YoutubeDL.UpdateChannel.STABLE
                )
                prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, System.currentTimeMillis()).apply()
                val version = runCatching { YoutubeDL.getInstance().versionName(appContext) }.getOrNull()
                _runtimeInfo.value = _runtimeInfo.value.copy(
                    ytDlpVersion = version ?: _runtimeInfo.value.ytDlpVersion
                )
                when (status) {
                    YoutubeDL.UpdateStatus.DONE -> "Engine updated (${version ?: "latest"})"
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Engine is already up to date"
                    null -> "Update check completed"
                }
            }
        }
    }

    /**
     * Refreshes yt-dlp in background or after an extraction/403 failure (at most once per app session
     * automatically unless already recent), without overwriting newer OTA versions with older bundles.
     */
    suspend fun refreshYtDlpIfStale(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        if (force) {
            if (!sessionAutoRefreshAttempted.compareAndSet(false, true)) {
                return@withContext false
            }
        } else {
            val lastCheck = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
            if (System.currentTimeMillis() - lastCheck < AUTO_UPDATE_INTERVAL_MS) {
                return@withContext false
            }
        }
        val res = updateYtDlp()
        res.isSuccess
    }

    fun getCachedPaths(): YtDlpBinaryPaths? = cachedPaths

    fun getFfmpegExecutable(): String? {
        val paths = cachedPaths ?: return File(appContext.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            .takeIf { it.exists() }?.absolutePath
        return paths.ffmpegBin.takeIf { it.exists() }?.absolutePath
    }

    private fun installBundledYtDlpIfNewer(ytdlpScript: File) {
        val otaVersion = runCatching { YoutubeDL.getInstance().versionName(appContext) }
            .getOrNull()
            ?: runCatching { YoutubeDL.getInstance().version(appContext) }.getOrNull()
        val installedBundleVer = prefs.getString(KEY_BUNDLED_VERSION, null)
        val missingOrCorrupt = !ytdlpScript.exists() || ytdlpScript.length() < 1_000_000L
        val otaIsNewer = !otaVersion.isNullOrBlank() && !isVersionOlderThan(otaVersion, BUNDLED_YTDLP_VERSION)
        val needBundleCopy = missingOrCorrupt ||
            (!otaIsNewer && installedBundleVer != BUNDLED_YTDLP_VERSION)

        if (!needBundleCopy) return

        runCatching {
            val parent = ytdlpScript.parentFile ?: return
            if (!parent.exists()) parent.mkdirs()
            val tempFile = File(parent, "yt-dlp.tmp")
            appContext.assets.open(BUNDLED_YTDLP_ASSET).use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 32_768)
                }
            }
            if (tempFile.length() >= 1_000_000L) {
                if (ytdlpScript.exists()) ytdlpScript.delete()
                if (!tempFile.renameTo(ytdlpScript)) {
                    tempFile.copyTo(ytdlpScript, overwrite = true)
                    tempFile.delete()
                }
                ytdlpScript.setExecutable(true)
                prefs.edit().putString(KEY_BUNDLED_VERSION, BUNDLED_YTDLP_VERSION).apply()
            } else {
                tempFile.delete()
            }
        }
    }

    companion object {
        const val BUNDLED_YTDLP_VERSION = "2026.11.23"
        private const val BUNDLED_YTDLP_ASSET = "ytdlp_bundle"
        private const val PREFS_NAME = "spoopify_ytdlp_runtime"
        private const val KEY_BUNDLED_VERSION = "bundled_ytdlp_version"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val AUTO_UPDATE_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L

        internal fun isVersionOlderThan(current: String?, target: String): Boolean {
            if (current.isNullOrBlank()) return true
            val curParts = current.trim().removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }
            val tgtParts = target.trim().removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }
            if (curParts.isEmpty() || tgtParts.isEmpty()) return true
            val maxLen = maxOf(curParts.size, tgtParts.size)
            for (i in 0 until maxLen) {
                val c = curParts.getOrElse(i) { 0 }
                val t = tgtParts.getOrElse(i) { 0 }
                if (c != t) return c < t
            }
            return false
        }
    }
}
