package com.spoopify.music.desktop.importer

import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.desktop.audio.DesktopPlaybackController
import com.spoopify.music.desktop.data.DesktopDatabase
import com.spoopify.music.desktop.data.DesktopMusicRepository
import com.spoopify.music.desktop.data.DesktopPaths
import com.spoopify.music.desktop.data.DesktopSettingsRepository
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.ImportJob
import com.spoopify.music.domain.model.ImportSourceType
import com.spoopify.music.domain.model.ImportStatus
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PipelineState
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.AudioFormatSupport
import com.spoopify.music.importer.ExternalMetadataResolver
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.YtDlpDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Full Spoopify Desktop importer & streaming/download coordinator:
 * - Local files & recursive folder scan with FFmpeg metadata + embedded art + SHA-256 deduplication
 * - Direct audio URL & YouTube/Spotify/SoundCloud/Jamendo link downloads
 * - Instant progressive `streamAndDownload` for search / Jam playback
 * - Low-bitrate transcoding (8–24 kbps) & per-job cancellation/retry
 */
class DesktopImportManager(
    private val paths: DesktopPaths,
    private val db: DesktopDatabase,
    private val musicRepository: DesktopMusicRepository,
    private val artworkManager: DesktopArtworkManager,
    private val metadataExtractor: DesktopMetadataExtractor,
    private val settingsRepository: DesktopSettingsRepository,
    private val httpClient: OkHttpClient,
    val onlineSearchService: OnlineMusicSearchService,
    val externalMetadataResolver: ExternalMetadataResolver,
    val ytDlpDownloader: YtDlpDownloader
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tracksDir = paths.tracksDir.apply { mkdirs() }
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeJobMeta = ConcurrentHashMap<String, Pair<String, String>>()

    val jobsFlow: Flow<List<ImportJob>> = db.observeImportJobs()

    fun getTracksStorageBytes(): Long = tracksDir.listFiles()?.sumOf { it.length() } ?: 0L

    fun importLocalFiles(files: List<File>) {
        if (files.isEmpty()) return
        val jobId = UUID.randomUUID().toString()
        val label = if (files.size == 1) files.first().name else "${files.size} audio files"
        launchJob(jobId, ImportSourceType.LOCAL_FILE, files.first().absolutePath, label) {
            var importedCount = 0
            var duplicateCount = 0
            var skippedCount = 0
            var lastTrackId: String? = null

            files.forEachIndexed { idx, file ->
                coroutineContext.ensureActive()
                val base = idx.toFloat() / files.size.coerceAtLeast(1)
                updateJob(jobId, ImportSourceType.LOCAL_FILE, file.absolutePath, label, ImportStatus.RUNNING, base, "Importing ${file.name}...")
                when (val outcome = importSingleLocalFile(file)) {
                    is SingleImportOutcome.Imported -> {
                        importedCount++
                        lastTrackId = outcome.trackId
                    }
                    is SingleImportOutcome.Duplicate -> duplicateCount++
                    is SingleImportOutcome.Skipped -> skippedCount++
                }
            }
            val summary = buildSummary(importedCount, duplicateCount, skippedCount)
            if (importedCount == 0 && duplicateCount == 0) {
                throw IllegalStateException("No supported audio files found ($skippedCount skipped).")
            }
            updateJob(jobId, ImportSourceType.LOCAL_FILE, files.first().absolutePath, label, ImportStatus.COMPLETED, 1f, summary, trackId = lastTrackId)
        }
    }

    fun importLocalFolder(folder: File) {
        if (!folder.exists() || !folder.isDirectory) return
        val jobId = UUID.randomUUID().toString()
        val label = "Folder: ${folder.name}"
        launchJob(jobId, ImportSourceType.LOCAL_FOLDER, folder.absolutePath, label) {
            updateJob(jobId, ImportSourceType.LOCAL_FOLDER, folder.absolutePath, label, ImportStatus.RUNNING, 0.05f, "Scanning folder...")
            val audioFiles = folder.walkTopDown()
                .filter { it.isFile && AudioFormatSupport.isSupportedExtension(it.name) }
                .toList()
            if (audioFiles.isEmpty()) {
                throw IllegalStateException("No supported audio files found inside ${folder.name}.")
            }
            var imported = 0
            var duplicates = 0
            var skipped = 0
            var lastTrackId: String? = null
            audioFiles.forEachIndexed { idx, file ->
                coroutineContext.ensureActive()
                val progress = 0.1f + (idx.toFloat() / audioFiles.size.coerceAtLeast(1)) * 0.85f
                updateJob(jobId, ImportSourceType.LOCAL_FOLDER, folder.absolutePath, label, ImportStatus.RUNNING, progress, "Importing ${idx + 1}/${audioFiles.size}: ${file.name}")
                when (val outcome = importSingleLocalFile(file)) {
                    is SingleImportOutcome.Imported -> {
                        imported++
                        lastTrackId = outcome.trackId
                    }
                    is SingleImportOutcome.Duplicate -> duplicates++
                    is SingleImportOutcome.Skipped -> skipped++
                }
            }
            val summary = buildSummary(imported, duplicates, skipped)
            updateJob(jobId, ImportSourceType.LOCAL_FOLDER, folder.absolutePath, label, ImportStatus.COMPLETED, 1f, summary, trackId = lastTrackId)
        }
    }

    fun scanDefaultMusicFolders() {
        val home = File(System.getProperty("user.home").orEmpty())
        val candidates = listOf(File(home, "Music"), File(home, "Downloads"))
            .filter { it.exists() && it.isDirectory }
        if (candidates.isEmpty()) return
        val jobId = UUID.randomUUID().toString()
        val label = "Music & Downloads Scan"
        launchJob(jobId, ImportSourceType.DEVICE_SCAN, candidates.first().absolutePath, label) {
            updateJob(jobId, ImportSourceType.DEVICE_SCAN, candidates.first().absolutePath, label, ImportStatus.RUNNING, 0.05f, "Scanning system music folders...")
            val files = candidates.flatMap { dir ->
                dir.walkTopDown()
                    .filter { it.isFile && AudioFormatSupport.isSupportedExtension(it.name) && it.length() > 16_384L }
                    .toList()
            }.distinctBy { it.absolutePath }
            if (files.isEmpty()) {
                throw IllegalStateException("No music files found in Music or Downloads folders.")
            }
            var imported = 0
            var duplicates = 0
            var skipped = 0
            var lastId: String? = null
            files.forEachIndexed { idx, file ->
                coroutineContext.ensureActive()
                val pct = 0.08f + (idx.toFloat() / files.size) * 0.88f
                if (idx % 5 == 0 || idx == files.lastIndex) {
                    updateJob(jobId, ImportSourceType.DEVICE_SCAN, file.absolutePath, label, ImportStatus.RUNNING, pct, "Scanning ${idx + 1}/${files.size}: ${file.name}")
                }
                when (val outcome = importSingleLocalFile(file)) {
                    is SingleImportOutcome.Imported -> { imported++; lastId = outcome.trackId }
                    is SingleImportOutcome.Duplicate -> duplicates++
                    is SingleImportOutcome.Skipped -> skipped++
                }
            }
            updateJob(jobId, ImportSourceType.DEVICE_SCAN, candidates.first().absolutePath, label, ImportStatus.COMPLETED, 1f, buildSummary(imported, duplicates, skipped), trackId = lastId)
        }
    }

    fun importFromDirectUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) return
        val jobId = UUID.randomUUID().toString()
        val quality = settingsRepository.getSnapshot().audioQuality
        val fallbackTitle = runCatching { URI(trimmed).path.substringAfterLast('/').ifBlank { trimmed } }.getOrDefault(trimmed)

        launchJob(jobId, ImportSourceType.DIRECT_URL, trimmed, fallbackTitle) {
            updateJob(jobId, ImportSourceType.DIRECT_URL, trimmed, fallbackTitle, ImportStatus.RUNNING, 0.05f, "Inspecting link...")
            val spMeta = if (externalMetadataResolver.isSpotifyUrl(trimmed)) {
                externalMetadataResolver.resolveSpotifyOEmbed(trimmed).getOrNull()
            } else null
            val savedTrack = if (YtDlpDownloader.isLikelyDirectAudioFile(trimmed)) {
                downloadDirectAudioFile(jobId, trimmed, spMeta?.title, spMeta?.artist, spMeta?.thumbnailUrl, quality)
            } else {
                val target = if (spMeta != null) {
                    if (!spMeta.artist.equals("Spotify", true) && spMeta.artist.isNotBlank()) {
                        "${spMeta.artist} - ${spMeta.title} Official Audio"
                    } else "${spMeta.title} Official Audio"
                } else trimmed
                downloadViaYtDlp(jobId, target, trimmed, spMeta?.title, spMeta?.artist, null, 0L, spMeta?.thumbnailUrl, quality)
            }
            updateJob(jobId, ImportSourceType.DIRECT_URL, trimmed, savedTrack.title, ImportStatus.COMPLETED, 1f, "Imported \"${savedTrack.title}\"", trackId = savedTrack.id)
        }
    }

    fun playTrackWithBackgroundDownload(
        result: OnlineSearchResult,
        playbackController: DesktopPlaybackController,
        sourceLabel: String = result.matchedSourceLabel,
        searchResultSelectedAtMs: Long = 0L,
        onStatusUpdate: ((PipelineState, String, Float) -> Unit)? = null
    ) {
        val playPressedAtMs = System.currentTimeMillis()
        val effectiveSelectedAtMs = if (searchResultSelectedAtMs > 0L) searchResultSelectedAtMs else playPressedAtMs
        val sourceUrl = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        scope.launch {
            val existing = musicRepository.findBySourceUrl(sourceUrl)
                ?: musicRepository.findDuplicate("", "", result.title, result.artist, result.durationMs, sourceUrl)
            if (existing != null) {
                val active = GrowingDownloadRegistry.getSessionForTrack(existing.id)
                if (existing.isLocalAudioReady(active != null)) {
                    withContext(Dispatchers.Main.immediate) {
                        playbackController.playTrack(existing, null, sourceLabel)
                    }
                    return@launch
                }
                if (active != null && active.isDownloading.get() && active.isStreamPlayback) {
                    val streamTarget = if (existing.filePath == active.filePath) existing else existing.copy(filePath = active.filePath, downloadStatus = DownloadStatus.STREAMING)
                    withContext(Dispatchers.Main.immediate) {
                        playbackController.playTrack(streamTarget, null, sourceLabel)
                    }
                    return@launch
                }
            }

            val activeByUrl = GrowingDownloadRegistry.findActiveStreamBySourceUrl(sourceUrl)
            if (activeByUrl != null) {
                val tr = musicRepository.getTrackById(activeByUrl.trackId)?.let { dbTrack ->
                    if (dbTrack.isLocalAudioReady(false)) dbTrack
                    else dbTrack.copy(filePath = activeByUrl.filePath, downloadStatus = DownloadStatus.STREAMING)
                } ?: Track(
                    id = activeByUrl.trackId,
                    title = result.title,
                    artist = result.artist,
                    album = result.album.ifBlank { result.sourceEngine.displayName },
                    durationMs = result.durationMs,
                    filePath = activeByUrl.filePath,
                    artworkPath = result.artworkUrl,
                    mimeType = "audio/mpeg",
                    sourceUrl = sourceUrl,
                    downloadStatus = DownloadStatus.STREAMING
                )
                withContext(Dispatchers.Main.immediate) {
                    playbackController.playTrack(tr, null, sourceLabel)
                }
                return@launch
            }

            val existingManualActive = existing?.let {
                GrowingDownloadRegistry.getSessionForTrack(it.id)?.takeIf { s -> !s.isStreamPlayback && s.isDownloading.get() }
            }
            val trackId = when {
                existingManualActive != null -> "${existing.id}__play"
                existing != null -> existing.id
                else -> UUID.randomUUID().toString()
            }
            val tag = UUID.randomUUID().toString().replace("-", "").take(8)
            val destFile = File(tracksDir, "${trackId}_$tag.mp3")
            val streamingTrack = Track(
                id = trackId,
                title = result.title,
                artist = result.artist,
                album = result.album.ifBlank { result.sourceEngine.displayName },
                durationMs = result.durationMs,
                filePath = destFile.absolutePath,
                artworkPath = existing?.artworkPath ?: result.artworkUrl,
                mimeType = "audio/mpeg",
                sourceUrl = sourceUrl,
                isFavorite = existing?.isFavorite ?: false,
                downloadStatus = DownloadStatus.STREAMING
            )
            playTrackWithBackgroundDownload(
                track = streamingTrack,
                playbackController = playbackController,
                sourceLabel = sourceLabel,
                artworkUrl = result.artworkUrl,
                playPressedAtMs = playPressedAtMs,
                searchResultSelectedAtMs = effectiveSelectedAtMs,
                onStatusUpdate = onStatusUpdate
            )
        }
    }

    fun playTrackWithBackgroundDownload(
        track: Track,
        playbackController: DesktopPlaybackController,
        sourceLabel: String = track.album.ifBlank { "Online" },
        artworkUrl: String? = track.artworkPath?.takeIf { it.startsWith("http", ignoreCase = true) },
        playPressedAtMs: Long = System.currentTimeMillis(),
        searchResultSelectedAtMs: Long = 0L,
        onStatusUpdate: ((PipelineState, String, Float) -> Unit)? = null
    ) {
        val activeStreamSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
        if (track.isLocalAudioReady(activeStreamSession != null)) {
            scope.launch(Dispatchers.Main.immediate) { playbackController.playTrack(track, null, sourceLabel) }
            return
        }
        if (activeStreamSession != null && activeStreamSession.isDownloading.get()) {
            val activeTrack = track.copy(filePath = activeStreamSession.filePath, downloadStatus = DownloadStatus.STREAMING)
            scope.launch(Dispatchers.Main.immediate) { playbackController.playTrack(activeTrack, null, sourceLabel) }
            return
        }
        val sourceUrl = track.sourceUrl.orEmpty()
        val existingByUrl = if (sourceUrl.isNotBlank()) GrowingDownloadRegistry.findActiveStreamBySourceUrl(sourceUrl) else null
        if (existingByUrl != null && existingByUrl.isDownloading.get()) {
            val activeTrack = track.copy(id = existingByUrl.trackId, filePath = existingByUrl.filePath, downloadStatus = DownloadStatus.STREAMING)
            scope.launch(Dispatchers.Main.immediate) { playbackController.playTrack(activeTrack, null, sourceLabel) }
            return
        }

        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = track.id)

        val candidate = track.filePath.takeIf { it.isNotBlank() && !it.startsWith("http") }?.let { File(it) }
        val inTracks = candidate != null && candidate.parentFile?.absolutePath == tracksDir.absolutePath && candidate.name.contains("_")
        val destFile = if (inTracks && candidate != null && GrowingDownloadRegistry.getSessionForPath(candidate.absolutePath) == null) {
            candidate
        } else {
            val tag = UUID.randomUUID().toString().replace("-", "").take(8)
            File(tracksDir, "${track.id}_$tag.mp3")
        }
        destFile.parentFile?.mkdirs()

        val streamingTrack = track.copy(
            filePath = destFile.absolutePath,
            mimeType = "audio/mpeg",
            downloadStatus = DownloadStatus.STREAMING
        )
        val session = GrowingDownloadRegistry.registerSession(
            trackId = streamingTrack.id,
            sourceUrl = sourceUrl,
            title = streamingTrack.title,
            artist = streamingTrack.artist,
            filePath = destFile.absolutePath,
            isStreamPlayback = true,
            isManualDownload = false,
            bitrateKbps = ytDlpDownloader.effectiveStreamBitrateKbps(),
            durationMs = streamingTrack.durationMs,
            playPressedAtMs = playPressedAtMs,
            searchResultSelectedAtMs = searchResultSelectedAtMs
        )
        val jobId = "stream_${streamingTrack.id}_${session.sessionId.take(6)}"
        activeJobMeta[jobId] = streamingTrack.id to sourceUrl

        scope.launch(Dispatchers.Main.immediate) {
            playbackController.playTrack(streamingTrack, null, sourceLabel)
        }

        val job = scope.launch {
            try {
                val target = when {
                    sourceUrl.contains("spotify.com", true) && streamingTrack.title.isNotBlank() -> {
                        if (!streamingTrack.artist.equals("Spotify", true) && streamingTrack.artist.isNotBlank()) {
                            "${streamingTrack.artist} - ${streamingTrack.title} Official Audio"
                        } else "${streamingTrack.title} Official Audio"
                    }
                    sourceUrl.isNotBlank() -> sourceUrl
                    else -> "${streamingTrack.artist} - ${streamingTrack.title}"
                }
                val playStarted = AtomicBoolean(false)
                val completionSignal = CompletableDeferred<Unit>()
                var latestProgress = 0.15f

                val dl = ytDlpDownloader.streamAndDownload(
                    urlOrQuery = target,
                    outputFile = destFile,
                    cancelToken = session.isCancelled,
                    knownTitle = streamingTrack.title.takeIf { it.isNotBlank() },
                    knownArtist = streamingTrack.artist.takeIf { it.isNotBlank() },
                    knownDurationMs = streamingTrack.durationMs,
                    progressCallback = { state, msg, pct ->
                        latestProgress = pct
                        GrowingDownloadRegistry.updateProgress(
                            trackId = streamingTrack.id,
                            state = state,
                            progress = pct,
                            message = msg,
                            bytesWritten = if (destFile.exists()) destFile.length() else 0L
                        )
                        onStatusUpdate?.invoke(state, msg, pct)
                    },
                    onReadyToPlay = {
                        if (playStarted.compareAndSet(false, true)) {
                            GrowingDownloadRegistry.updateProgress(
                                trackId = streamingTrack.id,
                                state = PipelineState.STREAMING,
                                progress = latestProgress,
                                message = "Playing...",
                                bytesWritten = if (destFile.exists()) destFile.length() else 0L
                            )
                            onStatusUpdate?.invoke(PipelineState.STREAMING, "Playing...", latestProgress)
                        }
                    },
                    onComplete = { dlResult ->
                        scope.launch {
                            try {
                                val finalFile = dlResult.audioFile
                                if (!finalFile.exists() || !finalFile.canRead() || finalFile.length() < 1024L) {
                                    throw IllegalStateException("Downloaded audio file missing or empty.")
                                }
                                val meta = runCatching { metadataExtractor.extractFromFile(finalFile, streamingTrack.title) }.getOrNull()
                                val finalDur = when {
                                    meta != null && meta.durationMs > 0L -> meta.durationMs
                                    dlResult.durationMs > 0L -> dlResult.durationMs
                                    else -> streamingTrack.durationMs
                                }
                                val savedArt = meta?.artworkBytes?.let { artworkManager.saveArtwork(it, streamingTrack.id) }
                                    ?: artworkUrl?.let { artworkManager.fetchAndSaveRemoteArtwork(it, streamingTrack.id) }
                                    ?: streamingTrack.artworkPath

                                val completedTrack = streamingTrack.copy(
                                    durationMs = finalDur,
                                    filePath = finalFile.absolutePath,
                                    artworkPath = savedArt,
                                    fileSize = finalFile.length(),
                                    fileHash = DesktopMetadataExtractor.computeSha256(finalFile),
                                    mimeType = meta?.mimeType?.ifBlank { "audio/mpeg" } ?: "audio/mpeg",
                                    sourceUrl = sourceUrl.ifBlank { dlResult.sourceUrl },
                                    downloadStatus = DownloadStatus.COMPLETED
                                )
                                musicRepository.insertTrack(completedTrack)
                                GrowingDownloadRegistry.markCompleted(streamingTrack.id, finalFile.absolutePath)
                                withContext(Dispatchers.Main.immediate) {
                                    playbackController.onDownloadCompletedForTrack(completedTrack)
                                    if (playStarted.compareAndSet(false, true) || dlResult.replacedByFallback) {
                                        playbackController.onFallbackDownloadReady(completedTrack, preservePosition = dlResult.replacedByFallback)
                                    }
                                }
                                onStatusUpdate?.invoke(PipelineState.COMPLETED, "Completed", 1f)
                            } catch (t: Throwable) {
                                val msg = t.message ?: "Save failed"
                                GrowingDownloadRegistry.markFailed(streamingTrack.id, msg)
                                withContext(Dispatchers.Main.immediate) {
                                    playbackController.reportPlaybackError("Unable to play track: $msg")
                                }
                            } finally {
                                completionSignal.complete(Unit)
                            }
                        }
                    },
                    onError = { err ->
                        scope.launch {
                            val msg = err.message ?: "Playback unavailable"
                            GrowingDownloadRegistry.markFailed(streamingTrack.id, msg)
                            runCatching { destFile.delete() }
                            onStatusUpdate?.invoke(PipelineState.FAILED, msg, 0f)
                            withContext(Dispatchers.Main.immediate) {
                                playbackController.reportPlaybackError("Unable to play track: $msg")
                            }
                            completionSignal.complete(Unit)
                        }
                    }
                )
                session.handle = dl
                if (dl != null) completionSignal.await()
            } catch (_: CancellationException) {
                GrowingDownloadRegistry.cancelByTrackId(streamingTrack.id)
                runCatching { destFile.delete() }
                onStatusUpdate?.invoke(PipelineState.CANCELLED, "Cancelled", 0f)
            } finally {
                activeJobs.remove(jobId)
                activeJobMeta.remove(jobId)
            }
        }
        activeJobs[jobId] = job
    }

    fun downloadOnlineResult(
        result: OnlineSearchResult,
        qualityOverride: AudioQualityProfile? = null,
        onSaved: ((Track) -> Unit)? = null
    ) {
        val sourceUrl = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        if (sourceUrl.isBlank()) return
        val existingDl = GrowingDownloadRegistry.findActiveBySourceUrl(sourceUrl)
        if (existingDl != null) return

        val quality = qualityOverride ?: settingsRepository.getSnapshot().audioQuality
        val jobId = UUID.randomUUID().toString()
        val label = if (result.artist.isNotBlank()) "${result.artist} - ${result.title}" else result.title

        launchJob(jobId, ImportSourceType.DIRECT_URL, sourceUrl, label) {
            val saved = if (YtDlpDownloader.isLikelyDirectAudioFile(sourceUrl)) {
                downloadDirectAudioFile(jobId, sourceUrl, result.title, result.artist, result.artworkUrl, quality)
            } else {
                val target = if (result.sourceEngine.name.equals("SPOTIFY", true)) {
                    "${result.artist} - ${result.title} Official Audio"
                } else sourceUrl
                downloadViaYtDlp(jobId, target, sourceUrl, result.title, result.artist, result.album, result.durationMs, result.artworkUrl, quality)
            }
            updateJob(jobId, ImportSourceType.DIRECT_URL, sourceUrl, saved.title, ImportStatus.COMPLETED, 1f, "Downloaded \"${saved.title}\"", trackId = saved.id)
            onSaved?.invoke(saved)
        }
    }

    private suspend fun downloadViaYtDlp(
        jobId: String,
        target: String,
        sourceUrl: String,
        overrideTitle: String?,
        overrideArtist: String?,
        overrideAlbum: String?,
        overrideDurationMs: Long,
        artworkUrl: String?,
        quality: AudioQualityProfile
    ): Track {
        val existing = musicRepository.findBySourceUrl(sourceUrl)
            ?: overrideTitle?.takeIf { it.isNotBlank() }?.let { t ->
                musicRepository.findDuplicate("", "", t, overrideArtist.orEmpty(), overrideDurationMs, sourceUrl)
            }
        val trackId = existing?.id ?: UUID.randomUUID().toString()
        val destPlaceholder = File(tracksDir, "$trackId.mp3")
        val session = GrowingDownloadRegistry.registerSession(
            trackId = trackId,
            sourceUrl = sourceUrl,
            title = overrideTitle ?: target,
            artist = overrideArtist ?: "Online Audio",
            filePath = destPlaceholder.absolutePath,
            isStreamPlayback = false,
            isManualDownload = true
        )
        activeJobMeta[jobId] = trackId to sourceUrl

        var tempDir: File? = null
        var lastDbJob: Job? = null
        try {
            tempDir = File(paths.httpCacheDir, "ytdlp_dl_$trackId").apply { mkdirs() }
            var lastDbUpdate = 0L
            var lastStage = ""
            val dl = ytDlpDownloader.downloadAudio(
                urlOrQuery = target,
                outputDir = tempDir,
                uuid = trackId,
                cancelToken = session.isCancelled,
                processId = jobId,
                knownTitle = overrideTitle,
                knownArtist = overrideArtist,
                knownDurationMs = overrideDurationMs
            ) { state, msg, prog ->
                GrowingDownloadRegistry.updateProgress(trackId, state, prog, msg)
                val now = System.currentTimeMillis()
                val stageChanged = msg != lastStage && !msg.startsWith("Downloading...")
                if (stageChanged || now - lastDbUpdate >= 350L) {
                    lastDbUpdate = now
                    lastStage = msg
                    lastDbJob = scope.launch {
                        updateJob(jobId, ImportSourceType.DIRECT_URL, sourceUrl, overrideTitle ?: target, ImportStatus.RUNNING, prog, msg, trackId = trackId)
                    }
                }
            }
            lastDbJob?.join()
            coroutineContext.ensureActive()
            val rawFile = dl.audioFile
            if (!rawFile.exists() || rawFile.length() < 1024L) {
                throw IllegalStateException("Downloaded audio file missing or empty.")
            }
            val meta = runCatching { metadataExtractor.extractFromFile(rawFile, overrideTitle ?: dl.title) }.getOrNull()
            val destFile: File
            val mime: String
            if (quality.isLowBitrate) {
                val res = metadataExtractor.transcodeToLowBitrate(rawFile, tracksDir, trackId, quality)
                destFile = res.outputFile
                mime = res.mimeType
            } else {
                val ext = rawFile.extension.ifBlank { "mp3" }
                destFile = File(tracksDir, "$trackId.$ext")
                rawFile.copyTo(destFile, overwrite = true)
                mime = meta?.mimeType?.ifBlank { "audio/mpeg" } ?: "audio/mpeg"
            }
            val savedArt = meta?.artworkBytes?.let { artworkManager.saveArtwork(it, trackId) }
                ?: artworkUrl?.let { artworkManager.fetchAndSaveRemoteArtwork(it, trackId) }
                ?: existing?.artworkPath
            val track = Track(
                id = trackId,
                title = overrideTitle?.takeIf { it.isNotBlank() } ?: (meta?.title ?: dl.title),
                artist = overrideArtist?.takeIf { it.isNotBlank() } ?: (meta?.artist ?: dl.artist),
                album = overrideAlbum?.takeIf { it.isNotBlank() } ?: (meta?.album ?: "Online"),
                albumArtist = meta?.albumArtist.orEmpty(),
                genre = meta?.genre ?: "",
                durationMs = meta?.durationMs?.takeIf { it > 0L } ?: dl.durationMs.takeIf { it > 0L } ?: overrideDurationMs,
                filePath = destFile.absolutePath,
                artworkPath = savedArt,
                fileSize = destFile.length(),
                fileHash = DesktopMetadataExtractor.computeSha256(destFile),
                mimeType = mime,
                sourceUrl = sourceUrl,
                isFavorite = existing?.isFavorite ?: false,
                downloadStatus = DownloadStatus.COMPLETED
            )
            musicRepository.insertTrack(track)
            GrowingDownloadRegistry.markCompleted(trackId, destFile.absolutePath)
            return track
        } catch (t: Throwable) {
            GrowingDownloadRegistry.markFailed(trackId, t.message ?: "Download failed")
            throw t
        } finally {
            runCatching { tempDir?.deleteRecursively() }
        }
    }

    private suspend fun downloadDirectAudioFile(
        jobId: String,
        url: String,
        overrideTitle: String?,
        overrideArtist: String?,
        artworkUrl: String?,
        quality: AudioQualityProfile
    ): Track {
        val trackId = UUID.randomUUID().toString()
        val ext = AudioFormatSupport.inferExtensionFromMimeOrUrl(null, url)
        val rawTmp = File(paths.httpCacheDir, "direct_${trackId}.$ext")
        rawTmp.parentFile?.mkdirs()
        val req = Request.Builder().url(url).header("User-Agent", "Spoopify-Desktop/1.0").build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("Empty response")
            val total = body.contentLength()
            body.byteStream().use { input ->
                FileOutputStream(rawTmp).use { out ->
                    val buf = ByteArray(16 * 1024)
                    var read: Int
                    var downloaded = 0L
                    while (input.read(buf).also { read = it } != -1) {
                        coroutineContext.ensureActive()
                        out.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val pct = (downloaded.toFloat() / total).coerceIn(0f, 0.9f)
                            updateJob(jobId, ImportSourceType.DIRECT_URL, url, overrideTitle ?: rawTmp.name, ImportStatus.RUNNING, pct, "Downloading ${(pct * 100).toInt()}%...", trackId = trackId)
                        }
                    }
                }
            }
        }
        val meta = runCatching { metadataExtractor.extractFromFile(rawTmp, overrideTitle ?: rawTmp.nameWithoutExtension) }.getOrNull()
        val finalFile: File
        val mime: String
        if (quality.isLowBitrate) {
            val res = metadataExtractor.transcodeToLowBitrate(rawTmp, tracksDir, trackId, quality)
            finalFile = res.outputFile
            mime = res.mimeType
            rawTmp.delete()
        } else {
            finalFile = File(tracksDir, "$trackId.$ext")
            rawTmp.copyTo(finalFile, overwrite = true)
            rawTmp.delete()
            mime = meta?.mimeType ?: "audio/mpeg"
        }
        val savedArt = meta?.artworkBytes?.let { artworkManager.saveArtwork(it, trackId) }
            ?: artworkUrl?.let { artworkManager.fetchAndSaveRemoteArtwork(it, trackId) }
        val track = Track(
            id = trackId,
            title = overrideTitle?.takeIf { it.isNotBlank() } ?: (meta?.title ?: rawTmp.nameWithoutExtension),
            artist = overrideArtist?.takeIf { it.isNotBlank() } ?: (meta?.artist ?: "Unknown Artist"),
            album = meta?.album ?: "Single",
            albumArtist = meta?.albumArtist.orEmpty(),
            genre = meta?.genre ?: "",
            durationMs = meta?.durationMs ?: 0L,
            filePath = finalFile.absolutePath,
            artworkPath = savedArt,
            fileSize = finalFile.length(),
            fileHash = DesktopMetadataExtractor.computeSha256(finalFile),
            mimeType = mime,
            sourceUrl = url,
            downloadStatus = DownloadStatus.COMPLETED
        )
        musicRepository.insertTrack(track)
        return track
    }

    fun transcodeExistingTrack(track: Track, targetQuality: AudioQualityProfile) {
        val jobId = UUID.randomUUID().toString()
        val srcFile = File(track.filePath)
        if (!srcFile.exists() || !targetQuality.isLowBitrate) return
        launchJob(jobId, ImportSourceType.LOCAL_FILE, track.filePath, "Compress ${track.title}") {
            updateJob(jobId, ImportSourceType.LOCAL_FILE, track.filePath, track.title, ImportStatus.RUNNING, 0.35f, "Compressing to ${targetQuality.displayName}...")
            val res = metadataExtractor.transcodeToLowBitrate(srcFile, tracksDir, track.id, targetQuality)
            val updated = track.copy(
                filePath = res.outputFile.absolutePath,
                fileSize = res.outputFile.length(),
                mimeType = res.mimeType,
                fileHash = DesktopMetadataExtractor.computeSha256(res.outputFile)
            )
            musicRepository.insertTrack(updated)
            updateJob(jobId, ImportSourceType.LOCAL_FILE, track.filePath, track.title, ImportStatus.COMPLETED, 1f, "Compressed to ${targetQuality.displayName}", trackId = updated.id)
        }
    }

    fun cancelJob(jobId: String) {
        activeJobMeta.remove(jobId)?.let { (trackId, _) ->
            GrowingDownloadRegistry.cancelByTrackId(trackId)
        }
        activeJobs.remove(jobId)?.cancel()
        scope.launch {
            val existing = db.getImportJobById(jobId) ?: return@launch
            db.upsertImportJob(existing.copy(status = ImportStatus.CANCELLED, statusMessage = "Cancelled", completedAt = System.currentTimeMillis()))
        }
    }

    fun cancelTrackOperations(trackId: String) {
        GrowingDownloadRegistry.cancelByTrackId(trackId)
        val matching = activeJobMeta.filterValues { it.first == trackId }.keys.toList()
        matching.forEach { cancelJob(it) }
    }

    fun retryJob(job: ImportJob) {
        when (job.sourceType) {
            ImportSourceType.LOCAL_FILE -> importLocalFiles(listOf(File(job.sourceUri)))
            ImportSourceType.LOCAL_FOLDER -> importLocalFolder(File(job.sourceUri))
            ImportSourceType.DEVICE_SCAN -> scanDefaultMusicFolders()
            ImportSourceType.DIRECT_URL -> importFromDirectUrl(job.sourceUri)
        }
    }

    fun removeJob(jobId: String) = scope.launch { db.deleteImportJobById(jobId) }
    fun clearFinishedJobs() = scope.launch { db.clearFinishedImportJobs() }

    private fun launchJob(
        id: String,
        type: ImportSourceType,
        uri: String,
        title: String,
        block: suspend () -> Unit
    ) {
        val job = scope.launch {
            updateJob(id, type, uri, title, ImportStatus.RUNNING, 0f, "Starting...")
            try {
                block()
            } catch (_: CancellationException) {
                updateJob(id, type, uri, title, ImportStatus.CANCELLED, 0f, "Cancelled")
            } catch (t: Throwable) {
                updateJob(id, type, uri, title, ImportStatus.FAILED, 0f, "Failed", error = t.message ?: "Import failed")
            } finally {
                activeJobs.remove(id)
                activeJobMeta.remove(id)
            }
        }
        activeJobs[id] = job
    }

    private suspend fun updateJob(
        id: String,
        type: ImportSourceType,
        uri: String,
        title: String,
        status: ImportStatus,
        progress: Float,
        message: String,
        error: String? = null,
        trackId: String? = null
    ) {
        db.upsertImportJob(
            ImportJob(
                id = id,
                sourceType = type,
                sourceUri = uri,
                title = title,
                status = status,
                progress = progress.coerceIn(0f, 1f),
                statusMessage = message,
                errorMessage = error,
                trackId = trackId,
                completedAt = if (status in setOf(ImportStatus.COMPLETED, ImportStatus.FAILED, ImportStatus.CANCELLED)) System.currentTimeMillis() else null
            )
        )
    }

    private sealed class SingleImportOutcome {
        data class Imported(val trackId: String) : SingleImportOutcome()
        object Duplicate : SingleImportOutcome()
        object Skipped : SingleImportOutcome()
    }

    private suspend fun importSingleLocalFile(file: File): SingleImportOutcome {
        if (!file.exists() || !file.canRead() || !AudioFormatSupport.isValidAudioFile(file)) {
            return SingleImportOutcome.Skipped
        }
        val hash = DesktopMetadataExtractor.computeSha256(file)
        val meta = metadataExtractor.extractFromFile(file, file.name)
        val dup = musicRepository.findDuplicate(hash, file.absolutePath, meta.title, meta.artist, meta.durationMs)
        if (dup != null) return SingleImportOutcome.Duplicate

        val id = UUID.randomUUID().toString()
        val ext = file.extension.ifBlank { "mp3" }
        val copied = File(tracksDir, "$id.$ext")
        file.copyTo(copied, overwrite = true)

        val artPath = artworkManager.saveArtwork(meta.artworkBytes, id)
        val track = Track(
            id = id,
            title = meta.title,
            artist = meta.artist,
            album = meta.album,
            albumArtist = meta.albumArtist.orEmpty(),
            genre = meta.genre,
            durationMs = meta.durationMs,
            filePath = copied.absolutePath,
            artworkPath = artPath,
            fileSize = copied.length(),
            trackNumber = meta.trackNumber,
            fileHash = hash,
            mimeType = meta.mimeType,
            replayGainDb = meta.replayGainDb,
            downloadStatus = DownloadStatus.COMPLETED
        )
        musicRepository.insertTrack(track)
        return SingleImportOutcome.Imported(id)
    }

    private fun buildSummary(imported: Int, duplicates: Int, skipped: Int): String = buildList {
        if (imported > 0) add("$imported imported")
        if (duplicates > 0) add("$duplicates duplicates skipped")
        if (skipped > 0) add("$skipped unsupported skipped")
    }.joinToString(" • ").ifBlank { "Done" }
}
