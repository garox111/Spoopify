package com.spoopify.music.domain.model

enum class ImportSourceType {
    LOCAL_FILE,
    LOCAL_FOLDER,
    DEVICE_SCAN,
    DIRECT_URL
}

enum class ImportStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class PipelineState {
    IDLE,
    RESOLVING_METADATA,
    SEARCHING,
    MATCH_FOUND,
    PREPARING_AUDIO,
    STREAMING,
    DOWNLOADING,
    PLAYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class DownloadStatus {
    NONE,
    QUEUED,
    STREAMING,
    DOWNLOADING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadDiagnosticsSnapshot(
    val sessionId: String = "",
    val networkBytesDownloaded: Long = 0L,
    val totalRemoteBytes: Long = -1L,
    val downloadThroughputBps: Long = 0L,
    val lastNetworkDataTimestampMs: Long = 0L,
    val ffmpegInputBytes: Long = 0L,
    val ffmpegOutputBytes: Long = 0L,
    val bytesWrittenToSource: Long = 0L,
    val playableDurationMs: Long = 0L,
    val isPlayerBuffering: Boolean = false,
    val timeToFirstAudioMs: Long? = null,
    val totalStallMs: Long = 0L,
    val retryCount: Int = 0,
    val lastRetryReason: String? = null,
    val formatLabel: String = "",
    val resolutionSource: String = "",
    val playPressedAtMs: Long = 0L,
    val searchResultSelectedAtMs: Long = 0L,
    val resolutionStartedAtMs: Long = 0L,
    val resolutionCompletedAtMs: Long = 0L,
    val firstConnectionAtMs: Long = 0L,
    val firstAudioBytesAtMs: Long = 0L,
    val firstValidMp3FrameAtMs: Long = 0L,
    val playerPreparedAtMs: Long = 0L,
    val firstAudiblePlaybackAtMs: Long = 0L
) {
    val resolutionDurationMs: Long?
        get() = if (resolutionStartedAtMs > 0L && resolutionCompletedAtMs >= resolutionStartedAtMs) {
            resolutionCompletedAtMs - resolutionStartedAtMs
        } else null

    val connectionDurationMs: Long?
        get() = if (resolutionCompletedAtMs > 0L && firstConnectionAtMs >= resolutionCompletedAtMs) {
            firstConnectionAtMs - resolutionCompletedAtMs
        } else null

    val networkToFirstFrameDurationMs: Long?
        get() = if (firstAudioBytesAtMs > 0L && firstValidMp3FrameAtMs >= firstAudioBytesAtMs) {
            firstValidMp3FrameAtMs - firstAudioBytesAtMs
        } else null

    val startupSummaryLine: String?
        get() {
            val parts = mutableListOf<String>()
            if (resolutionSource.isNotBlank()) parts.add(resolutionSource)
            resolutionDurationMs?.let { parts.add("Resolve ${it}ms") }
            connectionDurationMs?.let { parts.add("Connect ${it}ms") }
            networkToFirstFrameDurationMs?.let { parts.add("Decode ${it}ms") }
            timeToFirstAudioMs?.let { parts.add("Total ${it}ms") }
            return if (parts.isEmpty()) null else parts.joinToString(" • ")
        }
}

data class ActiveDownloadInfo(
    val trackId: String,
    val sourceUrl: String,
    val title: String,
    val artist: String,
    val filePath: String,
    val pipelineState: PipelineState = PipelineState.IDLE,
    val progress: Float = 0f,
    val statusMessage: String = "",
    val bytesWritten: Long = 0L,
    val errorMessage: String? = null,
    val isManualDownload: Boolean = false,
    val diagnostics: DownloadDiagnosticsSnapshot = DownloadDiagnosticsSnapshot()
) {
    val isActive: Boolean
        get() = pipelineState in setOf(
            PipelineState.RESOLVING_METADATA,
            PipelineState.SEARCHING,
            PipelineState.MATCH_FOUND,
            PipelineState.PREPARING_AUDIO,
            PipelineState.STREAMING,
            PipelineState.DOWNLOADING,
            PipelineState.PLAYING
        )
}

data class ImportJob(
    val id: String,
    val sourceType: ImportSourceType,
    val sourceUri: String,
    val title: String,
    val status: ImportStatus,
    val progress: Float = 0f,
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val trackId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

data class SpotifyLinkMetadata(
    val url: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val contentType: String
)

data class PlaybackUiState(
    val currentTrack: Track? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isPlaybackConfirmed: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playableLimitMs: Long? = null,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val autoplayEnabled: Boolean = true,
    val playbackSpeed: Float = 1.0f,
    val sourceLabel: String = "Library",
    val sleepTimerRemainingMs: Long? = null,
    val errorMessage: String? = null,
    val pipelineState: PipelineState = PipelineState.IDLE,
    val streamStatusMessage: String? = null,
    val streamProgress: Float = 0f,
    val downloadDiagnostics: DownloadDiagnosticsSnapshot? = null
)

data class EqualizerState(
    val isAvailable: Boolean = false,
    val enabled: Boolean = false,
    val bandCount: Int = 0,
    val minLevelMb: Int = -1500,
    val maxLevelMb: Int = 1500,
    val bandCenterFreqHz: List<Int> = emptyList(),
    val bandLevelsMb: List<Int> = emptyList(),
    val presets: List<String> = emptyList(),
    val currentPresetIndex: Int = -1,
    val bassBoostAvailable: Boolean = false,
    val bassBoostStrength: Int = 0
)
