package com.spoopify.music.audio

import com.spoopify.music.domain.model.ActiveDownloadInfo
import com.spoopify.music.domain.model.DownloadDiagnosticsSnapshot
import com.spoopify.music.domain.model.PipelineState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock

/**
 * Coordinates active streaming/downloading sessions across YtDlpDownloader,
 * ImportManager, PlaybackController, and ExoPlayer's GrowingFileDataSource.
 */
object GrowingDownloadRegistry {

    interface CancellableHandle {
        fun cancel()
    }

    class ActiveSession(
        val trackId: String,
        val sourceUrl: String,
        val title: String,
        val artist: String,
        val filePath: String,
        val isStreamPlayback: Boolean,
        @Volatile
        var isManualDownload: Boolean = false,
        @Volatile
        var bitrateKbps: Int = 192,
        @Volatile
        var durationMs: Long = 0L,
        val isDownloading: AtomicBoolean = AtomicBoolean(true),
        val isCancelled: AtomicBoolean = AtomicBoolean(false),
        val isFailed: AtomicBoolean = AtomicBoolean(false),
        val sessionId: String = UUID.randomUUID().toString(),
        val createdAtMs: Long = System.currentTimeMillis()
    ) {
        val dataLock: ReentrantLock = ReentrantLock()
        val dataCondition: Condition = dataLock.newCondition()

        @Volatile
        var handle: CancellableHandle? = null
        @Volatile
        var errorMessage: String? = null

        @Volatile
        var streamSpec: com.spoopify.music.importer.YtDlpDownloader.ExtractedStreamSpec? = null
        @Volatile
        var streamHttpClient: OkHttpClient? = null
        @Volatile
        var onSpecAuthRefresh: ((AtomicBoolean) -> com.spoopify.music.importer.YtDlpDownloader.ExtractedStreamSpec?)? = null
        val supportsRange: AtomicBoolean = AtomicBoolean(true)
        val isRangeSeekActive: AtomicBoolean = AtomicBoolean(false)
        val seekWaitEpoch: AtomicLong = AtomicLong(0L)
        @Volatile
        var httpRangeCache: SessionHttpRangeCache? = null

        @Volatile
        var networkBytesDownloaded: Long = 0L
        @Volatile
        var totalRemoteBytes: Long = -1L
        @Volatile
        var downloadThroughputBps: Long = 0L
        @Volatile
        var lastNetworkDataTimestampMs: Long = 0L
        @Volatile
        var ffmpegInputBytes: Long = 0L
        @Volatile
        var ffmpegOutputBytes: Long = 0L
        @Volatile
        var bytesWrittenToSource: Long = 0L
        @Volatile
        var playableDurationMs: Long = 0L
        @Volatile
        var isPlayerBuffering: Boolean = false
        @Volatile
        var timeToFirstAudioMs: Long? = null
        @Volatile
        var totalStallMs: Long = 0L
        @Volatile
        var retryCount: Int = 0
        @Volatile
        var lastRetryReason: String? = null
        @Volatile
        var formatLabel: String = ""
        @Volatile
        var resolutionSource: String = ""
        @Volatile
        var playPressedAtMs: Long = 0L
        @Volatile
        var searchResultSelectedAtMs: Long = 0L
        @Volatile
        var resolutionStartedAtMs: Long = 0L
        @Volatile
        var resolutionCompletedAtMs: Long = 0L
        @Volatile
        var firstConnectionAtMs: Long = 0L
        @Volatile
        var firstAudioBytesAtMs: Long = 0L
        @Volatile
        var firstValidMp3FrameAtMs: Long = 0L
        @Volatile
        var playerPreparedAtMs: Long = 0L
        @Volatile
        var firstAudiblePlaybackAtMs: Long = 0L

        fun signalDataChanged() {
            dataLock.lock()
            try {
                dataCondition.signalAll()
            } finally {
                dataLock.unlock()
            }
        }

        fun bumpSeekEpoch() {
            seekWaitEpoch.incrementAndGet()
            signalDataChanged()
        }

        fun snapshot(): DownloadDiagnosticsSnapshot = DownloadDiagnosticsSnapshot(
            sessionId = sessionId,
            networkBytesDownloaded = networkBytesDownloaded,
            totalRemoteBytes = totalRemoteBytes,
            downloadThroughputBps = downloadThroughputBps,
            lastNetworkDataTimestampMs = lastNetworkDataTimestampMs,
            ffmpegInputBytes = ffmpegInputBytes,
            ffmpegOutputBytes = ffmpegOutputBytes,
            bytesWrittenToSource = bytesWrittenToSource,
            playableDurationMs = playableDurationMs,
            isPlayerBuffering = isPlayerBuffering,
            timeToFirstAudioMs = timeToFirstAudioMs,
            totalStallMs = totalStallMs,
            retryCount = retryCount,
            lastRetryReason = lastRetryReason,
            formatLabel = formatLabel,
            resolutionSource = resolutionSource,
            playPressedAtMs = playPressedAtMs,
            searchResultSelectedAtMs = searchResultSelectedAtMs,
            resolutionStartedAtMs = resolutionStartedAtMs,
            resolutionCompletedAtMs = resolutionCompletedAtMs,
            firstConnectionAtMs = firstConnectionAtMs,
            firstAudioBytesAtMs = firstAudioBytesAtMs,
            firstValidMp3FrameAtMs = firstValidMp3FrameAtMs,
            playerPreparedAtMs = playerPreparedAtMs,
            firstAudiblePlaybackAtMs = firstAudiblePlaybackAtMs
        )
    }

    private val sessionsByPath = ConcurrentHashMap<String, ActiveSession>()
    private val sessionsByTrackId = ConcurrentHashMap<String, ActiveSession>()
    private val retainedSeekCaches = ConcurrentHashMap<String, SessionHttpRangeCache>()
    private val lastDiagnosticsByTrackId = ConcurrentHashMap<String, DownloadDiagnosticsSnapshot>()

    private val _activeDownloads = MutableStateFlow<Map<String, ActiveDownloadInfo>>(emptyMap())
    val activeDownloads: StateFlow<Map<String, ActiveDownloadInfo>> = _activeDownloads.asStateFlow()

    private fun normalizePath(path: String): String {
        return runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }
    }

    fun recordSeekDiagnostic(
        event: String,
        trackId: String?,
        seekGen: Long,
        targetMs: Long,
        playerState: Int? = null,
        withinHorizon: Boolean? = null,
        rangeSeek: Boolean = false,
        detail: String? = null
    ) {
        val sessionIdShort = trackId?.let { sessionsByTrackId[it]?.sessionId?.take(8) } ?: "-"
        val thread = Thread.currentThread().name
        val msg = "event=$event gen=$seekGen targetMs=$targetMs state=${playerState ?: -1} " +
            "withinHorizon=$withinHorizon rangeSeek=$rangeSeek session=$sessionIdShort thread=$thread" +
            (detail?.takeIf { it.isNotBlank() }?.let { " detail=$it" } ?: "")
        runCatching { java.util.logging.Logger.getLogger("SpoopifySeek").fine(msg) }
    }

    fun registerSession(
        trackId: String,
        sourceUrl: String,
        title: String,
        artist: String,
        filePath: String,
        isStreamPlayback: Boolean,
        isManualDownload: Boolean = !isStreamPlayback,
        bitrateKbps: Int = 192,
        durationMs: Long = 0L,
        playPressedAtMs: Long = System.currentTimeMillis(),
        searchResultSelectedAtMs: Long = 0L
    ): ActiveSession {
        val normPath = normalizePath(filePath)
        val session = ActiveSession(
            trackId = trackId,
            sourceUrl = sourceUrl,
            title = title,
            artist = artist,
            filePath = normPath,
            isStreamPlayback = isStreamPlayback,
            isManualDownload = isManualDownload,
            bitrateKbps = bitrateKbps.coerceIn(8, 320),
            durationMs = durationMs.coerceAtLeast(0L)
        ).apply {
            this.playPressedAtMs = playPressedAtMs.takeIf { it > 0L } ?: createdAtMs
            this.searchResultSelectedAtMs = searchResultSelectedAtMs.coerceAtLeast(0L)
        }
        sessionsByPath[normPath] = session
        if (filePath != normPath) {
            sessionsByPath[filePath] = session
        }
        sessionsByTrackId[trackId] = session
        updateInfo(
            session = session,
            state = if (isStreamPlayback) PipelineState.PREPARING_AUDIO else PipelineState.DOWNLOADING,
            progress = 0.05f,
            message = if (isStreamPlayback) "Loading..." else "Downloading..."
        )
        return session
    }

    fun attachStreamSpec(
        trackId: String,
        spec: com.spoopify.music.importer.YtDlpDownloader.ExtractedStreamSpec,
        httpClient: OkHttpClient? = null
    ) {
        val session = sessionsByTrackId[trackId] ?: return
        session.streamSpec = spec
        if (httpClient != null) {
            session.streamHttpClient = httpClient
        }
        session.httpRangeCache?.let { cache ->
            cache.streamSpec = spec
        }
        if (spec.contentLength > 0L && session.totalRemoteBytes <= 0L) {
            session.totalRemoteBytes = spec.contentLength
        }
        session.signalDataChanged()
    }

    fun getOrCreateRangeCache(trackId: String): SessionHttpRangeCache? {
        val session = sessionsByTrackId[trackId]
        if (session == null) {
            return retainedSeekCaches[trackId]
        }
        val spec = session.streamSpec ?: return retainedSeekCaches[trackId]
        val client = session.streamHttpClient ?: return retainedSeekCaches[trackId]
        session.httpRangeCache?.let { existing ->
            existing.streamSpec = spec
            retainedSeekCaches[trackId] = existing
            return existing
        }
        synchronized(session) {
            session.httpRangeCache?.let { existing ->
                existing.streamSpec = spec
                retainedSeekCaches[trackId] = existing
                return existing
            }
            val created = SessionHttpRangeCache(
                trackId = trackId,
                streamSpec = spec,
                httpClient = client,
                supportsRangeFlag = session.supportsRange,
                localSeedFile = File(session.filePath),
                onSpecAuthRefresh = session.onSpecAuthRefresh
            )
            session.httpRangeCache = created
            retainedSeekCaches[trackId] = created
            return created
        }
    }

    fun getSeekCache(trackId: String): SessionHttpRangeCache? {
        return sessionsByTrackId[trackId]?.httpRangeCache ?: retainedSeekCaches[trackId]
    }

    fun releaseSeekCaches(exceptTrackId: String? = null) {
        val keys = retainedSeekCaches.keys.toList()
        for (id in keys) {
            if (exceptTrackId != null && id == exceptTrackId) continue
            // Only release if no active session holds it, or cancelSession will clean it separately
            if (!sessionsByTrackId.containsKey(id)) {
                retainedSeekCaches.remove(id)?.clear()
            }
        }
    }

    fun activateRangeSeek(trackId: String) {
        val session = sessionsByTrackId[trackId] ?: return
        session.isRangeSeekActive.set(true)
        session.signalDataChanged()
    }

    fun awaitStreamSpec(
        trackId: String,
        timeoutMs: Long = 6_000L,
        shouldAbort: () -> Boolean = { false }
    ): com.spoopify.music.importer.YtDlpDownloader.ExtractedStreamSpec? {
        val session = sessionsByTrackId[trackId] ?: return null
        session.streamSpec?.let { return it }
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (!shouldAbort() &&
            session.isDownloading.get() &&
            !session.isCancelled.get() &&
            !session.isFailed.get()
        ) {
            session.streamSpec?.let { return it }
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0L) break
            val lock = session.dataLock
            lock.lock()
            try {
                if (session.streamSpec == null && !shouldAbort() && session.isDownloading.get()) {
                    session.dataCondition.await(minOf(rem, 150L), TimeUnit.MILLISECONDS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return session.streamSpec
            } finally {
                lock.unlock()
            }
        }
        return session.streamSpec
    }

    fun getSessionForPath(filePath: String): ActiveSession? {
        if (filePath.isBlank()) return null
        return sessionsByPath[filePath] ?: sessionsByPath[normalizePath(filePath)]
    }

    fun getSessionForTrack(trackId: String): ActiveSession? = sessionsByTrackId[trackId]

    fun getActiveStreamSessionForTrack(trackId: String): ActiveSession? {
        return sessionsByTrackId[trackId]?.takeIf {
            it.isStreamPlayback && !it.isCancelled.get() && !it.isFailed.get()
        }
    }

    fun findActiveStreamBySourceUrl(sourceUrl: String): ActiveSession? {
        if (sourceUrl.isBlank()) return null
        return sessionsByTrackId.values.firstOrNull {
            it.sourceUrl.equals(sourceUrl, ignoreCase = true) && it.isDownloading.get() && it.isStreamPlayback
        }
    }

    fun findActiveBySourceUrl(sourceUrl: String): ActiveSession? {
        if (sourceUrl.isBlank()) return null
        return sessionsByTrackId.values.firstOrNull {
            it.sourceUrl.equals(sourceUrl, ignoreCase = true) && it.isDownloading.get()
        }
    }

    /**
     * Promotes an active background playback stream to a user-initiated manual download
     * so switching tracks will not cancel it and UI shows real download progress.
     */
    fun promoteToManualDownload(trackId: String): Boolean {
        val session = sessionsByTrackId[trackId] ?: return false
        session.isManualDownload = true
        val existing = _activeDownloads.value[trackId]
        updateInfo(
            session = session,
            state = existing?.pipelineState ?: PipelineState.DOWNLOADING,
            progress = existing?.progress ?: 0.25f,
            message = existing?.statusMessage?.ifBlank { "Downloading..." } ?: "Downloading...",
            bytesWritten = existing?.bytesWritten ?: 0L,
            errorMessage = existing?.errorMessage
        )
        return true
    }

    fun isActivelyDownloadingPath(filePath: String): Boolean {
        val s = getSessionForPath(filePath) ?: return false
        return s.isDownloading.get()
    }

    /**
     * Returns the playable duration horizon in milliseconds while a track is progressively downloading,
     * or null when the download is complete (full duration seekable).
     */
    fun getPlayableHorizonMs(
        trackId: String?,
        filePath: String?,
        bufferedPosMs: Long,
        totalDurationMs: Long
    ): Long? {
        val session = trackId?.let { getSessionForTrack(it) }
            ?: filePath?.takeIf { it.isNotBlank() }?.let { getSessionForPath(it) }
            ?: return null
        if (!session.isDownloading.get() || session.isRangeSeekActive.get()) return null
        // Avoid synchronous Main-Thread disk stat() syscalls during active streaming; fall back to File length only before first append.
        val bytesWritten = session.bytesWrittenToSource.takeIf { it > 0L }
            ?: runCatching { File(session.filePath).let { if (it.exists()) it.length() else 0L } }.getOrDefault(0L)
        val effectiveTotal = totalDurationMs.takeIf { it > 0L } ?: session.durationMs
        return estimatePlayableDurationMs(
            bytesWritten = bytesWritten,
            bitrateKbps = session.bitrateKbps,
            bufferedPosMs = bufferedPosMs,
            totalDurationMs = effectiveTotal
        )
    }

    fun estimatePlayableDurationMs(
        bytesWritten: Long,
        bitrateKbps: Int,
        bufferedPosMs: Long,
        totalDurationMs: Long
    ): Long {
        val kbps = bitrateKbps.coerceIn(8, 320).toLong()
        // Reserve 2 KB for ID3v2 tags + partial final frame cushion (800 ms) so seeks stay inside complete frames.
        val audioBytes = (bytesWritten - 2048L).coerceAtLeast(0L)
        val rawDiskMs = (audioBytes * 8L) / kbps
        val safeDiskMs = (rawDiskMs - 800L).coerceAtLeast(0L)
        val horizon = maxOf(bufferedPosMs.coerceAtLeast(0L), safeDiskMs)
        return if (totalDurationMs > 1000L) {
            horizon.coerceAtMost((totalDurationMs - 350L).coerceAtLeast(0L))
        } else {
            horizon
        }
    }

    fun updateProgress(
        trackId: String,
        state: PipelineState,
        progress: Float,
        message: String,
        bytesWritten: Long = 0L,
        errorMessage: String? = null
    ) {
        val session = sessionsByTrackId[trackId] ?: return
        if (bytesWritten > 0L) {
            session.bytesWrittenToSource = maxOf(session.bytesWrittenToSource, bytesWritten)
            session.playableDurationMs = estimatePlayableDurationMs(
                bytesWritten = session.bytesWrittenToSource,
                bitrateKbps = session.bitrateKbps,
                bufferedPosMs = 0L,
                totalDurationMs = session.durationMs
            )
            session.signalDataChanged()
        }
        if (errorMessage != null) session.errorMessage = errorMessage
        updateInfo(session, state, progress, message, maxOf(bytesWritten, session.bytesWrittenToSource), errorMessage)
    }

    fun notifyDataAppended(trackId: String, bytesWritten: Long) {
        val session = sessionsByTrackId[trackId] ?: return
        if (bytesWritten > session.bytesWrittenToSource) {
            session.bytesWrittenToSource = bytesWritten
            session.playableDurationMs = estimatePlayableDurationMs(
                bytesWritten = bytesWritten,
                bitrateKbps = session.bitrateKbps,
                bufferedPosMs = 0L,
                totalDurationMs = session.durationMs
            )
        }
        session.signalDataChanged()
    }

    fun updateNetworkMetrics(
        trackId: String,
        networkBytesDownloaded: Long,
        totalRemoteBytes: Long,
        throughputBps: Long,
        lastNetworkTimestampMs: Long,
        retryCount: Int = 0,
        lastRetryReason: String? = null,
        formatLabel: String? = null
    ) {
        val session = sessionsByTrackId[trackId] ?: return
        session.networkBytesDownloaded = networkBytesDownloaded
        session.totalRemoteBytes = totalRemoteBytes
        session.downloadThroughputBps = throughputBps
        if (lastNetworkTimestampMs > 0L) {
            session.lastNetworkDataTimestampMs = lastNetworkTimestampMs
        }
        session.retryCount = retryCount
        if (lastRetryReason != null) session.lastRetryReason = lastRetryReason
        if (!formatLabel.isNullOrBlank()) session.formatLabel = formatLabel
    }

    fun updateFfmpegMetrics(
        trackId: String,
        ffmpegInputBytes: Long,
        ffmpegOutputBytes: Long,
        bytesWrittenToSource: Long
    ) {
        val session = sessionsByTrackId[trackId] ?: return
        session.ffmpegInputBytes = ffmpegInputBytes
        session.ffmpegOutputBytes = ffmpegOutputBytes
        if (bytesWrittenToSource > 0L) {
            session.bytesWrittenToSource = maxOf(session.bytesWrittenToSource, bytesWrittenToSource)
            session.playableDurationMs = estimatePlayableDurationMs(
                bytesWritten = session.bytesWrittenToSource,
                bitrateKbps = session.bitrateKbps,
                bufferedPosMs = 0L,
                totalDurationMs = session.durationMs
            )
        }
        session.signalDataChanged()
    }

    fun markResolutionStarted(trackId: String) {
        val session = sessionsByTrackId[trackId] ?: return
        if (session.resolutionStartedAtMs == 0L) {
            session.resolutionStartedAtMs = System.currentTimeMillis()
        }
    }

    fun markResolutionCompleted(trackId: String, source: String) {
        val session = sessionsByTrackId[trackId] ?: return
        val now = System.currentTimeMillis()
        if (session.resolutionStartedAtMs == 0L) session.resolutionStartedAtMs = now
        if (session.resolutionCompletedAtMs == 0L) session.resolutionCompletedAtMs = now
        if (source.isNotBlank()) session.resolutionSource = source
    }

    fun markFirstConnectionEstablished(trackId: String) {
        val session = sessionsByTrackId[trackId] ?: return
        if (session.firstConnectionAtMs == 0L) {
            session.firstConnectionAtMs = System.currentTimeMillis()
        }
    }

    fun markFirstAudioBytesReceived(trackId: String) {
        val session = sessionsByTrackId[trackId] ?: return
        val now = System.currentTimeMillis()
        if (session.firstConnectionAtMs == 0L) session.firstConnectionAtMs = now
        if (session.firstAudioBytesAtMs == 0L) session.firstAudioBytesAtMs = now
    }

    fun markFirstValidMp3FrameWritten(trackId: String) {
        val session = sessionsByTrackId[trackId] ?: return
        if (session.firstValidMp3FrameAtMs == 0L) {
            session.firstValidMp3FrameAtMs = System.currentTimeMillis()
        }
    }

    fun markPlayerPrepared(trackId: String) {
        val session = sessionsByTrackId[trackId] ?: return
        if (session.playerPreparedAtMs == 0L) {
            session.playerPreparedAtMs = System.currentTimeMillis()
        }
    }

    fun recordFirstAudioStarted(trackId: String): Long? {
        val session = sessionsByTrackId[trackId] ?: return null
        val existing = session.timeToFirstAudioMs
        if (existing != null) return existing
        val now = System.currentTimeMillis()
        if (session.firstAudiblePlaybackAtMs == 0L) {
            session.firstAudiblePlaybackAtMs = now
        }
        val anchor = session.playPressedAtMs.takeIf { it > 0L }
            ?: session.searchResultSelectedAtMs.takeIf { it > 0L }
            ?: session.createdAtMs
        val ttfa = (now - anchor).coerceAtLeast(0L)
        session.timeToFirstAudioMs = ttfa
        lastDiagnosticsByTrackId[trackId] = session.snapshot()
        return ttfa
    }

    fun setPlayerBuffering(trackId: String, buffering: Boolean) {
        val session = sessionsByTrackId[trackId] ?: return
        session.isPlayerBuffering = buffering
        lastDiagnosticsByTrackId[trackId] = session.snapshot()
    }

    fun recordPlayerStall(trackId: String, stallDeltaMs: Long) {
        if (stallDeltaMs <= 0L) return
        val session = sessionsByTrackId[trackId] ?: return
        session.totalStallMs += stallDeltaMs
        lastDiagnosticsByTrackId[trackId] = session.snapshot()
    }

    fun getDiagnostics(trackId: String?): DownloadDiagnosticsSnapshot? {
        if (trackId.isNullOrBlank()) return null
        return sessionsByTrackId[trackId]?.snapshot() ?: lastDiagnosticsByTrackId[trackId]
    }

    fun markCompleted(trackId: String, filePath: String? = null) {
        val session = sessionsByTrackId[trackId]
        if (session != null) {
            session.isDownloading.set(false)
            // Keep retainedSeekCaches entry alive if PlaybackController is actively playing spoopify-seek://
            // so in-progress seeks do not fail when the background offline download completes.
            if (!session.isRangeSeekActive.get()) {
                session.httpRangeCache?.clear()
                session.httpRangeCache = null
                retainedSeekCaches.remove(trackId)
            } else {
                session.httpRangeCache?.let { retainedSeekCaches[trackId] = it }
            }
            val bytes = File(filePath ?: session.filePath).let { if (it.exists()) it.length() else 0L }
            if (bytes > 0L) {
                session.bytesWrittenToSource = maxOf(session.bytesWrittenToSource, bytes)
                if (session.durationMs > 0L) {
                    session.playableDurationMs = session.durationMs
                }
            }
            session.signalDataChanged()
            lastDiagnosticsByTrackId[trackId] = session.snapshot()
            updateInfo(
                session = session,
                state = PipelineState.COMPLETED,
                progress = 1f,
                message = "Saved to library",
                bytesWritten = bytes
            )
            sessionsByPath.remove(session.filePath, session)
            sessionsByTrackId.remove(trackId, session)
        }
    }

    fun markFailed(trackId: String, errorMessage: String) {
        val session = sessionsByTrackId[trackId]
        if (session != null) {
            session.isFailed.set(true)
            session.isDownloading.set(false)
            session.errorMessage = errorMessage
            session.signalDataChanged()
            lastDiagnosticsByTrackId[trackId] = session.snapshot()
            updateInfo(
                session = session,
                state = PipelineState.FAILED,
                progress = 0f,
                message = "Download failed",
                errorMessage = errorMessage
            )
            sessionsByPath.remove(session.filePath, session)
            sessionsByTrackId.remove(trackId, session)
        }
    }

    fun cancelByTrackId(trackId: String) {
        val session = sessionsByTrackId[trackId] ?: return
        if (sessionsByTrackId.remove(trackId, session)) {
            cancelSession(session)
        }
    }

    fun cancelBySourceUrl(sourceUrl: String) {
        if (sourceUrl.isBlank()) return
        sessionsByTrackId.values
            .filter { it.sourceUrl.equals(sourceUrl, ignoreCase = true) }
            .forEach { cancelByTrackId(it.trackId) }
    }

    fun cancelActiveStreamPlaybacks(exceptTrackId: String? = null) {
        sessionsByTrackId.values
            .filter { it.isStreamPlayback && !it.isManualDownload && it.trackId != exceptTrackId }
            .forEach { cancelByTrackId(it.trackId) }
    }

    fun cancelAll() {
        sessionsByTrackId.keys.toList().forEach { cancelByTrackId(it) }
        releaseSeekCaches(exceptTrackId = null)
    }

    private fun cancelSession(session: ActiveSession) {
        session.isCancelled.set(true)
        session.isDownloading.set(false)
        runCatching { session.handle?.cancel() }
        runCatching { session.httpRangeCache?.clear() }
        retainedSeekCaches.remove(session.trackId)?.let { cache ->
            if (cache !== session.httpRangeCache) runCatching { cache.clear() }
        }
        session.httpRangeCache = null
        session.signalDataChanged()
        if (session.isStreamPlayback) {
            runCatching { File(session.filePath).delete() }
        }
        sessionsByPath.remove(session.filePath, session)
        sessionsByTrackId.remove(session.trackId, session)
        lastDiagnosticsByTrackId[session.trackId] = session.snapshot()
        updateInfo(
            session = session,
            state = PipelineState.CANCELLED,
            progress = 0f,
            message = "Cancelled"
        )
    }

    private fun updateInfo(
        session: ActiveSession,
        state: PipelineState,
        progress: Float,
        message: String,
        bytesWritten: Long = 0L,
        errorMessage: String? = null
    ) {
        val snapshot = session.snapshot()
        lastDiagnosticsByTrackId[session.trackId] = snapshot
        val info = ActiveDownloadInfo(
            trackId = session.trackId,
            sourceUrl = session.sourceUrl,
            title = session.title,
            artist = session.artist,
            filePath = session.filePath,
            pipelineState = state,
            progress = progress.coerceIn(0f, 1f),
            statusMessage = message,
            bytesWritten = bytesWritten,
            errorMessage = errorMessage,
            isManualDownload = session.isManualDownload,
            diagnostics = snapshot
        )
        _activeDownloads.update { current ->
            val currentSession = sessionsByTrackId[session.trackId]
            if (currentSession != null && currentSession !== session) {
                return@update current
            }
            if (state == PipelineState.COMPLETED || state == PipelineState.CANCELLED) {
                current - session.trackId
            } else {
                current + (session.trackId to info)
            }
        }
    }
}
