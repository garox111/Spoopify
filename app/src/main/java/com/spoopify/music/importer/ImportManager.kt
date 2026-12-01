package com.spoopify.music.importer

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.PlaybackController
import com.spoopify.music.data.db.dao.ImportJobDao
import com.spoopify.music.data.db.entities.ImportJobEntity
import com.spoopify.music.data.prefs.SettingsRepository
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.ImportJob
import com.spoopify.music.domain.model.ImportSourceType
import com.spoopify.music.domain.model.ImportStatus
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PipelineState
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

class ImportManager(
    private val context: Context,
    private val musicRepository: MusicRepository,
    private val artworkManager: ArtworkManager,
    private val importJobDao: ImportJobDao,
    private val settingsRepository: SettingsRepository,
    val onlineSearchService: OnlineMusicSearchService = OnlineMusicSearchService(),
    val externalMetadataResolver: ExternalMetadataResolver = ExternalMetadataResolver(),
    val ytDlpDownloader: YtDlpDownloader = YtDlpDownloader()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tracksDir = File(context.filesDir, "spoopify_tracks").apply { mkdirs() }
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeJobMeta = ConcurrentHashMap<String, Pair<String, String>>() // jobId -> (trackId, sourceUri)

    private val httpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    val jobsFlow: Flow<List<ImportJob>> = importJobDao.observeJobs().map { list ->
        list.map { e ->
            ImportJob(
                id = e.id,
                sourceType = runCatching { ImportSourceType.valueOf(e.sourceType) }.getOrDefault(ImportSourceType.LOCAL_FILE),
                sourceUri = e.sourceUri,
                title = e.title,
                status = runCatching { ImportStatus.valueOf(e.status) }.getOrDefault(ImportStatus.PENDING),
                progress = e.progress,
                statusMessage = e.statusMessage,
                errorMessage = e.errorMessage,
                trackId = e.trackId,
                createdAt = e.createdAt,
                completedAt = e.completedAt
            )
        }
    }

    fun getTracksStorageBytes(): Long = tracksDir.listFiles()?.sumOf { it.length() } ?: 0L

    fun importLocalFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val jobId = UUID.randomUUID().toString()
        val label = if (uris.size == 1) resolveDisplayName(uris.first()) else "${uris.size} audio files"
        launchJob(jobId, ImportSourceType.LOCAL_FILE, uris.first().toString(), label) {
            var importedCount = 0
            var duplicateCount = 0
            var skippedCount = 0
            var lastTrackId: String? = null

            uris.forEachIndexed { index, uri ->
                coroutineContext.ensureActive()
                val displayName = resolveDisplayName(uri)
                val baseProgress = index.toFloat() / uris.size.coerceAtLeast(1)
                updateJob(
                    id = jobId,
                    type = ImportSourceType.LOCAL_FILE,
                    uri = uris.first().toString(),
                    title = label,
                    status = ImportStatus.RUNNING,
                    progress = baseProgress,
                    message = "Importing ${index + 1}/${uris.size}: $displayName"
                )
                when (val outcome = importSingleUri(uri, displayName)) {
                    is SingleImportOutcome.Imported -> {
                        importedCount++
                        lastTrackId = outcome.track.id
                    }
                    is SingleImportOutcome.Duplicate -> duplicateCount++
                    is SingleImportOutcome.Unsupported -> skippedCount++
                }
            }

            val summary = buildSummary(importedCount, duplicateCount, skippedCount)
            if (importedCount == 0 && skippedCount > 0 && duplicateCount == 0) {
                throw IllegalArgumentException("No supported audio files found (${AudioFormatSupport.SUPPORTED_EXTENSIONS.joinToString(", ")}).")
            }
            updateJob(
                id = jobId,
                type = ImportSourceType.LOCAL_FILE,
                uri = uris.first().toString(),
                title = label,
                status = ImportStatus.COMPLETED,
                progress = 1f,
                message = summary,
                trackId = lastTrackId,
                completedAt = System.currentTimeMillis()
            )
        }
    }

    fun importLocalFolder(treeUri: Uri) {
        val docTree = DocumentFile.fromTreeUri(context, treeUri) ?: return
        val jobId = UUID.randomUUID().toString()
        val folderName = docTree.name ?: "Music Folder"
        launchJob(jobId, ImportSourceType.LOCAL_FOLDER, treeUri.toString(), "Folder: $folderName") {
            updateJob(jobId, ImportSourceType.LOCAL_FOLDER, treeUri.toString(), "Folder: $folderName", ImportStatus.RUNNING, 0.05f, "Scanning folder...")
            val audioDocs = mutableListOf<DocumentFile>()
            collectAudioDocuments(docTree, audioDocs)
            if (audioDocs.isEmpty()) {
                throw IllegalStateException("No supported audio files found in $folderName")
            }

            var imported = 0
            var duplicates = 0
            var skipped = 0
            var lastId: String? = null
            audioDocs.forEachIndexed { index, doc ->
                coroutineContext.ensureActive()
                val name = doc.name ?: "track_$index.mp3"
                val progress = 0.05f + 0.95f * (index.toFloat() / audioDocs.size)
                updateJob(
                    jobId, ImportSourceType.LOCAL_FOLDER, treeUri.toString(), "Folder: $folderName",
                    ImportStatus.RUNNING, progress, "Importing ${index + 1}/${audioDocs.size}: $name"
                )
                when (val outcome = importSingleUri(doc.uri, name)) {
                    is SingleImportOutcome.Imported -> {
                        imported++
                        lastId = outcome.track.id
                    }
                    is SingleImportOutcome.Duplicate -> duplicates++
                    is SingleImportOutcome.Unsupported -> skipped++
                }
            }

            updateJob(
                id = jobId,
                type = ImportSourceType.LOCAL_FOLDER,
                uri = treeUri.toString(),
                title = "Folder: $folderName",
                status = ImportStatus.COMPLETED,
                progress = 1f,
                message = buildSummary(imported, duplicates, skipped),
                trackId = lastId,
                completedAt = System.currentTimeMillis()
            )
        }
    }

    fun scanDeviceMediaStore() {
        val jobId = UUID.randomUUID().toString()
        launchJob(jobId, ImportSourceType.DEVICE_SCAN, "mediastore://audio", "Device Music Library Scan") {
            updateJob(jobId, ImportSourceType.DEVICE_SCAN, "mediastore://audio", "Device Music Library Scan", ImportStatus.RUNNING, 0.05f, "Querying MediaStore...")
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.TRACK
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            val candidates = mutableListOf<MediaStoreCandidate>()
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val trackCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)

                while (cursor.moveToNext()) {
                    coroutineContext.ensureActive()
                    val mediaId = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol) ?: "track_$mediaId"
                    val mime = cursor.getString(mimeCol).orEmpty()
                    if (!AudioFormatSupport.isSupportedExtension(displayName) && !AudioFormatSupport.isSupportedMimeType(mime)) {
                        continue
                    }
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
                    candidates.add(
                        MediaStoreCandidate(
                            uri = contentUri.toString(),
                            displayName = displayName,
                            title = cursor.getString(titleCol),
                            artist = cursor.getString(artistCol),
                            album = cursor.getString(albumCol),
                            durationMs = cursor.getLong(durCol),
                            size = cursor.getLong(sizeCol),
                            mimeType = mime,
                            trackNumber = cursor.getInt(trackCol) % 1000
                        )
                    )
                }
            }

            if (candidates.isEmpty()) {
                updateJob(
                    id = jobId,
                    type = ImportSourceType.DEVICE_SCAN,
                    uri = "mediastore://audio",
                    title = "Device Music Library Scan",
                    status = ImportStatus.COMPLETED,
                    progress = 1f,
                    message = "No supported audio tracks found on device.",
                    completedAt = System.currentTimeMillis()
                )
                return@launchJob
            }

            var added = 0
            var dupes = 0
            candidates.forEachIndexed { idx, item ->
                coroutineContext.ensureActive()
                val progress = 0.1f + 0.9f * (idx.toFloat() / candidates.size)
                if (idx % 5 == 0 || idx == candidates.lastIndex) {
                    updateJob(
                        jobId, ImportSourceType.DEVICE_SCAN, "mediastore://audio", "Device Music Library Scan",
                        ImportStatus.RUNNING, progress, "Scanning ${idx + 1}/${candidates.size}: ${item.displayName}"
                    )
                }
                val uri = Uri.parse(item.uri)
                val existing = musicRepository.findDuplicate("", item.uri, item.title.orEmpty(), item.artist.orEmpty(), item.durationMs)
                if (existing != null) {
                    dupes++
                } else {
                    val extracted = MetadataExtractor.extractFromUri(context, uri, item.displayName)
                    val title = item.title?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: extracted.title
                    val artist = item.artist?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: extracted.artist
                    val album = item.album?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: extracted.album
                    val trackId = UUID.randomUUID().toString()
                    val artPath = artworkManager.saveArtwork(extracted.artworkBytes, trackId)
                    val track = Track(
                        id = trackId,
                        title = title,
                        artist = artist,
                        album = album,
                        albumArtist = extracted.albumArtist,
                        genre = extracted.genre,
                        trackNumber = if (item.trackNumber > 0) item.trackNumber else extracted.trackNumber,
                        durationMs = if (item.durationMs > 0) item.durationMs else extracted.durationMs,
                        filePath = item.uri,
                        artworkPath = artPath,
                        fileSize = item.size,
                        fileHash = "",
                        mimeType = item.mimeType.ifBlank { extracted.mimeType }
                    )
                    musicRepository.insertTrack(track)
                    added++
                }
            }

            updateJob(
                id = jobId,
                type = ImportSourceType.DEVICE_SCAN,
                uri = "mediastore://audio",
                title = "Device Music Library Scan",
                status = ImportStatus.COMPLETED,
                progress = 1f,
                message = buildSummary(added, dupes, 0),
                completedAt = System.currentTimeMillis()
            )
        }
    }

    fun importFromDirectUrl(rawUrl: String) {
        val cleanUrl = rawUrl.trim()
        val jobId = UUID.randomUUID().toString()
        val initialTitle = cleanUrl.substringAfterLast('/').substringBefore('?').ifBlank { cleanUrl }

        launchJob(jobId, ImportSourceType.DIRECT_URL, cleanUrl, initialTitle) {
            val isDirectAudio = YtDlpDownloader.isLikelyDirectAudioFile(cleanUrl)
            val quality = settingsRepository.getSnapshot().audioQuality

            val track = if (isDirectAudio) {
                try {
                    downloadAndSaveAudio(
                        jobId = jobId,
                        downloadUrl = cleanUrl,
                        jobTitle = initialTitle,
                        overrideTitle = null,
                        overrideArtist = null,
                        overrideAlbum = null,
                        overrideDurationMs = 0L,
                        artworkUrl = null,
                        quality = quality
                    )
                } catch (_: Throwable) {
                    downloadViaYtDlp(
                        jobId = jobId,
                        target = cleanUrl,
                        sourceUrl = cleanUrl,
                        overrideTitle = null,
                        overrideArtist = null,
                        overrideAlbum = null,
                        overrideDurationMs = 0L,
                        artworkUrl = null,
                        quality = quality
                    )
                }
            } else {
                downloadViaYtDlp(
                    jobId = jobId,
                    target = cleanUrl,
                    sourceUrl = cleanUrl,
                    overrideTitle = null,
                    overrideArtist = null,
                    overrideAlbum = null,
                    overrideDurationMs = 0L,
                    artworkUrl = null,
                    quality = quality
                )
            }
            updateJob(
                id = jobId,
                type = ImportSourceType.DIRECT_URL,
                uri = cleanUrl,
                title = track.title,
                status = ImportStatus.COMPLETED,
                progress = 1f,
                message = if (quality.isLowBitrate) "Saved (${quality.displayName})" else "Saved to library",
                trackId = track.id,
                completedAt = System.currentTimeMillis()
            )
        }
    }

    /**
     * Exact port of Spoopify MC's ImportManager.playTrackWithBackgroundDownload():
     * - If already downloaded locally, plays the local MP3 immediately without re-downloading.
     * - If already downloading, avoids duplicate downloads and attaches playback.
     * - Otherwise starts yt-dlp -> ffmpeg 192k MP3 pipe streaming into spoopify_tracks/<id>.mp3,
     *   begins ExoPlayer playback via GrowingFileDataSource as soon as >= 8192 bytes exist,
     *   persists the completed MP3 to Room library, and falls back to downloadAudio() if needed.
     */
    fun playTrackWithBackgroundDownload(
        result: OnlineSearchResult,
        playbackController: PlaybackController,
        sourceLabel: String = result.matchedSourceLabel,
        searchResultSelectedAtMs: Long = 0L,
        onStatusUpdate: ((PipelineState, String, Float) -> Unit)? = null
    ) {
        val playPressedAtMs = System.currentTimeMillis()
        val effectiveSearchSelectedAtMs = if (searchResultSelectedAtMs > 0L) searchResultSelectedAtMs else playPressedAtMs
        val sourceUrl = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        scope.launch {
            // 1. Check if already saved locally in library
            val existing = musicRepository.findBySourceUrl(sourceUrl)
                ?: musicRepository.findDuplicate("", "", result.title, result.artist, result.durationMs, sourceUrl)
            if (existing != null) {
                val active = GrowingDownloadRegistry.getSessionForTrack(existing.id)
                if (existing.isLocalAudioReady(active != null)) {
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        playbackController.playTrack(existing, null, sourceLabel)
                    }
                    return@launch
                }
                if (active != null && active.isDownloading.get() && active.isStreamPlayback) {
                    val streamTarget = if (existing.filePath == active.filePath) {
                        existing
                    } else {
                        existing.copy(filePath = active.filePath, downloadStatus = DownloadStatus.STREAMING)
                    }
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        playbackController.playTrack(streamTarget, null, sourceLabel)
                    }
                    return@launch
                }
            }

            // 2. Avoid duplicate stream download ONLY if an active stream-playback session is already growing into disk
            val activeByUrl = GrowingDownloadRegistry.findActiveStreamBySourceUrl(sourceUrl)
            if (activeByUrl != null) {
                val track = musicRepository.getTrackById(activeByUrl.trackId)?.let { dbTrack ->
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
                kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                    playbackController.playTrack(track, null, sourceLabel)
                }
                return@launch
            }

            // Avoid colliding with an active background manual download session on existing.id
            val existingManualActive = existing?.let {
                GrowingDownloadRegistry.getSessionForTrack(it.id)?.takeIf { s -> !s.isStreamPlayback && s.isDownloading.get() }
            }
            val trackId = when {
                existingManualActive != null -> "${existing.id}__play"
                existing != null -> existing.id
                else -> UUID.randomUUID().toString()
            }
            val sessionTag = UUID.randomUUID().toString().replace("-", "").take(8)
            val destFile = File(tracksDir, "${trackId}_$sessionTag.mp3")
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
                searchResultSelectedAtMs = effectiveSearchSelectedAtMs,
                onStatusUpdate = onStatusUpdate
            )
        }
    }

    fun playTrackWithBackgroundDownload(
        track: Track,
        playbackController: PlaybackController,
        sourceLabel: String = track.album.ifBlank { "Online" },
        artworkUrl: String? = track.artworkPath?.takeIf { it.startsWith("http", ignoreCase = true) },
        playPressedAtMs: Long = System.currentTimeMillis(),
        searchResultSelectedAtMs: Long = 0L,
        onStatusUpdate: ((PipelineState, String, Float) -> Unit)? = null
    ) {
        val activeStreamSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
        if (track.isLocalAudioReady(activeStreamSession != null)) {
            scope.launch(Dispatchers.Main.immediate) {
                playbackController.playTrack(track, null, sourceLabel)
            }
            return
        }
        if (activeStreamSession != null && activeStreamSession.isDownloading.get()) {
            val activeTrack = track.copy(filePath = activeStreamSession.filePath, downloadStatus = DownloadStatus.STREAMING)
            scope.launch(Dispatchers.Main.immediate) {
                playbackController.playTrack(activeTrack, null, sourceLabel)
            }
            return
        }

        val sourceUrl = track.sourceUrl.orEmpty()
        val existingByUrl = if (sourceUrl.isNotBlank()) GrowingDownloadRegistry.findActiveStreamBySourceUrl(sourceUrl) else null
        if (existingByUrl != null && existingByUrl.isDownloading.get()) {
            val activeTrack = track.copy(id = existingByUrl.trackId, filePath = existingByUrl.filePath, downloadStatus = DownloadStatus.STREAMING)
            scope.launch(Dispatchers.Main.immediate) {
                playbackController.playTrack(activeTrack, null, sourceLabel)
            }
            return
        }

        // Safely clean up any previous abandoned stream-playback download when user switches tracks
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = track.id)

        val candidateFile = track.filePath.takeIf { it.startsWith("/") && !it.startsWith("http") }?.let { File(it) }
        val inTracksDir = candidateFile != null &&
            candidateFile.parentFile?.absolutePath == tracksDir.absolutePath &&
            candidateFile.name.contains("_")
        val destFile = if (inTracksDir && candidateFile != null && GrowingDownloadRegistry.getSessionForPath(candidateFile.absolutePath) == null) {
            candidateFile
        } else {
            val sessionTag = UUID.randomUUID().toString().replace("-", "").take(8)
            File(tracksDir, "${track.id}_$sessionTag.mp3")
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

        // Start playback immediately — GrowingFileDataSource waits on ExoPlayer's background loader thread
        // until valid playable MPEG audio frames exist on disk.
        scope.launch(Dispatchers.Main.immediate) {
            playbackController.playTrack(streamingTrack, null, sourceLabel)
        }

        val job = scope.launch {
            try {
                val downloadTarget = when {
                    sourceUrl.contains("spotify.com", ignoreCase = true) && streamingTrack.title.isNotBlank() -> {
                        if (!streamingTrack.artist.equals("Spotify", ignoreCase = true) && streamingTrack.artist.isNotBlank()) {
                            "${streamingTrack.artist} - ${streamingTrack.title} Official Audio"
                        } else {
                            "${streamingTrack.title} Official Audio"
                        }
                    }
                    sourceUrl.isNotBlank() -> sourceUrl
                    else -> "${streamingTrack.artist} - ${streamingTrack.title}"
                }

                val playStarted = AtomicBoolean(false)
                val completionSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
                var latestProgress = 0.15f

                val activeDl = ytDlpDownloader.streamAndDownload(
                    urlOrQuery = downloadTarget,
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
                                    throw IllegalStateException("Downloaded audio file is missing or empty.")
                                }
                                val meta = runCatching {
                                    MetadataExtractor.extractFromFile(finalFile, streamingTrack.title)
                                }.getOrNull()
                                val finalDur = when {
                                    meta != null && meta.durationMs > 0L -> meta.durationMs
                                    dlResult.durationMs > 0L -> dlResult.durationMs
                                    else -> streamingTrack.durationMs
                                }
                                val artBytes = meta?.artworkBytes ?: artworkUrl?.let { fetchArtworkBytes(it) }
                                val savedArtPath = artworkManager.saveArtwork(artBytes, streamingTrack.id)
                                    ?: streamingTrack.artworkPath

                                val completedTrack = streamingTrack.copy(
                                    durationMs = finalDur,
                                    filePath = finalFile.absolutePath,
                                    artworkPath = savedArtPath,
                                    fileSize = finalFile.length(),
                                    fileHash = MetadataExtractor.computeSha256(finalFile),
                                    mimeType = meta?.mimeType?.ifBlank { "audio/mpeg" } ?: "audio/mpeg",
                                    sourceUrl = sourceUrl.ifBlank { dlResult.sourceUrl },
                                    downloadStatus = DownloadStatus.COMPLETED
                                )
                                musicRepository.insertTrack(completedTrack)
                                GrowingDownloadRegistry.markCompleted(streamingTrack.id, finalFile.absolutePath)
                                playbackController.onDownloadCompletedForTrack(completedTrack)
                                onStatusUpdate?.invoke(PipelineState.COMPLETED, "Completed", 1f)
                                if (playStarted.compareAndSet(false, true) ||
                                    dlResult.replacedByFallback ||
                                    playbackController.needsFallbackReload(streamingTrack.id)
                                ) {
                                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                                        playbackController.onFallbackDownloadReady(
                                            track = completedTrack,
                                            preservePosition = dlResult.replacedByFallback
                                        )
                                    }
                                }
                            } catch (t: Throwable) {
                                val errMsg = t.message ?: "Save failed"
                                GrowingDownloadRegistry.markFailed(streamingTrack.id, errMsg)
                                kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                                    playbackController.reportPlaybackError("Unable to play track: $errMsg")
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
                            kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                                playbackController.reportPlaybackError("Unable to play track: $msg")
                            }
                            completionSignal.complete(Unit)
                        }
                    }
                )
                session.handle = activeDl
                if (activeDl != null) {
                    completionSignal.await()
                }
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
        onComplete: ((Track) -> Unit)? = null
    ) {
        val sourceUrl = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        val jobId = UUID.randomUUID().toString()
        launchJob(jobId, ImportSourceType.DIRECT_URL, sourceUrl, result.title) {
            val existing = musicRepository.findBySourceUrl(sourceUrl)
                ?: musicRepository.findDuplicate("", "", result.title, result.artist, result.durationMs, sourceUrl)
            if (existing != null && existing.isLocalAudioReady(GrowingDownloadRegistry.getSessionForTrack(existing.id) != null)) {
                updateJob(
                    id = jobId,
                    type = ImportSourceType.DIRECT_URL,
                    uri = sourceUrl,
                    title = existing.title,
                    status = ImportStatus.COMPLETED,
                    progress = 1f,
                    message = "Already in library",
                    trackId = existing.id,
                    completedAt = System.currentTimeMillis()
                )
                onComplete?.invoke(existing)
                return@launchJob
            }

            val existingActive = GrowingDownloadRegistry.findActiveBySourceUrl(sourceUrl)
            if (existingActive != null) {
                GrowingDownloadRegistry.promoteToManualDownload(existingActive.trackId)
                var lastPushedProg = -1f
                while (existingActive.isDownloading.get() && !existingActive.isCancelled.get() && !existingActive.isFailed.get()) {
                    coroutineContext.ensureActive()
                    val snap = GrowingDownloadRegistry.activeDownloads.value[existingActive.trackId]
                    val liveProg = (snap?.progress ?: 0.2f).coerceIn(0.05f, 0.96f)
                    val liveMsg = snap?.statusMessage?.ifBlank { "Saving to library..." } ?: "Saving to library..."
                    if (kotlin.math.abs(liveProg - lastPushedProg) >= 0.03f || lastPushedProg < 0f) {
                        lastPushedProg = liveProg
                        updateJob(
                            id = jobId,
                            type = ImportSourceType.DIRECT_URL,
                            uri = sourceUrl,
                            title = result.title,
                            status = ImportStatus.RUNNING,
                            progress = liveProg,
                            message = liveMsg,
                            trackId = existingActive.trackId
                        )
                    }
                    delay(200L)
                }
                val savedTrack = musicRepository.findBySourceUrl(sourceUrl)
                    ?: musicRepository.getTrackById(existingActive.trackId)
                if (savedTrack != null && savedTrack.isLocalAudioReady(false)) {
                    updateJob(
                        id = jobId,
                        type = ImportSourceType.DIRECT_URL,
                        uri = sourceUrl,
                        title = savedTrack.title,
                        status = ImportStatus.COMPLETED,
                        progress = 1f,
                        message = "Saved to library",
                        trackId = savedTrack.id,
                        completedAt = System.currentTimeMillis()
                    )
                    onComplete?.invoke(savedTrack)
                    return@launchJob
                }
                if (existingActive.isCancelled.get()) {
                    throw CancellationException("Download cancelled")
                }
                // Stream ended without completing cleanly -> fall through to full download below
            }

            val quality = qualityOverride ?: settingsRepository.getSnapshot().audioQuality
            val track = if (YtDlpDownloader.isLikelyDirectAudioFile(sourceUrl)) {
                try {
                    downloadAndSaveAudio(
                        jobId = jobId,
                        downloadUrl = sourceUrl,
                        jobTitle = result.title,
                        overrideTitle = result.title,
                        overrideArtist = result.artist,
                        overrideAlbum = result.album,
                        overrideDurationMs = result.durationMs,
                        artworkUrl = result.artworkUrl,
                        quality = quality
                    )
                } catch (_: Throwable) {
                    downloadViaYtDlp(
                        jobId = jobId,
                        target = sourceUrl,
                        sourceUrl = sourceUrl,
                        overrideTitle = result.title,
                        overrideArtist = result.artist,
                        overrideAlbum = result.album,
                        overrideDurationMs = result.durationMs,
                        artworkUrl = result.artworkUrl,
                        quality = quality
                    )
                }
            } else {
                downloadViaYtDlp(
                    jobId = jobId,
                    target = sourceUrl,
                    sourceUrl = sourceUrl,
                    overrideTitle = result.title,
                    overrideArtist = result.artist,
                    overrideAlbum = result.album,
                    overrideDurationMs = result.durationMs,
                    artworkUrl = result.artworkUrl,
                    quality = quality
                )
            }

            updateJob(
                id = jobId,
                type = ImportSourceType.DIRECT_URL,
                uri = sourceUrl,
                title = track.title,
                status = ImportStatus.COMPLETED,
                progress = 1f,
                message = if (quality.isLowBitrate) "Saved at ${quality.displayName}" else "Saved to library",
                trackId = track.id,
                completedAt = System.currentTimeMillis()
            )
            onComplete?.invoke(track)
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
        val existingStub = musicRepository.findBySourceUrl(sourceUrl)
            ?: overrideTitle?.takeIf { it.isNotBlank() }?.let { title ->
                musicRepository.findDuplicate("", "", title, overrideArtist.orEmpty(), overrideDurationMs, sourceUrl)
            }
        val trackId = existingStub?.id ?: UUID.randomUUID().toString()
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
        var lastProgressDbJob: Job? = null
        try {
            tempDir = File(context.cacheDir, "ytdlp_dl_$trackId").apply { mkdirs() }
            var lastDbUpdateMs = 0L
            var lastStageMsg = ""
            val dlResult = ytDlpDownloader.downloadAudio(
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
                val stageChanged = msg != lastStageMsg && !msg.startsWith("Downloading...")
                if (stageChanged || now - lastDbUpdateMs >= 350L) {
                    lastDbUpdateMs = now
                    lastStageMsg = msg
                    lastProgressDbJob = scope.launch {
                        updateJob(
                            id = jobId,
                            type = ImportSourceType.DIRECT_URL,
                            uri = sourceUrl,
                            title = overrideTitle ?: target,
                            status = ImportStatus.RUNNING,
                            progress = prog,
                            message = msg,
                            trackId = trackId
                        )
                    }
                }
            }

            lastProgressDbJob?.join()
            coroutineContext.ensureActive()
            val rawFile = dlResult.audioFile
            if (!rawFile.exists() || !rawFile.canRead() || rawFile.length() < 1024L) {
                throw IllegalStateException("Downloaded audio file does not exist or is unreadable.")
            }

            val meta = runCatching {
                MetadataExtractor.extractFromFile(rawFile, overrideTitle ?: dlResult.title)
            }.getOrNull()
            val finalTitle = overrideTitle?.takeIf { it.isNotBlank() } ?: dlResult.title
            val finalArtist = overrideArtist?.takeIf { it.isNotBlank() } ?: dlResult.artist
            val finalAlbum = overrideAlbum?.takeIf { it.isNotBlank() } ?: (meta?.album ?: "Online")
            val finalDuration = when {
                meta != null && meta.durationMs > 0L -> meta.durationMs
                dlResult.durationMs > 0L -> dlResult.durationMs
                else -> overrideDurationMs
            }

            val destFile: File
            val finalMime: String
            if (quality.isLowBitrate) {
                updateJob(jobId, ImportSourceType.DIRECT_URL, sourceUrl, finalTitle, ImportStatus.RUNNING, 0.92f, "Encoding to ${quality.displayName}...")
                val transcoded = AudioTranscoder.transcodeToLowBitrate(rawFile, tracksDir, trackId, quality)
                destFile = transcoded.outputFile
                finalMime = transcoded.mimeType
            } else {
                val ext = rawFile.extension.ifBlank { "mp3" }
                destFile = File(tracksDir, "$trackId.$ext")
                rawFile.copyTo(destFile, overwrite = true)
                finalMime = meta?.mimeType?.ifBlank { "audio/mpeg" } ?: "audio/mpeg"
            }

            if (!destFile.exists() || !destFile.canRead() || destFile.length() < 1024L) {
                throw IllegalStateException("Failed to persist converted audio file to library.")
            }

            val artBytes = meta?.artworkBytes ?: artworkUrl?.let { fetchArtworkBytes(it) }
            val artPath = artworkManager.saveArtwork(artBytes, trackId)

            val track = Track(
                id = trackId,
                title = finalTitle,
                artist = finalArtist,
                album = finalAlbum,
                albumArtist = meta?.albumArtist.orEmpty(),
                genre = meta?.genre.orEmpty(),
                trackNumber = meta?.trackNumber ?: 0,
                durationMs = finalDuration,
                filePath = destFile.absolutePath,
                artworkPath = artPath ?: existingStub?.artworkPath,
                fileSize = destFile.length(),
                fileHash = MetadataExtractor.computeSha256(destFile),
                mimeType = finalMime,
                sourceUrl = sourceUrl,
                isFavorite = existingStub?.isFavorite ?: false,
                dateAdded = existingStub?.dateAdded ?: System.currentTimeMillis(),
                playCount = existingStub?.playCount ?: 0,
                replayGainDb = meta?.replayGainDb,
                downloadStatus = DownloadStatus.COMPLETED
            )
            musicRepository.insertTrack(track)
            GrowingDownloadRegistry.markCompleted(trackId, destFile.absolutePath)
            return track
        } catch (ce: CancellationException) {
            GrowingDownloadRegistry.cancelByTrackId(trackId)
            throw ce
        } catch (t: Throwable) {
            GrowingDownloadRegistry.markFailed(trackId, t.message ?: "Download failed")
            throw t
        } finally {
            lastProgressDbJob?.cancel()
            activeJobMeta.remove(jobId)
            runCatching { tempDir?.deleteRecursively() }
        }
    }

    fun transcodeExistingTrack(track: Track, targetQuality: AudioQualityProfile) {
        if (!targetQuality.isLowBitrate) return
        val jobId = UUID.randomUUID().toString()
        launchJob(jobId, ImportSourceType.LOCAL_FILE, track.filePath, "Compress: ${track.title}") {
            updateJob(
                jobId, ImportSourceType.LOCAL_FILE, track.filePath, "Compress: ${track.title}",
                ImportStatus.RUNNING, 0.05f, "Preparing ${targetQuality.displayName}..."
            )
            var tempInput: File? = null
            try {
                val srcFile = if (track.filePath.startsWith("content://")) {
                    val uri = Uri.parse(track.filePath)
                    val ext = AudioFormatSupport.inferExtensionFromMimeOrUrl(track.mimeType, track.title)
                    File.createTempFile("spoopify_src_", ".$ext", context.cacheDir).also { tmp ->
                        tempInput = tmp
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(tmp).use { output -> input.copyTo(output) }
                        } ?: error("Cannot read source audio URI")
                    }
                } else {
                    File(track.filePath).also {
                        if (!it.exists()) error("Source audio file not found")
                    }
                }

                val newTrackId = track.id
                val transcode = AudioTranscoder.transcodeToLowBitrate(
                    inputFile = srcFile,
                    outputDir = tracksDir,
                    outputBaseName = "${newTrackId}_${targetQuality.bitrateBps / 1000}k",
                    profile = targetQuality
                ) { pct ->
                    scope.launch {
                        updateJob(
                            jobId, ImportSourceType.LOCAL_FILE, track.filePath, "Compress: ${track.title}",
                            ImportStatus.RUNNING, 0.1f + pct * 0.85f, "Encoding ${targetQuality.displayName} (${(pct * 100).toInt()}%)"
                        )
                    }
                }

                // Delete previous internal file if replaced
                if (track.filePath.startsWith("/") && track.filePath.contains("spoopify_tracks") && track.filePath != transcode.outputFile.absolutePath) {
                    runCatching { File(track.filePath).delete() }
                }

                val updated = track.copy(
                    filePath = transcode.outputFile.absolutePath,
                    fileSize = transcode.outputFile.length(),
                    fileHash = MetadataExtractor.computeSha256(transcode.outputFile),
                    mimeType = transcode.mimeType
                )
                musicRepository.insertTrack(updated)
                val sizeKb = transcode.outputFile.length() / 1024L
                updateJob(
                    id = jobId,
                    type = ImportSourceType.LOCAL_FILE,
                    uri = updated.filePath,
                    title = updated.title,
                    status = ImportStatus.COMPLETED,
                    progress = 1f,
                    message = "Compressed to ${targetQuality.displayName} ($sizeKb KB)",
                    trackId = updated.id,
                    completedAt = System.currentTimeMillis()
                )
            } finally {
                runCatching { tempInput?.delete() }
            }
        }
    }

    private suspend fun downloadAndSaveAudio(
        jobId: String,
        downloadUrl: String,
        jobTitle: String,
        overrideTitle: String?,
        overrideArtist: String?,
        overrideAlbum: String?,
        overrideDurationMs: Long,
        artworkUrl: String?,
        quality: AudioQualityProfile
    ): Track {
        updateJob(jobId, ImportSourceType.DIRECT_URL, downloadUrl, jobTitle, ImportStatus.RUNNING, 0.05f, "Connecting...")
        val request = Request.Builder()
            .url(downloadUrl)
            .header("User-Agent", "SpoopifyAndroid/1.0")
            .header("Accept", "audio/*, application/octet-stream;q=0.8")
            .build()

        var tempFile: File? = null
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Server returned HTTP ${response.code}")
                }
                val contentType = response.header("Content-Type")
                if (contentType != null && (contentType.contains("text/html") || contentType.contains("application/json"))) {
                    throw IllegalArgumentException("URL points to a web page ($contentType), not an audio stream.")
                }

                val body = response.body ?: throw IllegalStateException("Empty response body.")
                val totalBytes = body.contentLength()
                val ext = AudioFormatSupport.inferExtensionFromMimeOrUrl(contentType, downloadUrl)
                tempFile = File.createTempFile("spoopify_dl_", ".$ext", context.cacheDir)

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buf = ByteArray(16384)
                        var downloaded = 0L
                        var read: Int
                        var lastEmit = 0L
                        while (input.read(buf).also { read = it } != -1) {
                            coroutineContext.ensureActive()
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit > 150) {
                                lastEmit = now
                                val maxProg = if (quality.isLowBitrate) 0.65f else 0.85f
                                val prog = if (totalBytes > 0) (0.1f + (maxProg - 0.1f) * (downloaded.toFloat() / totalBytes)).coerceIn(0.1f, maxProg) else 0.4f
                                val msg = if (totalBytes > 0) {
                                    "Downloading ${(downloaded * 100 / totalBytes)}% (${downloaded / 1024} KB)"
                                } else {
                                    "Downloading ${downloaded / 1024} KB..."
                                }
                                updateJob(jobId, ImportSourceType.DIRECT_URL, downloadUrl, jobTitle, ImportStatus.RUNNING, prog, msg)
                            }
                        }
                    }
                }

                val file = tempFile!!
                if (!AudioFormatSupport.isValidAudioFile(file)) {
                    throw IllegalArgumentException("Downloaded content is not a valid supported audio file.")
                }

                updateJob(jobId, ImportSourceType.DIRECT_URL, downloadUrl, jobTitle, ImportStatus.RUNNING, 0.72f, "Extracting metadata...")
                val meta = MetadataExtractor.extractFromFile(file, overrideTitle ?: jobTitle)
                val finalTitle = overrideTitle?.takeIf { it.isNotBlank() } ?: meta.title
                val finalArtist = overrideArtist?.takeIf { it.isNotBlank() } ?: meta.artist
                val finalAlbum = overrideAlbum?.takeIf { it.isNotBlank() } ?: meta.album
                val finalDuration = if (meta.durationMs > 0L) meta.durationMs else overrideDurationMs

                val existing = musicRepository.findDuplicate(
                    MetadataExtractor.computeSha256(file), downloadUrl, finalTitle, finalArtist, finalDuration
                )
                if (existing != null && existing.isLocalAudioReady(GrowingDownloadRegistry.getSessionForTrack(existing.id) != null)) {
                    return existing
                }

                val trackId = existing?.id ?: UUID.randomUUID().toString()
                val destFile: File
                val finalMime: String
                if (quality.isLowBitrate) {
                    updateJob(jobId, ImportSourceType.DIRECT_URL, downloadUrl, finalTitle, ImportStatus.RUNNING, 0.78f, "Encoding to ${quality.displayName}...")
                    val res = AudioTranscoder.transcodeToLowBitrate(file, tracksDir, trackId, quality)
                    destFile = res.outputFile
                    finalMime = res.mimeType
                } else {
                    destFile = File(tracksDir, "$trackId.$ext")
                    file.copyTo(destFile, overwrite = true)
                    finalMime = meta.mimeType.ifBlank { contentType.orEmpty() }
                }

                val artBytes = meta.artworkBytes ?: artworkUrl?.let { fetchArtworkBytes(it) }
                val artPath = artworkManager.saveArtwork(artBytes, trackId) ?: existing?.artworkPath

                val track = Track(
                    id = trackId,
                    title = finalTitle,
                    artist = finalArtist,
                    album = finalAlbum,
                    albumArtist = meta.albumArtist,
                    genre = meta.genre,
                    trackNumber = meta.trackNumber,
                    durationMs = finalDuration,
                    filePath = destFile.absolutePath,
                    artworkPath = artPath,
                    fileSize = destFile.length(),
                    fileHash = MetadataExtractor.computeSha256(destFile),
                    mimeType = finalMime,
                    sourceUrl = downloadUrl,
                    isFavorite = existing?.isFavorite ?: false,
                    dateAdded = existing?.dateAdded ?: System.currentTimeMillis(),
                    playCount = existing?.playCount ?: 0,
                    replayGainDb = meta.replayGainDb
                )
                musicRepository.insertTrack(track)
                return track
            }
        } finally {
            runCatching { tempFile?.delete() }
        }
    }

    private fun fetchArtworkBytes(url: String): ByteArray? {
        return runCatching {
            val req = Request.Builder().url(url).header("User-Agent", "SpoopifyAndroid/1.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.bytes() else null
            }
        }.getOrNull()
    }

    fun cancelJob(jobId: String) {
        activeJobs[jobId]?.cancel()
        activeJobMeta.remove(jobId)?.let { (trackId, _) ->
            GrowingDownloadRegistry.cancelByTrackId(trackId)
        }
        if (jobId.startsWith("stream_")) {
            val suffix = jobId.removePrefix("stream_")
            GrowingDownloadRegistry.cancelByTrackId(suffix)
            cancelTrackOperations(suffix)
        }
        runCatching { com.yausername.youtubedl_android.YoutubeDL.getInstance().destroyProcessById(jobId) }
        scope.launch {
            val existing = importJobDao.getById(jobId) ?: return@launch
            importJobDao.upsert(
                existing.copy(
                    status = ImportStatus.CANCELLED.name,
                    progress = 0f,
                    statusMessage = "Cancelled by user",
                    errorMessage = null,
                    completedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun cancelTrackOperations(trackId: String) {
        GrowingDownloadRegistry.cancelByTrackId(trackId)
        GrowingDownloadRegistry.cancelByTrackId("${trackId}__play")
        val matchingJobIds = buildSet {
            addAll(activeJobMeta.entries.filter { it.value.first == trackId || it.value.first == "${trackId}__play" }.map { it.key })
            addAll(activeJobs.keys.filter { it.startsWith("stream_${trackId}") || it == "dl_$trackId" })
        }
        matchingJobIds.forEach { jid ->
            activeJobs[jid]?.cancel()
            activeJobMeta.remove(jid)
            runCatching { com.yausername.youtubedl_android.YoutubeDL.getInstance().destroyProcessById(jid) }
        }
        runCatching { com.yausername.youtubedl_android.YoutubeDL.getInstance().destroyProcessById("stream_$trackId") }
        runCatching { com.yausername.youtubedl_android.YoutubeDL.getInstance().destroyProcessById("dl_$trackId") }
        scope.launch {
            matchingJobIds.forEach { jid ->
                val existing = importJobDao.getById(jid) ?: return@forEach
                importJobDao.upsert(
                    existing.copy(
                        status = ImportStatus.CANCELLED.name,
                        progress = 0f,
                        statusMessage = "Cancelled by user",
                        errorMessage = null,
                        completedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun retryJob(job: ImportJob) {
        when (job.sourceType) {
            ImportSourceType.DIRECT_URL -> importFromDirectUrl(job.sourceUri)
            ImportSourceType.DEVICE_SCAN -> scanDeviceMediaStore()
            ImportSourceType.LOCAL_FOLDER -> importLocalFolder(Uri.parse(job.sourceUri))
            ImportSourceType.LOCAL_FILE -> importLocalFiles(listOf(Uri.parse(job.sourceUri)))
        }
    }

    fun removeJob(jobId: String) {
        scope.launch { importJobDao.deleteById(jobId) }
    }

    fun clearFinishedJobs() {
        scope.launch { importJobDao.clearFinished() }
    }

    private fun launchJob(
        jobId: String,
        type: ImportSourceType,
        uri: String,
        title: String,
        block: suspend () -> Unit
    ) {
        val createdAt = System.currentTimeMillis()
        val job = scope.launch {
            updateJob(jobId, type, uri, title, ImportStatus.PENDING, 0f, "Queued...", createdAt = createdAt)
            try {
                block()
            } catch (_: CancellationException) {
                updateJob(
                    jobId, type, uri, title, ImportStatus.CANCELLED, 0f, "Cancelled",
                    createdAt = createdAt, completedAt = System.currentTimeMillis()
                )
            } catch (t: Throwable) {
                updateJob(
                    jobId, type, uri, title, ImportStatus.FAILED, 0f, "Failed",
                    errorMessage = t.message ?: "Import failed",
                    createdAt = createdAt, completedAt = System.currentTimeMillis()
                )
            } finally {
                activeJobs.remove(jobId)
            }
        }
        activeJobs[jobId] = job
    }

    private suspend fun updateJob(
        id: String,
        type: ImportSourceType,
        uri: String,
        title: String,
        status: ImportStatus,
        progress: Float,
        message: String,
        errorMessage: String? = null,
        trackId: String? = null,
        createdAt: Long = System.currentTimeMillis(),
        completedAt: Long? = null
    ) {
        importJobDao.upsert(
            ImportJobEntity(
                id = id,
                sourceType = type.name,
                sourceUri = uri,
                title = title,
                status = status.name,
                progress = progress.coerceIn(0f, 1f),
                statusMessage = message,
                errorMessage = errorMessage,
                trackId = trackId,
                createdAt = createdAt,
                completedAt = completedAt
            )
        )
    }

    private sealed interface SingleImportOutcome {
        data class Imported(val track: Track) : SingleImportOutcome
        data object Duplicate : SingleImportOutcome
        data object Unsupported : SingleImportOutcome
    }

    private suspend fun importSingleUri(uri: Uri, displayName: String): SingleImportOutcome {
        val mime = context.contentResolver.getType(uri)
        if (!AudioFormatSupport.isSupportedExtension(displayName) && !AudioFormatSupport.isSupportedMimeType(mime)) {
            return SingleImportOutcome.Unsupported
        }
        val ext = AudioFormatSupport.inferExtensionFromMimeOrUrl(mime, displayName)
        val tempFile = File.createTempFile("spoopify_imp_", ".$ext", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return SingleImportOutcome.Unsupported

            if (!AudioFormatSupport.isValidAudioFile(tempFile)) {
                return SingleImportOutcome.Unsupported
            }

            val hash = MetadataExtractor.computeSha256(tempFile)
            val meta = MetadataExtractor.extractFromFile(tempFile, displayName)
            val dup = musicRepository.findDuplicate(hash, "", meta.title, meta.artist, meta.durationMs)
            if (dup != null) {
                return SingleImportOutcome.Duplicate
            }

            val quality = settingsRepository.getSnapshot().audioQuality
            val trackId = UUID.randomUUID().toString()
            val dest: File
            val finalMime: String
            if (quality.isLowBitrate) {
                val res = AudioTranscoder.transcodeToLowBitrate(tempFile, tracksDir, trackId, quality)
                dest = res.outputFile
                finalMime = res.mimeType
            } else {
                dest = File(tracksDir, "$trackId.$ext")
                tempFile.copyTo(dest, overwrite = true)
                finalMime = meta.mimeType
            }
            val artPath = artworkManager.saveArtwork(meta.artworkBytes, trackId)

            val track = Track(
                id = trackId,
                title = meta.title,
                artist = meta.artist,
                album = meta.album,
                albumArtist = meta.albumArtist,
                genre = meta.genre,
                trackNumber = meta.trackNumber,
                durationMs = meta.durationMs,
                filePath = dest.absolutePath,
                artworkPath = artPath,
                fileSize = dest.length(),
                fileHash = MetadataExtractor.computeSha256(dest),
                mimeType = finalMime,
                replayGainDb = meta.replayGainDb
            )
            musicRepository.insertTrack(track)
            return SingleImportOutcome.Imported(track)
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private suspend fun collectAudioDocuments(dir: DocumentFile, out: MutableList<DocumentFile>) {
        coroutineContext.ensureActive()
        dir.listFiles().forEach { child ->
            if (child.isDirectory) {
                collectAudioDocuments(child, out)
            } else if (child.isFile) {
                val name = child.name.orEmpty()
                if (AudioFormatSupport.isSupportedExtension(name) || AudioFormatSupport.isSupportedMimeType(child.type)) {
                    out.add(child)
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        c.getString(idx)?.let { if (it.isNotBlank()) return it }
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "audio_track.mp3"
    }

    private fun buildSummary(imported: Int, duplicates: Int, skipped: Int): String {
        val parts = mutableListOf<String>()
        parts.add("$imported imported")
        if (duplicates > 0) parts.add("$duplicates duplicate${if (duplicates == 1) "" else "s"} skipped")
        if (skipped > 0) parts.add("$skipped unsupported")
        return parts.joinToString(" • ")
    }

    private data class MediaStoreCandidate(
        val uri: String,
        val displayName: String,
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long,
        val size: Long,
        val mimeType: String,
        val trackNumber: Int
    )
}
