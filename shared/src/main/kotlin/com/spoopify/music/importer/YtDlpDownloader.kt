package com.spoopify.music.importer

import com.google.gson.JsonParser
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.GrowingFileInputStream
import com.spoopify.music.audio.Mp3FrameValidator
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PipelineState
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.importer.providers.YouTubeSearchProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Exact Android port of Spoopify MC's YtDlpDownloader.java:
 * - resolveSpotifyMetadata(): oEmbed + /embed/track/<id> (6s timeouts, browser UA, zero API keys)
 * - searchMusic(): ytsearch{LIMIT}:{QUERY} official audio -> fallback ytsearch{LIMIT}:{QUERY},
 *   Spotify URL -> ARTIST - TITLE Official Audio -> YouTube search, SoundCloud -> ytsearch fallback,
 *   --no-warnings --flat-playlist --print %(title)s###%(uploader)s###%(duration_string)s###%(webpage_url)s
 * - downloadAudio(): --no-playlist --no-warnings -x --audio-format mp3 --ffmpeg-location ... -o ...
 * - streamAndDownload(): yt-dlp --no-playlist --no-warnings -q -f bestaudio/best -o - |
 *   ffmpeg -y -i pipe:0 -f mp3 -vn -b:a 192k <outputFile>, signaling ready at >= 8192 bytes,
 *   with automatic fallback to downloadAudio() if the stream pipeline fails.
 */
interface MediaRuntimeProvider

class YtDlpDownloader(
    private val runtime: MediaRuntimeProvider? = null,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val isLowDataMode: () -> Boolean = { false },
    private val streamBitrateKbps: () -> Int = { 192 },
    private val onCacheHit: (Long) -> Unit = {},
    private val onMediaBytes: (Long) -> Unit = {},
    private val executor: YtDlpExecutor = NoOpYtDlpExecutor,
    private val fastAudioResolver: FastYouTubeAudioResolver? = if (runtime != null) FastYouTubeAudioResolver(httpClient) else null,
    private val streamSpecCache: FastYouTubeAudioResolver.StreamSpecCache = FastYouTubeAudioResolver.StreamSpecCache()
) {

    private object NoOpYtDlpExecutor : YtDlpExecutor {
        override suspend fun ensureReady(): Result<Unit> =
            Result.failure(IllegalStateException("YtDlpExecutor not configured"))

        override fun ffmpegLocation(): String? = null

        override fun execute(
            target: String,
            options: List<Pair<String, String?>>,
            processId: String?,
            cancelToken: AtomicBoolean?,
            onLine: ((Float, String) -> Unit)?
        ): ExecutionOutput = ExecutionOutput(1, "", "YtDlpExecutor not configured")

        override fun startStreamPipeline(
            target: String,
            outputFile: File,
            cancelToken: AtomicBoolean
        ): StreamProcesses = throw UnsupportedOperationException("YtDlpExecutor not configured")
    }

    private data class CachedSearchEntry(
        val timestampMs: Long,
        val results: List<OnlineSearchResult>
    )

    private data class CachedSpotifyEntry(
        val timestampMs: Long,
        val meta: SpotifyMeta
    )

    private val fastSearch = FastYouTubeSearch(httpClient)
    private val useFastHttpSearch: Boolean = (runtime != null)

    private val searchCacheLock = Any()
    private val searchCache = object : LinkedHashMap<String, CachedSearchEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearchEntry>?): Boolean = size > 30
    }
    private val spotifyMetaCache = object : LinkedHashMap<String, CachedSpotifyEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSpotifyEntry>?): Boolean = size > 50
    }

    data class SpotifyMeta(
        val title: String,
        val artist: String,
        val thumbnailUrl: String? = null
    )

    data class DownloadResult(
        val audioFile: File,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val sourceUrl: String,
        val replacedByFallback: Boolean = false
    )

    fun effectiveStreamBitrateKbps(): Int = streamBitrateKbps().coerceIn(8, 192)

    data class ExecutionOutput(
        val exitCode: Int,
        val stdout: String,
        val stderr: String
    )

    data class ExtractedStreamSpec(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val ext: String = "",
        val codec: String = "",
        val protocol: String = "https",
        val contentLength: Long = -1L,
        val bitrateKbps: Int = 192,
        val title: String? = null,
        val artist: String? = null,
        val durationMs: Long = 0L
    )

    data class FfmpegPipeProcess(
        val process: Process,
        val inputStream: OutputStream,
        val outputStream: InputStream,
        val errorSummaryProvider: () -> String = { "" }
    )

    data class StreamProcesses(
        val ytdlpProcess: Process,
        val ffmpegProcess: Process,
        val pipeThread: Thread,
        val errorSummaryProvider: () -> String = { "" }
    )

    interface YtDlpExecutor {
        val managesFfmpegAndJsInternally: Boolean
            get() = false

        suspend fun ensureReady(): Result<Unit>
        suspend fun ensureFfmpegReady(): Result<Unit> = ensureReady()
        suspend fun refreshExtractorIfNeeded(): Boolean = false
        fun ffmpegLocation(): String?
        fun cancelProcessById(processId: String) {}
        fun execute(
            target: String,
            options: List<Pair<String, String?>>,
            processId: String?,
            cancelToken: AtomicBoolean?,
            onLine: ((Float, String) -> Unit)? = null
        ): ExecutionOutput

        fun extractStreamSpec(
            target: String,
            lowData: Boolean,
            cancelToken: AtomicBoolean
        ): ExtractedStreamSpec? = null

        fun startFfmpegPipe(
            inputExt: String,
            bitrateKbps: Int,
            durationMs: Long,
            cancelToken: AtomicBoolean
        ): FfmpegPipeProcess? = null

        fun startStreamPipeline(
            target: String,
            outputFile: File,
            cancelToken: AtomicBoolean
        ): StreamProcesses

        fun startStreamPipeline(
            target: String,
            outputFile: File,
            cancelToken: AtomicBoolean,
            durationMs: Long
        ): StreamProcesses = startStreamPipeline(target, outputFile, cancelToken)
    }

    class ActiveDownload(
        private val processes: List<Process>,
        private val processIds: List<String>,
        private val cancelled: AtomicBoolean,
        private val onCancelExtra: (() -> Unit)? = null,
        private val onCancelProcessId: ((String) -> Unit)? = null
    ) : GrowingDownloadRegistry.CancellableHandle {

        private val processListLock = Any()
        private val extraProcesses = mutableListOf<Process>()

        fun attachProcess(process: Process) {
            synchronized(processListLock) {
                if (cancelled.get()) {
                    runCatching { process.destroyForcibly() }
                } else {
                    extraProcesses.add(process)
                }
            }
        }

        override fun cancel() {
            cancelled.set(true)
            runCatching { onCancelExtra?.invoke() }
            for (pid in processIds) {
                runCatching { onCancelProcessId?.invoke(pid) }
            }
            for (p in processes) {
                runCatching { p.destroyForcibly() }
            }
            synchronized(processListLock) {
                for (p in extraProcesses) {
                    runCatching { p.destroyForcibly() }
                }
            }
        }
    }

    // ------------------------------------------------------------------------
    // Spotify Metadata Resolution (Exact port of YtDlpDownloader.java:79-150)
    // ------------------------------------------------------------------------
    fun resolveSpotifyMetadata(spotifyUrl: String): SpotifyMeta? {
        return try {
            val cleanUrl = if (spotifyUrl.trim().startsWith("http", ignoreCase = true)) {
                spotifyUrl.trim()
            } else {
                "https://${spotifyUrl.trim()}"
            }
            val cacheKey = cleanUrl.substringBefore('?').lowercase()
            val now = System.currentTimeMillis()
            synchronized(searchCacheLock) {
                val cached = spotifyMetaCache[cacheKey]
                if (cached != null && now - cached.timestampMs <= SPOTIFY_CACHE_TTL_MS) {
                    onCacheHit(24_000L)
                    return cached.meta
                }
            }

            var title: String? = null
            var artist: String? = null
            var thumbnailUrl: String? = null

            // Query Spotify oEmbed + embed page concurrently (6s timeouts, browser UA, zero API keys)
            val latch = CountDownLatch(1)
            var embedTitle: String? = null
            var embedArtist: String? = null
            val embedThread = Thread({
                try {
                    val embedUrl = buildSpotifyEmbedUrl(cleanUrl)
                    val req = Request.Builder()
                        .url(embedUrl)
                        .header("User-Agent", BROWSER_USER_AGENT)
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val html = resp.body?.string().orEmpty()
                            val parsed = parseSpotifyEmbedHtml(html)
                            embedTitle = parsed.first
                            embedArtist = parsed.second
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }, "Spoopify-SpotifyEmbed").apply {
                isDaemon = true
                start()
            }

            try {
                val encoded = URLEncoder.encode(cleanUrl, StandardCharsets.UTF_8.name())
                val oembedUrl = "https://open.spotify.com/oembed?url=$encoded"
                val req = Request.Builder()
                    .url(oembedUrl)
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = resp.body?.string().orEmpty()
                        title = extractJsonString(json, "title")
                        thumbnailUrl = extractJsonString(json, "thumbnail_url")
                    }
                }
            } catch (_: Exception) {
            }

            runCatching { latch.await(7, TimeUnit.SECONDS) }
            if (!embedArtist.isNullOrBlank()) {
                artist = embedArtist
            }
            if (title.isNullOrBlank() && !embedTitle.isNullOrBlank()) {
                title = embedTitle
            }
            check(embedThread.name.isNotEmpty())

            if (!title.isNullOrBlank()) {
                val finalArtist = if (artist.isNullOrBlank()) "Spotify" else artist!!
                SpotifyMeta(title = title!!, artist = finalArtist, thumbnailUrl = thumbnailUrl).also { meta ->
                    synchronized(searchCacheLock) {
                        spotifyMetaCache[cacheKey] = CachedSpotifyEntry(System.currentTimeMillis(), meta)
                    }
                }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------------
    // Music Search (Exact port of YtDlpDownloader.java:152-248)
    // ------------------------------------------------------------------------
    suspend fun searchMusic(
        query: String,
        limit: Int = 10,
        engine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY
    ): List<OnlineSearchResult> {
        if (query.isBlank()) return emptyList()
        val trimmed = query.trim()
        val effectiveLimit = if (isLowDataMode()) limit.coerceAtMost(5) else limit
        val normalizedKey = trimmed.replace(MULTI_SPACE_REGEX, " ").lowercase()
        val cacheKey = "${engine.name}:$effectiveLimit:$normalizedKey"
        val now = System.currentTimeMillis()
        synchronized(searchCacheLock) {
            val cached = searchCache[cacheKey]
            if (cached != null && now - cached.timestampMs <= SEARCH_CACHE_TTL_MS) {
                onCacheHit(48_000L)
                return cached.results
            }
        }

        val computed = searchMusicUncached(trimmed, effectiveLimit, engine)
        if (computed.isNotEmpty()) {
            synchronized(searchCacheLock) {
                searchCache[cacheKey] = CachedSearchEntry(System.currentTimeMillis(), computed)
            }
        }
        return computed
    }

    private suspend fun searchMusicUncached(
        trimmed: String,
        limit: Int,
        engine: OnlineSearchEngine
    ): List<OnlineSearchResult> {

        val isUrl = isSupportedUrlInput(trimmed)

        // Direct audio file URL works even if yt-dlp runtime isn't available on exotic ABIs
        if (isUrl && isLikelyDirectAudioFile(trimmed)) {
            val directTarget = normalizeUrl(trimmed)
            val readyRes = executor.ensureReady()
            if (readyRes.isFailure) {
                return listOf(buildDirectAudioResult(directTarget))
            }
            val probed = executeSearchQuery(directTarget, OnlineSearchEngine.SPOTIFY)
            return if (probed.isNotEmpty()) probed else listOf(buildDirectAudioResult(directTarget))
        }

        if (!useFastHttpSearch) {
            executor.ensureReady().getOrThrow()
        }

        // Spotify Track URL -> resolve metadata -> "ARTIST - TITLE Official Audio" -> fast HTTP or ytsearch
        if (isUrl && trimmed.contains("spotify.com", ignoreCase = true)) {
            val cleanSpotifyUrl = normalizeUrl(trimmed)
            val meta = resolveSpotifyMetadata(cleanSpotifyUrl)
                ?: throw IllegalStateException("Could not resolve metadata from this Spotify URL.")

            if (useFastHttpSearch) {
                val fastHits = fastSearch.searchForResolvedTrack(
                    title = meta.title,
                    artist = meta.artist,
                    limit = limit,
                    isLowDataMode = isLowDataMode(),
                    sourceEngine = OnlineSearchEngine.SPOTIFY,
                    preferredThumbnailUrl = meta.thumbnailUrl
                )
                if (fastHits.isNotEmpty()) {
                    return fastHits
                }
            }

            executor.ensureReady().getOrThrow()
            val searchQuery = if (!meta.artist.equals("Spotify", ignoreCase = true) && meta.artist.isNotBlank()) {
                "${meta.artist} - ${meta.title} Official Audio"
            } else {
                "${meta.title} Official Audio"
            }

            var ytResults = executeSearchQuery("ytsearch$limit:$searchQuery", OnlineSearchEngine.SPOTIFY)
            if (ytResults.isEmpty()) {
                val fallbackQuery = if (!meta.artist.equals("Spotify", ignoreCase = true) && meta.artist.isNotBlank()) {
                    "${meta.artist} - ${meta.title}"
                } else {
                    meta.title
                }
                ytResults = executeSearchQuery("ytsearch$limit:$fallbackQuery", OnlineSearchEngine.SPOTIFY)
            }
            if (ytResults.isEmpty()) {
                throw IllegalStateException("No matching YouTube audio found for \"${meta.artist} - ${meta.title}\".")
            }

            val ranked = TrackMatcher.deduplicateAndRank(
                candidates = ytResults,
                targetTitle = meta.title,
                targetArtist = if (meta.artist.equals("Spotify", ignoreCase = true)) "" else meta.artist,
                rawQuery = searchQuery
            )
            return ranked.mapIndexed { idx, item ->
                val thumb = if (idx == 0) (meta.thumbnailUrl ?: item.artworkUrl) else item.artworkUrl
                item.copy(
                    artworkUrl = thumb,
                    sourceEngine = OnlineSearchEngine.SPOTIFY,
                    matchedSourceLabel = if (idx == 0) {
                        "Spotify Match • Official Audio"
                    } else {
                        "Spotify • YouTube Audio"
                    }
                )
            }
        }

        // Non-Spotify URL (YouTube, SoundCloud, direct supported web URL)
        if (isUrl) {
            val target = normalizeUrl(trimmed)
            val source = if (trimmed.contains("soundcloud.com", ignoreCase = true)) {
                OnlineSearchEngine.SOUNDCLOUD
            } else {
                OnlineSearchEngine.SPOTIFY
            }
            if (useFastHttpSearch && source == OnlineSearchEngine.SPOTIFY && YouTubeSearchProvider.isYouTubeUrl(target)) {
                val fastSingle = fastSearch.resolveYouTubeUrl(
                    rawUrl = target,
                    isLowDataMode = isLowDataMode(),
                    sourceEngine = OnlineSearchEngine.SPOTIFY
                )
                if (fastSingle != null) {
                    return listOf(fastSingle)
                }
            }
            executor.ensureReady().getOrThrow()
            return executeSearchQuery(target, source)
        }

        // Normal text search
        return if (engine == OnlineSearchEngine.SOUNDCLOUD) {
            executor.ensureReady().getOrThrow()
            val scTarget = "scsearch$limit:$trimmed"
            val results = executeSearchQuery(scTarget, OnlineSearchEngine.SOUNDCLOUD)
            if (results.isNotEmpty()) {
                results
            } else {
                val fastFb = if (useFastHttpSearch) {
                    fastSearch.searchText(
                        query = trimmed,
                        limit = limit,
                        sourceEngine = OnlineSearchEngine.SOUNDCLOUD,
                        isLowDataMode = isLowDataMode()
                    ).map { item ->
                        item.copy(
                            sourceEngine = OnlineSearchEngine.SOUNDCLOUD,
                            matchedSourceLabel = "SoundCloud (YouTube Fallback)"
                        )
                    }
                } else {
                    emptyList()
                }
                if (fastFb.isNotEmpty()) {
                    fastFb
                } else {
                    val ytTarget = "ytsearch$limit:$trimmed"
                    executeSearchQuery(ytTarget, OnlineSearchEngine.SOUNDCLOUD).map { item ->
                        item.copy(
                            sourceEngine = OnlineSearchEngine.SOUNDCLOUD,
                            matchedSourceLabel = "SoundCloud (YouTube Fallback)"
                        )
                    }
                }
            }
        } else {
            if (useFastHttpSearch) {
                val fastResults = fastSearch.searchText(
                    query = trimmed,
                    limit = limit,
                    sourceEngine = OnlineSearchEngine.SPOTIFY,
                    isLowDataMode = isLowDataMode()
                )
                if (fastResults.isNotEmpty()) {
                    return fastResults
                }
                executor.ensureReady().getOrThrow()
            }

            // Default Spotify-style search: ytsearch{LIMIT}:{QUERY} official audio -> fallback ytsearch{LIMIT}:{QUERY}
            val officialTarget = "ytsearch$limit:$trimmed official audio"
            var results = executeSearchQuery(officialTarget, OnlineSearchEngine.SPOTIFY)
            if (results.isEmpty()) {
                val plainTarget = "ytsearch$limit:$trimmed"
                results = executeSearchQuery(plainTarget, OnlineSearchEngine.SPOTIFY)
            }
            if (results.isEmpty()) return emptyList()

            val (parsedArtist, parsedTitle) = TrackMatcher.parseArtistAndTitle(trimmed)
            TrackMatcher.deduplicateAndRank(
                candidates = results,
                targetTitle = if (parsedArtist.isNotBlank()) parsedTitle else trimmed,
                targetArtist = parsedArtist,
                rawQuery = trimmed
            )
        }
    }

    internal fun executeSearchQuery(
        target: String,
        sourceEngine: OnlineSearchEngine
    ): List<OnlineSearchResult> {
        val options = listOf(
            "--no-warnings" to null,
            "--flat-playlist" to null,
            "--skip-download" to null,
            "--socket-timeout" to "6",
            "--extractor-retries" to "1",
            "--print" to SEARCH_PRINT_TEMPLATE
        )
        val out = runCatching {
            executor.execute(
                target = target,
                options = options,
                processId = null,
                cancelToken = null
            )
        }.getOrNull() ?: return emptyList()

        val lowData = isLowDataMode()
        return parseSearchOutput(out.stdout, target, sourceEngine, useCompactArt = lowData)
    }

    // ------------------------------------------------------------------------
    // Standard Full Download & MP3 Conversion (YtDlpDownloader.java:443-603)
    // ------------------------------------------------------------------------
    suspend fun downloadAudio(
        urlOrQuery: String,
        outputDir: File,
        uuid: String,
        cancelToken: AtomicBoolean = AtomicBoolean(false),
        processId: String = "dl_$uuid",
        knownTitle: String? = null,
        knownArtist: String? = null,
        knownDurationMs: Long = 0L,
        progressCallback: ((PipelineState, String, Float) -> Unit)? = null
    ): DownloadResult {
        val cleanUrl = urlOrQuery.trim().replace("\"", "").replace("'", "")
        val isSearch = !cleanUrl.lowercase().startsWith("http://") && !cleanUrl.lowercase().startsWith("https://")
        var target = if (isSearch) "ytsearch1:$cleanUrl" else cleanUrl

        var title = knownTitle?.takeIf { it.isNotBlank() } ?: if (isSearch) cleanUrl else "Imported Track"
        var artist = knownArtist?.takeIf { it.isNotBlank() } ?: "Online Audio"
        var durationMs = knownDurationMs.coerceAtLeast(0L)

        val needsSpotifyMeta = cleanUrl.contains("spotify.com", ignoreCase = true) &&
            (knownTitle.isNullOrBlank() || knownArtist.isNullOrBlank() || knownArtist.equals("Spotify", ignoreCase = true))
        if (cleanUrl.contains("spotify.com", ignoreCase = true)) {
            if (needsSpotifyMeta) {
                progressCallback?.invoke(PipelineState.RESOLVING_METADATA, "Loading...", 0.1f)
                val meta = resolveSpotifyMetadata(cleanUrl)
                if (meta != null && meta.title.isNotBlank()) {
                    title = meta.title
                    artist = meta.artist
                    val query = if (!meta.artist.equals("Spotify", ignoreCase = true) && meta.artist.isNotBlank()) {
                        "${meta.artist} - ${meta.title} Official Audio"
                    } else {
                        "${meta.title} Official Audio"
                    }
                    target = "ytsearch1:$query"
                }
            } else {
                val query = if (!artist.equals("Spotify", ignoreCase = true) && artist.isNotBlank()) {
                    "$artist - $title Official Audio"
                } else {
                    "$title Official Audio"
                }
                target = "ytsearch1:$query"
            }
        }

        if (cancelToken.get()) throw InterruptedException("Download cancelled by user")
        if (!outputDir.exists()) outputDir.mkdirs()

        progressCallback?.invoke(PipelineState.DOWNLOADING, "Connecting...", 0.08f)

        val lowData = isLowDataMode()
        val session = GrowingDownloadRegistry.getSessionForTrack(uuid)
        val outMp3File = File(outputDir, "$uuid.mp3")

        // Prefer cached/InnerTube direct resolution (~0-350ms vs 10s Python yt-dlp startup) before falling back to subprocess
        val resolvedPair = resolveFastStreamSpec(
            initialTarget = target,
            isSearchQuery = isSearch || target.startsWith("ytsearch"),
            lowData = lowData,
            knownDurationMs = durationMs,
            cancelToken = cancelToken
        )
        val directExtracted = resolvedPair?.first
        if (directExtracted != null) {
            if (knownTitle.isNullOrBlank() && !directExtracted.title.isNullOrBlank()) {
                title = directExtracted.title
            }
            if (knownArtist.isNullOrBlank() && !directExtracted.artist.isNullOrBlank()) {
                artist = directExtracted.artist
            }
            if (durationMs <= 0L && directExtracted.durationMs > 0L) {
                durationMs = directExtracted.durationMs
            }
        }

        if (directExtracted != null && !cancelToken.get()) {
            progressCallback?.invoke(PipelineState.DOWNLOADING, "Downloading...", 0.14f)
            session?.let { GrowingDownloadRegistry.attachStreamSpec(it.trackId, directExtracted, httpClient) }
            val eagerFallbackFuture = if (isIosInnerTubeSpec(directExtracted) && !isLikelyDirectAudioFile(target)) {
                launchEagerYtdlpExtract(target, lowData, cancelToken, session)
            } else {
                null
            }
            val fastAttempt = runCatching {
                downloadSpecToMp3File(
                    spec = directExtracted,
                    outputFile = outMp3File,
                    cancelToken = cancelToken,
                    durationMs = durationMs.coerceAtLeast(directExtracted.durationMs),
                    registrySession = session,
                    onHttpAuthRefresh = { _, currentHttp ->
                        val refreshed = resolveContinuationSpec(
                            target = target,
                            lowData = lowData,
                            eagerFuture = eagerFallbackFuture,
                            cancelToken = cancelToken,
                            session = session
                        )
                        if (refreshed != null && isByteCompatibleStream(currentHttp.url, currentHttp.contentLength, refreshed)) {
                            HttpRangeStreamFetcher.StreamHttpSpec(
                                url = refreshed.url,
                                headers = refreshed.headers,
                                contentLength = refreshed.contentLength
                            )
                        } else {
                            null
                        }
                    },
                    progressCallback = { state, msg, pct, _ ->
                        progressCallback?.invoke(state, msg, pct)
                    }
                )
            }
            if (cancelToken.get()) {
                cleanupPartialFiles(outputDir, uuid)
                throw InterruptedException("Download cancelled by user")
            }
            if (fastAttempt.isSuccess && outMp3File.exists() && outMp3File.length() >= 1024L) {
                onMediaBytes(outMp3File.length())
                return DownloadResult(
                    audioFile = outMp3File,
                    title = title,
                    artist = artist,
                    durationMs = durationMs.coerceAtLeast(directExtracted.durationMs),
                    sourceUrl = cleanUrl
                )
            }
            val ytdlpDirect = if (!cancelToken.get() && eagerFallbackFuture != null) {
                runCatching { eagerFallbackFuture.get(12, TimeUnit.SECONDS) }.getOrNull()
            } else {
                null
            }
            if (ytdlpDirect != null && ytdlpDirect.url != directExtracted.url && !cancelToken.get()) {
                cleanupPartialFiles(outputDir, uuid)
                val secondAttempt = runCatching {
                    downloadSpecToMp3File(
                        spec = ytdlpDirect,
                        outputFile = outMp3File,
                        cancelToken = cancelToken,
                        durationMs = durationMs.coerceAtLeast(ytdlpDirect.durationMs),
                        registrySession = session,
                        progressCallback = { state, msg, pct, _ ->
                            progressCallback?.invoke(state, msg, pct)
                        }
                    )
                }
                if (!cancelToken.get() && secondAttempt.isSuccess && outMp3File.exists() && outMp3File.length() >= 1024L) {
                    onMediaBytes(outMp3File.length())
                    return DownloadResult(
                        audioFile = outMp3File,
                        title = title,
                        artist = artist,
                        durationMs = durationMs.coerceAtLeast(ytdlpDirect.durationMs),
                        sourceUrl = cleanUrl
                    )
                }
            }
            cleanupPartialFiles(outputDir, uuid)
        }

        executor.ensureFfmpegReady().getOrThrow()

        // Step 1 (fallback only): Retrieve metadata via yt-dlp when caller and fast resolver lacked title
        if (knownTitle.isNullOrBlank() && directExtracted?.title.isNullOrBlank()) {
            runCatching {
                val metaOut = executor.execute(
                    target = target,
                    options = listOf(
                        "--no-playlist" to null,
                        "--no-warnings" to null,
                        "--print" to "%(title)s###%(artist)s###%(uploader)s###%(duration)s"
                    ),
                    processId = "${processId}_meta",
                    cancelToken = cancelToken
                )
                for (line in metaOut.stdout.lines()) {
                    if (line.contains("###")) {
                        val parts = line.split("###")
                        if (parts.isNotEmpty() && parts[0].isNotBlank() && !parts[0].equals("NA", ignoreCase = true)) {
                            title = parts[0].trim()
                        }
                        if (parts.size > 1 && parts[1].isNotBlank() && !parts[1].equals("NA", ignoreCase = true)) {
                            artist = parts[1].trim()
                        } else if (parts.size > 2 && parts[2].isNotBlank() && !parts[2].equals("NA", ignoreCase = true)) {
                            artist = parts[2].trim()
                        }
                        if (parts.size > 3 && parts[3].isNotBlank() && !parts[3].equals("NA", ignoreCase = true)) {
                            parts[3].trim().toDoubleOrNull()?.let { secs ->
                                durationMs = (secs * 1000.0).toLong().coerceAtLeast(0L)
                            }
                        }
                        break
                    }
                }
            }
        }

        if (cancelToken.get()) throw InterruptedException("Download cancelled by user")

        // Step 2: Download & Convert to MP3 via yt-dlp subprocess fallback
        progressCallback?.invoke(
            PipelineState.DOWNLOADING,
            "Downloading...",
            if (knownTitle.isNullOrBlank()) 0.3f else 0.18f
        )

        val outPattern = File(outputDir, "$uuid.%(ext)s").absolutePath
        val ffmpegLoc = executor.ffmpegLocation()
        val dlOptions = mutableListOf<Pair<String, String?>>(
            "--no-playlist" to null,
            "--no-warnings" to null,
            "--newline" to null,
            "--socket-timeout" to "10",
            "--retries" to "5",
            "--fragment-retries" to "5",
            "--retry-sleep" to "1",
            "--http-chunk-size" to HttpRangeStreamFetcher.DEFAULT_CHUNK_SIZE_BYTES.toString(),
            "--concurrent-fragments" to "3"
        )
        if (lowData) {
            dlOptions.add("-f" to "bestaudio[abr<=96]/bestaudio[abr<=128]/bestaudio/best")
        }
        if (!ffmpegLoc.isNullOrBlank()) {
            if (!executor.managesFfmpegAndJsInternally) {
                dlOptions.add("--ffmpeg-location" to ffmpegLoc)
            }
            dlOptions.add("-x" to null)
            dlOptions.add("--audio-format" to "mp3")
        } else if (!lowData) {
            dlOptions.add("-f" to "ba[ext=mp3]/ba[ext=m4a]/ba")
        }
        dlOptions.add("-o" to outPattern)

        val errorLines = mutableListOf<String>()
        val progressStart = if (knownTitle.isNullOrBlank()) 0.3f else 0.18f
        val progressSpan = 0.85f - progressStart

        fun runDownloadAttempt(attemptProcessId: String): ExecutionOutput {
            return executor.execute(
                target = target,
                options = dlOptions,
                processId = attemptProcessId,
                cancelToken = cancelToken
            ) { pctFloat, line ->
                val lower = line.lowercase()
                if (lower.contains("error:") || lower.contains("unable to") || lower.contains("failed")) {
                    errorLines.add(line.trim())
                }
                when {
                    line.contains("[ExtractAudio]") -> {
                        progressCallback?.invoke(PipelineState.DOWNLOADING, "Converting to MP3...", 0.9f)
                    }
                    pctFloat >= 0f -> {
                        val pct = (pctFloat / 100f).coerceIn(0f, 1f)
                        val overall = progressStart + pct * progressSpan
                        progressCallback?.invoke(PipelineState.DOWNLOADING, "Downloading... ${(pct * 100).toInt()}%", overall)
                    }
                    line.contains("[download]") && line.contains("%") -> {
                        parsePercentFromLine(line)?.let { pct ->
                            val overall = progressStart + pct * progressSpan
                            progressCallback?.invoke(PipelineState.DOWNLOADING, "Downloading... ${(pct * 100).toInt()}%", overall)
                        }
                    }
                }
            }
        }

        var result = runDownloadAttempt(processId)

        if (cancelToken.get()) {
            cleanupPartialFiles(outputDir, uuid)
            throw InterruptedException("Download cancelled by user")
        }

        var targetMp3 = findCompletedOutputFile(outputDir, uuid)
        if (targetMp3 == null) {
            val errBlob = (errorLines.joinToString("\n") + "\n" + result.stderr).lowercase()
            val retryableExtractorError = errBlob.contains("403") ||
                errBlob.contains("forbidden") ||
                errBlob.contains("unable to extract")
            if (retryableExtractorError && executor.refreshExtractorIfNeeded() && !cancelToken.get()) {
                cleanupPartialFiles(outputDir, uuid)
                errorLines.clear()
                progressCallback?.invoke(PipelineState.DOWNLOADING, "Retrying download...", progressStart)
                result = runDownloadAttempt("${processId}_r2")
                if (cancelToken.get()) {
                    cleanupPartialFiles(outputDir, uuid)
                    throw InterruptedException("Download cancelled by user")
                }
                targetMp3 = findCompletedOutputFile(outputDir, uuid)
            }
        }

        val verifiedFile = targetMp3 ?: run {
            cleanupPartialFiles(outputDir, uuid)
            val detail = errorLines.lastOrNull()
                ?: result.stderr.lines().lastOrNull { it.isNotBlank() }
                ?: "yt-dlp exited with code ${result.exitCode}"
            throw IOException("Download failed: $detail")
        }

        onMediaBytes(verifiedFile.length())
        return DownloadResult(
            audioFile = verifiedFile,
            title = title,
            artist = artist,
            durationMs = durationMs,
            sourceUrl = cleanUrl
        )
    }

    private fun findCompletedOutputFile(outputDir: File, uuid: String): File? {
        val exactMp3 = File(outputDir, "$uuid.mp3")
        if (exactMp3.exists() && exactMp3.canRead() && exactMp3.length() >= 1024L) {
            return exactMp3
        }
        val matches = outputDir.listFiles { _, name ->
            name.startsWith(uuid) && !name.endsWith(".part") && !name.endsWith(".ytdl")
        }
        return matches?.firstOrNull { it.exists() && it.canRead() && it.length() >= 1024L }
    }

    /**
     * Streams a resolved remote audio stream via chunked HTTP Range requests into [outputFile],
     * either passing MP3 bytes straight to disk or piping continuously through FFmpeg stdout
     * (`pipe:0 -> pipe:1`). Invokes [onReadyToPlay] immediately once [outputFile] contains valid
     * playable MPEG audio frames past any ID3v2 header, well before the full download finishes.
     */
    private fun isIosInnerTubeSpec(spec: ExtractedStreamSpec): Boolean {
        return spec.headers.entries.any { (k, v) ->
            k.equals("User-Agent", ignoreCase = true) && v.contains("youtube.ios", ignoreCase = true)
        }
    }

    private fun extractItagFromUrl(url: String): String? {
        return ITAG_PARAM_REGEX.find(url)?.groupValues?.getOrNull(1)
    }

    private fun isByteCompatibleStream(
        currentUrl: String,
        currentContentLength: Long,
        candidate: ExtractedStreamSpec
    ): Boolean {
        val itagA = extractItagFromUrl(currentUrl)
        val itagB = extractItagFromUrl(candidate.url)
        if (!itagA.isNullOrBlank() && !itagB.isNullOrBlank()) {
            return itagA == itagB && (currentContentLength <= 0L || candidate.contentLength <= 0L || currentContentLength == candidate.contentLength)
        }
        return currentContentLength > 0L && candidate.contentLength == currentContentLength
    }

    private fun launchEagerYtdlpExtract(
        target: String,
        lowData: Boolean,
        cancelToken: AtomicBoolean,
        session: GrowingDownloadRegistry.ActiveSession?
    ): CompletableFuture<ExtractedStreamSpec?> {
        val future = CompletableFuture<ExtractedStreamSpec?>()
        Thread({
            try {
                if (cancelToken.get()) {
                    future.complete(null)
                    return@Thread
                }
                val extracted = executor.extractStreamSpec(target, lowData, cancelToken)
                if (extracted != null && !cancelToken.get()) {
                    streamSpecCache.put(target, lowData, extracted, "yt-dlp Extract")
                    session?.let { GrowingDownloadRegistry.attachStreamSpec(it.trackId, extracted, httpClient) }
                }
                future.complete(extracted)
            } catch (_: Throwable) {
                future.complete(null)
            }
        }, "Spoopify-YtdlpSpecUpgrade").apply {
            isDaemon = true
            start()
        }
        return future
    }

    private fun resolveContinuationSpec(
        target: String,
        lowData: Boolean,
        eagerFuture: CompletableFuture<ExtractedStreamSpec?>?,
        cancelToken: AtomicBoolean,
        session: GrowingDownloadRegistry.ActiveSession?
    ): ExtractedStreamSpec? {
        if (cancelToken.get()) return null
        val fromFuture = eagerFuture?.let { fut ->
            runCatching { fut.get(30, TimeUnit.SECONDS) }.getOrNull()
        }
        if (fromFuture != null) {
            streamSpecCache.put(target, lowData, fromFuture, "yt-dlp Extract")
            session?.let { GrowingDownloadRegistry.attachStreamSpec(it.trackId, fromFuture, httpClient) }
            return fromFuture
        }
        val direct = runCatching { executor.extractStreamSpec(target, lowData, cancelToken) }.getOrNull()
        if (direct != null) {
            streamSpecCache.put(target, lowData, direct, "yt-dlp Extract")
            session?.let { GrowingDownloadRegistry.attachStreamSpec(it.trackId, direct, httpClient) }
        }
        return direct
    }

    private fun downloadSpecToMp3File(
        spec: ExtractedStreamSpec,
        outputFile: File,
        cancelToken: AtomicBoolean,
        durationMs: Long,
        registrySession: GrowingDownloadRegistry.ActiveSession?,
        activeDownload: ActiveDownload? = null,
        onReadyToPlay: (() -> Unit)? = null,
        onHttpAuthRefresh: ((failedOffset: Long, currentSpec: HttpRangeStreamFetcher.StreamHttpSpec) -> HttpRangeStreamFetcher.StreamHttpSpec?)? = null,
        progressCallback: ((PipelineState, String, Float, Long) -> Unit)? = null
    ) {
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) {
            outputFile.delete()
        }

        val targetKbps = effectiveStreamBitrateKbps()
        val lowData = isLowDataMode()
        val fetcher = HttpRangeStreamFetcher(
            httpClient = httpClient,
            chunkSizeBytes = 524_288L,
            firstChunkSizeBytes = 65_536L
        )
        val httpSpec = HttpRangeStreamFetcher.StreamHttpSpec(
            url = spec.url,
            headers = spec.headers,
            contentLength = spec.contentLength
        )
        val formatLabel = buildString {
            append(spec.ext.ifBlank { "audio" }.uppercase())
            if (spec.codec.isNotBlank()) append("/${spec.codec}")
            append(" -> MP3 ${targetKbps}k")
        }
        registrySession?.formatLabel = formatLabel

        val canPassthroughMp3 = spec.ext.equals("mp3", ignoreCase = true) &&
            !lowData &&
            (spec.bitrateKbps <= 0 || spec.bitrateKbps <= targetKbps + 32)

        val readySignaled = AtomicBoolean(false)
        var bytesWritten = 0L

        fun checkReadyToPlay() {
            if (!readySignaled.get() &&
                Mp3FrameValidator.hasValidMp3Start(outputFile, GrowingFileInputStream.MIN_READY_BYTES)
            ) {
                if (readySignaled.compareAndSet(false, true)) {
                    registrySession?.let { GrowingDownloadRegistry.markFirstValidMp3FrameWritten(it.trackId) }
                    onReadyToPlay?.invoke()
                }
            }
        }

        fun computeProgress(networkBytes: Long, remoteTotal: Long, currentWritten: Long): Float {
            if (remoteTotal > 0L) {
                return (0.12f + 0.86f * (networkBytes.toFloat() / remoteTotal.toFloat())).coerceIn(0.12f, 0.99f)
            }
            if (durationMs > 0L) {
                val estBytes = ((durationMs.coerceAtLeast(1000L) / 1000.0) * (targetKbps * 125.0)).coerceAtLeast(16_384.0)
                return (0.12f + 0.86f * (currentWritten.toDouble() / estBytes).toFloat()).coerceIn(0.12f, 0.99f)
            }
            return (0.15f + (currentWritten.toFloat() / 3_500_000f) * 0.8f).coerceIn(0.15f, 0.95f)
        }

        if (canPassthroughMp3) {
            FileOutputStream(outputFile).use { fos ->
                fetcher.streamToSink(
                    spec = httpSpec,
                    cancelToken = cancelToken,
                    onProgress = { p ->
                        registrySession?.let { s ->
                            GrowingDownloadRegistry.updateNetworkMetrics(
                                trackId = s.trackId,
                                networkBytesDownloaded = p.networkBytesDownloaded,
                                totalRemoteBytes = p.totalRemoteBytes,
                                throughputBps = p.throughputBps,
                                lastNetworkTimestampMs = p.lastNetworkDataTimestampMs,
                                retryCount = p.retryCount,
                                lastRetryReason = p.lastRetryReason,
                                formatLabel = "MP3 direct passthrough"
                            )
                        }
                        val prog = computeProgress(p.networkBytesDownloaded, p.totalRemoteBytes, bytesWritten)
                        val msg = if (readySignaled.get()) {
                            "Playing..."
                        } else {
                            "Buffering..."
                        }
                        progressCallback?.invoke(
                            if (readySignaled.get()) PipelineState.STREAMING else PipelineState.PREPARING_AUDIO,
                            msg,
                            prog,
                            bytesWritten
                        )
                    },
                    onConnected = {
                        registrySession?.let { GrowingDownloadRegistry.markFirstConnectionEstablished(it.trackId) }
                    },
                    onFirstBytes = {
                        registrySession?.let { GrowingDownloadRegistry.markFirstAudioBytesReceived(it.trackId) }
                    },
                    onHttpAuthRefresh = onHttpAuthRefresh
                ) { buf, off, len ->
                    fos.write(buf, off, len)
                    fos.flush()
                    bytesWritten += len
                    registrySession?.let { s ->
                        GrowingDownloadRegistry.notifyDataAppended(s.trackId, bytesWritten)
                    }
                    checkReadyToPlay()
                }
            }
            if (!readySignaled.get() && outputFile.length() >= GrowingFileInputStream.MIN_READY_BYTES) {
                readySignaled.set(true)
                registrySession?.let { GrowingDownloadRegistry.markFirstValidMp3FrameWritten(it.trackId) }
                onReadyToPlay?.invoke()
            }
            if (outputFile.length() < 1024L) {
                throw IOException("Direct audio stream produced empty output")
            }
            return
        }

        // Ensure FFmpeg native binary is unpacked right before launching pipe (direct MP3 skips this completely)
        val ffReady = kotlinx.coroutines.runBlocking { executor.ensureFfmpegReady() }
        if (ffReady.isFailure) {
            throw ffReady.exceptionOrNull() ?: IOException("FFmpeg unavailable")
        }

        // Non-MP3 or compressed stream: HTTP chunks -> FFmpeg pipe:0 -> FFmpeg pipe:1 -> growing outputFile
        val ffmpegPipe = executor.startFfmpegPipe(
            inputExt = spec.ext,
            bitrateKbps = targetKbps,
            durationMs = durationMs,
            cancelToken = cancelToken
        ) ?: throw IOException("FFmpeg progressive pipe unavailable")

        activeDownload?.attachProcess(ffmpegPipe.process)

        val networkErrorRef = AtomicReference<Throwable?>(null)
        val latestFetchProgress = AtomicReference<HttpRangeStreamFetcher.FetchProgress?>(null)
        var ffmpegInputBytes = 0L

        val feederThread = Thread({
            try {
                ffmpegPipe.inputStream.use { pipeIn ->
                    fetcher.streamToSink(
                        spec = httpSpec,
                        cancelToken = cancelToken,
                        onProgress = { p ->
                            latestFetchProgress.set(p)
                            registrySession?.let { s ->
                                GrowingDownloadRegistry.updateNetworkMetrics(
                                    trackId = s.trackId,
                                    networkBytesDownloaded = p.networkBytesDownloaded,
                                    totalRemoteBytes = p.totalRemoteBytes,
                                    throughputBps = p.throughputBps,
                                    lastNetworkTimestampMs = p.lastNetworkDataTimestampMs,
                                    retryCount = p.retryCount,
                                    lastRetryReason = p.lastRetryReason,
                                    formatLabel = formatLabel
                                )
                            }
                        },
                        onConnected = {
                            registrySession?.let { GrowingDownloadRegistry.markFirstConnectionEstablished(it.trackId) }
                        },
                        onFirstBytes = {
                            registrySession?.let { GrowingDownloadRegistry.markFirstAudioBytesReceived(it.trackId) }
                        },
                        onHttpAuthRefresh = onHttpAuthRefresh
                    ) { buf, off, len ->
                        pipeIn.write(buf, off, len)
                        pipeIn.flush()
                        ffmpegInputBytes += len
                    }
                }
            } catch (t: Throwable) {
                if (!cancelToken.get()) {
                    networkErrorRef.set(t)
                }
                runCatching { ffmpegPipe.process.destroyForcibly() }
            }
        }, "Spoopify-HttpToFfmpegPipe").apply {
            isDaemon = true
            start()
        }

        var lastEmitMs = 0L
        try {
            FileOutputStream(outputFile).use { fos ->
                ffmpegPipe.outputStream.use { pipeOut ->
                    val outBuf = ByteArray(4096)
                    var n: Int
                    while (pipeOut.read(outBuf).also { n = it } != -1) {
                        if (cancelToken.get()) break
                        if (n <= 0) continue
                        fos.write(outBuf, 0, n)
                        fos.flush()
                        bytesWritten += n
                        registrySession?.let { s ->
                            GrowingDownloadRegistry.updateFfmpegMetrics(
                                trackId = s.trackId,
                                ffmpegInputBytes = ffmpegInputBytes,
                                ffmpegOutputBytes = bytesWritten,
                                bytesWrittenToSource = bytesWritten
                            )
                        } ?: Unit
                        checkReadyToPlay()
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 180L) {
                            lastEmitMs = now
                            val netSnap = latestFetchProgress.get()
                            val prog = computeProgress(
                                networkBytes = netSnap?.networkBytesDownloaded ?: ffmpegInputBytes,
                                remoteTotal = netSnap?.totalRemoteBytes ?: spec.contentLength,
                                currentWritten = bytesWritten
                            )
                            val msg = if (readySignaled.get()) {
                                "Playing..."
                            } else {
                                "Buffering..."
                            }
                            progressCallback?.invoke(
                                if (readySignaled.get()) PipelineState.STREAMING else PipelineState.PREPARING_AUDIO,
                                msg,
                                prog,
                                bytesWritten
                            )
                        }
                    }
                }
            }
        } finally {
            if (cancelToken.get()) {
                runCatching { ffmpegPipe.process.destroyForcibly() }
            }
            runCatching { feederThread.join(2_000L) }
        }

        val exitCode = runCatching { ffmpegPipe.process.waitFor() }.getOrDefault(-1)
        if (cancelToken.get()) {
            throw InterruptedException("Download cancelled")
        }
        networkErrorRef.get()?.let { throw it }
        if (exitCode != 0 || !outputFile.exists() || outputFile.length() < 1024L) {
            val detail = ffmpegPipe.errorSummaryProvider().ifBlank { "FFmpeg pipe exited with code $exitCode" }
            throw IOException(detail)
        }
        if (!readySignaled.get() && outputFile.length() >= GrowingFileInputStream.MIN_READY_BYTES) {
            readySignaled.set(true)
            registrySession?.let { GrowingDownloadRegistry.markFirstValidMp3FrameWritten(it.trackId) }
            onReadyToPlay?.invoke()
        }
    }

    /**
     * Resolves a playable HTTP audio spec with low-latency cache -> direct HTTP InnerTube -> yt-dlp fallback.
     * Returns `(spec, resolutionSourceLabel)` or `null` if extraction could not produce a direct chunkable URL.
     */
    private fun resolveFastStreamSpec(
        initialTarget: String,
        isSearchQuery: Boolean,
        lowData: Boolean,
        knownDurationMs: Long,
        cancelToken: AtomicBoolean
    ): Pair<ExtractedStreamSpec, String>? {
        if (cancelToken.get()) return null

        // 1. Direct HTTP audio files need zero resolution
        if (isLikelyDirectAudioFile(initialTarget)) {
            val cleanExt = initialTarget.lowercase().substringBefore('?').substringBefore('#').substringAfterLast('.', "mp3")
            return ExtractedStreamSpec(
                url = initialTarget,
                headers = mapOf("User-Agent" to BROWSER_USER_AGENT),
                ext = cleanExt,
                protocol = "https",
                bitrateKbps = effectiveStreamBitrateKbps(),
                durationMs = knownDurationMs
            ) to "Direct Audio URL"
        }

        // 2. Expiration-aware cached stream spec (0ms startup!)
        streamSpecCache.getIfValid(initialTarget, lowData)?.let { (cached, label) ->
            return cached to "Cached ($label)"
        }

        // 3. Convert plain/Spotify search queries to concrete YouTube URL via fast InnerTube HTTP (~400ms vs 15s Python ytsearch)
        var effectiveTarget = initialTarget
        if (isSearchQuery && useFastHttpSearch) {
            val resolvedWatchUrl = kotlinx.coroutines.runBlocking {
                runCatching { fastSearch.searchText(initialTarget.removePrefix("ytsearch1:"), limit = 3, isLowDataMode = lowData) }
                    .getOrNull()
                    ?.firstOrNull { it.isPlayable }
                    ?.let { it.sourcePageUrl?.takeIf { u -> u.isNotBlank() } ?: it.streamUrl }
            }
            if (!resolvedWatchUrl.isNullOrBlank()) {
                effectiveTarget = resolvedWatchUrl
                streamSpecCache.getIfValid(effectiveTarget, lowData)?.let { (cached, label) ->
                    streamSpecCache.put(initialTarget, lowData, cached, label)
                    return cached to "Cached ($label)"
                }
            }
        }

        if (cancelToken.get()) return null

        // 4. Direct YouTube InnerTube `/youtubei/v1/player` audio resolution (~250-500ms, skips Python + QuickJS)
        if (fastAudioResolver != null) {
            val directSpec = fastAudioResolver.resolveDirectAudio(effectiveTarget, lowData, cancelToken)
            if (directSpec != null) {
                streamSpecCache.put(initialTarget, lowData, directSpec, "InnerTube Direct")
                if (effectiveTarget != initialTarget) {
                    streamSpecCache.put(effectiveTarget, lowData, directSpec, "InnerTube Direct")
                }
                return directSpec to "InnerTube Direct"
            }
        }

        if (cancelToken.get()) return null

        // 5. Fallback to yt-dlp metadata/URL extraction (ciphered streams, SoundCloud, non-YouTube)
        val ytdlpSpec = executor.extractStreamSpec(effectiveTarget, lowData, cancelToken)
        if (ytdlpSpec != null) {
            streamSpecCache.put(initialTarget, lowData, ytdlpSpec, "yt-dlp Extract")
            if (effectiveTarget != initialTarget) {
                streamSpecCache.put(effectiveTarget, lowData, ytdlpSpec, "yt-dlp Extract")
            }
            return ytdlpSpec to "yt-dlp Extract"
        }

        return null
    }

    // ------------------------------------------------------------------------
    // Stream While Downloading (Fast HTTP Resolution -> Chunked HTTP -> FFmpeg -> Growing File)
    // ------------------------------------------------------------------------
    suspend fun streamAndDownload(
        urlOrQuery: String,
        outputFile: File,
        cancelToken: AtomicBoolean = AtomicBoolean(false),
        knownTitle: String? = null,
        knownArtist: String? = null,
        knownDurationMs: Long = 0L,
        progressCallback: ((PipelineState, String, Float) -> Unit)? = null,
        onReadyToPlay: (() -> Unit)? = null,
        onComplete: ((DownloadResult) -> Unit)? = null,
        onError: ((Throwable) -> Unit)? = null
    ): ActiveDownload? {
        val cleanUrl = urlOrQuery.trim().replace("\"", "").replace("'", "")
        val isSearch = !cleanUrl.lowercase().startsWith("http://") && !cleanUrl.lowercase().startsWith("https://")
        var target = if (isSearch) "ytsearch1:$cleanUrl" else cleanUrl
        var title = knownTitle?.takeIf { it.isNotBlank() } ?: if (isSearch) cleanUrl else "Imported Track"
        var artist = knownArtist?.takeIf { it.isNotBlank() } ?: "Online Audio"
        val durationMs = knownDurationMs.coerceAtLeast(0L)

        val needsSpotifyMeta = cleanUrl.contains("spotify.com", ignoreCase = true) &&
            (knownTitle.isNullOrBlank() || knownArtist.isNullOrBlank() || knownArtist.equals("Spotify", ignoreCase = true))
        if (cleanUrl.contains("spotify.com", ignoreCase = true)) {
            if (needsSpotifyMeta) {
                progressCallback?.invoke(PipelineState.RESOLVING_METADATA, "Loading...", 0.1f)
                val meta = resolveSpotifyMetadata(cleanUrl)
                if (meta != null && meta.title.isNotBlank()) {
                    title = meta.title
                    artist = meta.artist
                    val query = if (!meta.artist.equals("Spotify", ignoreCase = true) && meta.artist.isNotBlank()) {
                        "${meta.artist} - ${meta.title} Official Audio"
                    } else {
                        "${meta.title} Official Audio"
                    }
                    target = "ytsearch1:$query"
                }
            } else {
                val query = if (!artist.equals("Spotify", ignoreCase = true) && artist.isNotBlank()) {
                    "$artist - $title Official Audio"
                } else {
                    "$title Official Audio"
                }
                target = "ytsearch1:$query"
            }
        }

        if (cancelToken.get()) {
            return null
        }

        if (outputFile.exists()) {
            outputFile.delete()
        }
        outputFile.parentFile?.mkdirs()

        val fallbackKnownTitle = knownTitle?.takeIf { it.isNotBlank() }
        val fallbackKnownArtist = knownArtist?.takeIf { it.isNotBlank() }
        val registrySession = GrowingDownloadRegistry.getSessionForPath(outputFile.absolutePath)

        val activeDl = ActiveDownload(
            processes = emptyList(),
            processIds = emptyList(),
            cancelled = cancelToken,
            onCancelProcessId = { pid -> executor.cancelProcessById(pid) }
        )

        val finalTitle = title
        val finalArtist = artist

        // Pre-warm FFmpeg initialization in background concurrently while stream URL resolves
        Thread({
            runCatching { kotlinx.coroutines.runBlocking { executor.ensureFfmpegReady() } }
        }, "Spoopify-FfmpegWarmup").apply {
            isDaemon = true
            start()
        }

        Thread({
            var readySignaled = false
            val readyWrapper: () -> Unit = {
                if (!readySignaled) {
                    readySignaled = true
                    onReadyToPlay?.invoke()
                }
            }

            try {
                // Stage 1: Fast URL resolution (Cache / Direct / InnerTube HTTP -> yt-dlp fallback)
                val lowData = isLowDataMode()
                registrySession?.let { GrowingDownloadRegistry.markResolutionStarted(it.trackId) }
                progressCallback?.invoke(PipelineState.PREPARING_AUDIO, "Loading...", 0.12f)

                var resolved = resolveFastStreamSpec(
                    initialTarget = target,
                    isSearchQuery = isSearch || target.startsWith("ytsearch"),
                    lowData = lowData,
                    knownDurationMs = durationMs,
                    cancelToken = cancelToken
                )
                val eagerUpgradeLock = Any()
                var eagerUpgradeFuture: CompletableFuture<ExtractedStreamSpec?>? = null
                fun getOrStartEagerUpgrade(): CompletableFuture<ExtractedStreamSpec?>? {
                    if (isLikelyDirectAudioFile(target)) return null
                    synchronized(eagerUpgradeLock) {
                        if (eagerUpgradeFuture == null) {
                            eagerUpgradeFuture = launchEagerYtdlpExtract(target, lowData, cancelToken, registrySession)
                        }
                        return eagerUpgradeFuture
                    }
                }

                val firstResolved = resolved
                if (firstResolved != null) {
                    registrySession?.let { s ->
                        GrowingDownloadRegistry.markResolutionCompleted(s.trackId, firstResolved.second)
                        GrowingDownloadRegistry.attachStreamSpec(s.trackId, firstResolved.first, httpClient)
                        s.onSpecAuthRefresh = { seekCancel ->
                            if (seekCancel.get() || cancelToken.get()) null
                            else resolveContinuationSpec(
                                target = target,
                                lowData = lowData,
                                eagerFuture = getOrStartEagerUpgrade(),
                                cancelToken = cancelToken,
                                session = s
                            )
                        }
                    }
                    // YouTube IOS adaptive URLs get 403 around ~600 KB (~20%): pre-resolve deciphered full stream immediately!
                    if (isIosInnerTubeSpec(firstResolved.first)) {
                        getOrStartEagerUpgrade()
                    }
                }

                var refreshedOnce = false
                var fallbackYtDlpTried = false
                while (resolved != null && !cancelToken.get()) {
                    val (spec, sourceLabel) = resolved
                    registrySession?.let { GrowingDownloadRegistry.attachStreamSpec(it.trackId, spec, httpClient) }
                    val writeIntoSibling = readySignaled
                    val destForAttempt = if (writeIntoSibling) {
                        File(outputFile.parentFile, "${outputFile.nameWithoutExtension}_up.mp3")
                    } else {
                        outputFile
                    }
                    try {
                        progressCallback?.invoke(PipelineState.PREPARING_AUDIO, "Loading...", 0.14f)
                        downloadSpecToMp3File(
                            spec = spec,
                            outputFile = destForAttempt,
                            cancelToken = cancelToken,
                            durationMs = durationMs.coerceAtLeast(spec.durationMs),
                            registrySession = if (writeIntoSibling) null else registrySession,
                            activeDownload = activeDl,
                            onReadyToPlay = if (writeIntoSibling) null else readyWrapper,
                            onHttpAuthRefresh = { _, currentHttp ->
                                val fresh = resolveContinuationSpec(
                                    target = target,
                                    lowData = lowData,
                                    eagerFuture = getOrStartEagerUpgrade(),
                                    cancelToken = cancelToken,
                                    session = registrySession
                                )
                                if (fresh != null && isByteCompatibleStream(currentHttp.url, currentHttp.contentLength, fresh)) {
                                    HttpRangeStreamFetcher.StreamHttpSpec(
                                        url = fresh.url,
                                        headers = fresh.headers,
                                        contentLength = fresh.contentLength
                                    )
                                } else {
                                    null
                                }
                            },
                            progressCallback = { state, msg, pct, _ ->
                                progressCallback?.invoke(state, msg, pct)
                            }
                        )
                        if (writeIntoSibling) {
                            destForAttempt.copyTo(outputFile, overwrite = true)
                            runCatching { destForAttempt.delete() }
                        }
                        val finalLen = if (outputFile.exists()) outputFile.length() else 0L
                        onMediaBytes(finalLen)
                        onComplete?.invoke(
                            DownloadResult(
                                audioFile = outputFile,
                                title = finalTitle,
                                artist = finalArtist,
                                durationMs = durationMs.coerceAtLeast(spec.durationMs),
                                sourceUrl = cleanUrl,
                                replacedByFallback = writeIntoSibling
                            )
                        )
                        return@Thread
                    } catch (err: Throwable) {
                        if (writeIntoSibling) {
                            runCatching { destForAttempt.delete() }
                        }
                        if (cancelToken.get()) {
                            runCatching { outputFile.delete() }
                            return@Thread
                        }
                        streamSpecCache.invalidateTarget(target)
                        val isAuthExpired = err is HttpRangeStreamFetcher.HttpStatusException &&
                            (err.statusCode == 403 || err.statusCode == 401)
                        if (isAuthExpired && !isLikelyDirectAudioFile(target)) {
                            if ((sourceLabel.startsWith("Cached") || sourceLabel.startsWith("InnerTube")) && !fallbackYtDlpTried) {
                                fallbackYtDlpTried = true
                                val ytdlpFallback = resolveContinuationSpec(
                                    target = target,
                                    lowData = lowData,
                                    eagerFuture = getOrStartEagerUpgrade(),
                                    cancelToken = cancelToken,
                                    session = registrySession
                                )
                                if (ytdlpFallback != null) {
                                    resolved = ytdlpFallback to "yt-dlp Extract"
                                    streamSpecCache.put(target, lowData, ytdlpFallback, "yt-dlp Extract")
                                    continue
                                }
                            }
                            if (!refreshedOnce) {
                                refreshedOnce = true
                                kotlinx.coroutines.runBlocking { executor.refreshExtractorIfNeeded() }
                                val retried = executor.extractStreamSpec(target, lowData, cancelToken)
                                if (retried != null) {
                                    resolved = retried to "yt-dlp Refresh"
                                    continue
                                }
                            }
                        }
                        break
                    }
                }

                if (cancelToken.get()) {
                    runCatching { outputFile.delete() }
                    return@Thread
                }

                // Ensure runtime & FFmpeg initialized before Stage 2 subprocess fallback
                val readyRes = kotlinx.coroutines.runBlocking { executor.ensureFfmpegReady() }
                if (readyRes.isFailure) {
                    onError?.invoke(readyRes.exceptionOrNull() ?: IllegalStateException("Audio engine unavailable"))
                    return@Thread
                }

                // Stage 2: Legacy/HLS stream pipeline fallback (also supports Test FakeExecutors overriding startStreamPipeline)
                var fallbackToFullDownload = false
                var streamProcs: StreamProcesses? = null
                try {
                    progressCallback?.invoke(PipelineState.PREPARING_AUDIO, "Loading...", 0.15f)
                    streamProcs = executor.startStreamPipeline(target, outputFile, cancelToken, durationMs)
                    activeDl.attachProcess(streamProcs.ytdlpProcess)
                    activeDl.attachProcess(streamProcs.ffmpegProcess)
                } catch (_: Throwable) {
                    fallbackToFullDownload = true
                }

                if (streamProcs != null && !fallbackToFullDownload) {
                    var lastProgressEmitMs = 0L
                    var lastBytes = 0L
                    while (streamProcs.ffmpegProcess.isAlive) {
                        if (cancelToken.get()) {
                            runCatching { streamProcs.ytdlpProcess.destroyForcibly() }
                            runCatching { streamProcs.ffmpegProcess.destroyForcibly() }
                            break
                        }
                        val len = if (outputFile.exists()) outputFile.length() else 0L
                        if (len > lastBytes) {
                            lastBytes = len
                            registrySession?.let { GrowingDownloadRegistry.notifyDataAppended(it.trackId, len) }
                        }
                        val hasValidStart = if (Mp3FrameValidator.hasId3Header(outputFile)) {
                            Mp3FrameValidator.hasValidMp3Start(outputFile, GrowingFileInputStream.MIN_READY_BYTES)
                        } else {
                            len >= GrowingFileInputStream.MIN_READY_BYTES
                        }
                        if (!readySignaled && hasValidStart) {
                            progressCallback?.invoke(PipelineState.STREAMING, "Playing...", 0.25f)
                            readyWrapper()
                        } else if (readySignaled && len > 0L) {
                            val now = System.currentTimeMillis()
                            if (now - lastProgressEmitMs >= 300L) {
                                lastProgressEmitMs = now
                                val estBytes = ((durationMs.coerceAtLeast(30_000L) / 1000.0) * (effectiveStreamBitrateKbps() * 125.0))
                                    .coerceAtLeast(200_000.0)
                                val estPct = (0.18f + 0.78f * (len.toDouble() / estBytes).toFloat()).coerceIn(0.18f, 0.96f)
                                progressCallback?.invoke(
                                    PipelineState.STREAMING,
                                    "Playing...",
                                    estPct
                                )
                            }
                        }
                        Thread.sleep(GrowingFileInputStream.POLL_INTERVAL_MS)
                    }

                    var ffmpegExit = -1
                    var ytdlpExit = -1
                    try {
                        ffmpegExit = streamProcs.ffmpegProcess.waitFor()
                        ytdlpExit = streamProcs.ytdlpProcess.waitFor()
                        streamProcs.pipeThread.join(1000L)
                    } catch (_: InterruptedException) {
                        activeDl.cancel()
                    }

                    if (cancelToken.get()) {
                        runCatching { outputFile.delete() }
                        return@Thread
                    }

                    val finalLen = if (outputFile.exists()) outputFile.length() else 0L
                    registrySession?.let { GrowingDownloadRegistry.notifyDataAppended(it.trackId, finalLen) }
                    val streamCompletedCleanly = ytdlpExit == 0 && ffmpegExit == 0 &&
                        outputFile.exists() && outputFile.canRead() && finalLen >= GrowingFileInputStream.MIN_READY_BYTES

                    if (streamCompletedCleanly) {
                        readyWrapper()
                        onMediaBytes(finalLen)
                        onComplete?.invoke(
                            DownloadResult(
                                audioFile = outputFile,
                                title = finalTitle,
                                artist = finalArtist,
                                durationMs = durationMs,
                                sourceUrl = cleanUrl
                            )
                        )
                        return@Thread
                    }

                    // Stream pipeline failed -> prepare full download fallback
                    runCatching { outputFile.delete() }
                    val errText = streamProcs.errorSummaryProvider().lowercase()
                    if (errText.contains("403") || errText.contains("forbidden") || errText.contains("unable to extract")) {
                        kotlinx.coroutines.runBlocking {
                            executor.refreshExtractorIfNeeded()
                        }
                    }
                    fallbackToFullDownload = true
                }

                if (fallbackToFullDownload && !cancelToken.get()) {
                    progressCallback?.invoke(PipelineState.DOWNLOADING, "Buffering...", 0.4f)
                    val parentDir = outputFile.parentFile ?: throw IOException("Missing output directory")
                    val uuid = outputFile.nameWithoutExtension
                    val res = kotlinx.coroutines.runBlocking {
                        downloadAudio(
                            urlOrQuery = urlOrQuery,
                            outputDir = parentDir,
                            uuid = uuid,
                            cancelToken = cancelToken,
                            processId = "fb_$uuid",
                            knownTitle = fallbackKnownTitle,
                            knownArtist = fallbackKnownArtist,
                            knownDurationMs = durationMs,
                            progressCallback = progressCallback
                        )
                    }
                    if (!cancelToken.get()) {
                        readyWrapper()
                        onComplete?.invoke(res.copy(replacedByFallback = true))
                    }
                }
            } catch (t: Throwable) {
                if (!cancelToken.get()) {
                    runCatching { outputFile.delete() }
                    onError?.invoke(t)
                }
            }
        }, "Spoopify-ProgressiveStream").apply {
            isDaemon = true
            start()
        }

        return activeDl
    }

    companion object {
        const val BROWSER_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Spoopify/1.0"
        const val SEARCH_PRINT_TEMPLATE = "%(title)s###%(uploader)s###%(duration_string)s###%(webpage_url)s"
        private const val SEARCH_CACHE_TTL_MS = 5 * 60 * 1000L
        private const val SPOTIFY_CACHE_TTL_MS = 30 * 60 * 1000L

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        fun isSupportedUrlInput(trimmed: String): Boolean {
            val lower = trimmed.lowercase()
            return lower.contains("://") ||
                lower.contains("soundcloud.com") ||
                lower.contains("youtu") ||
                lower.contains("spotify.com")
        }

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) trimmed else "https://$trimmed"
        }

        fun isLikelyDirectAudioFile(url: String): Boolean {
            val clean = url.lowercase().substringBefore('?').substringBefore('#')
            return clean.endsWith(".mp3") ||
                clean.endsWith(".ogg") ||
                clean.endsWith(".wav") ||
                clean.endsWith(".flac") ||
                clean.endsWith(".m4a") ||
                clean.endsWith(".aac") ||
                clean.endsWith(".opus")
        }

        fun buildSpotifyEmbedUrl(spotifyUrl: String): String {
            if (spotifyUrl.contains("open.spotify.com/track/", ignoreCase = true)) {
                var trackId = spotifyUrl.substring(spotifyUrl.indexOf("/track/", ignoreCase = true) + 7)
                if (trackId.contains("?")) trackId = trackId.substring(0, trackId.indexOf("?"))
                if (trackId.contains("/")) trackId = trackId.substring(0, trackId.indexOf("/"))
                if (trackId.isNotBlank()) {
                    return "https://open.spotify.com/embed/track/$trackId"
                }
            }
            return spotifyUrl
        }

        fun extractJsonString(json: String, key: String): String? {
            val pattern = "\"$key\":\""
            val idx = json.indexOf(pattern)
            if (idx == -1) return null
            val start = idx + pattern.length
            val end = findUnescapedQuote(json, start)
            if (end == -1) return null
            return json.substring(start, end)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\u0026", "&")
                .replace("\\u0027", "'")
        }

        fun parseSpotifyEmbedHtml(html: String): Pair<String?, String?> {
            var artist: String? = null
            var title: String? = null

            val artistMarker = "\"artists\":[{\"name\":\""
            val artistIdx = html.indexOf(artistMarker)
            if (artistIdx != -1) {
                val start = artistIdx + artistMarker.length
                val end = findUnescapedQuote(html, start)
                if (end != -1) {
                    artist = html.substring(start, end)
                        .replace("\\\"", "\"")
                        .replace("\\\\", "\\")
                        .replace("\\u0026", "&")
                        .replace("\\u0027", "'")
                        .trim()
                }
            }

            val titleMarker = "\"entity\":{\"type\":\"track\",\"name\":\""
            val titleIdx = html.indexOf(titleMarker)
            if (titleIdx != -1) {
                val start = titleIdx + titleMarker.length
                val end = findUnescapedQuote(html, start)
                if (end != -1) {
                    title = html.substring(start, end)
                        .replace("\\\"", "\"")
                        .replace("\\\\", "\\")
                        .replace("\\u0026", "&")
                        .replace("\\u0027", "'")
                        .trim()
                }
            }

            return title to artist
        }

        private fun findUnescapedQuote(text: String, start: Int): Int {
            var i = start
            while (i < text.length) {
                val c = text[i]
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') return i
                i++
            }
            return -1
        }

        /**
         * Parses `%(title)s###%(uploader)s###%(duration_string)s###%(webpage_url)s` lines
         * matching YtDlpDownloader.executeSearchQuery() in Spoopify MC.
         */
        fun parseSearchOutput(
            stdout: String,
            target: String,
            sourceEngine: OnlineSearchEngine,
            useCompactArt: Boolean = false
        ): List<OnlineSearchResult> {
            val results = mutableListOf<OnlineSearchResult>()
            for (line in stdout.lines()) {
                if (!line.contains("###")) continue
                val parts = line.split("###")
                if (parts.size < 4) continue
                val title = parts[0].trim()
                if (title.isEmpty()) continue

                val rawArtist = parts[1].trim()
                val artist = if (rawArtist.isNotBlank() && !rawArtist.equals("NA", ignoreCase = true)) {
                    rawArtist
                } else {
                    sourceEngine.displayName
                }
                val rawDur = parts[2].trim()
                val durationMs = if (rawDur.isNotBlank() && !rawDur.equals("NA", ignoreCase = true)) {
                    OnlineMusicSearchService.parseArchiveDurationMs(rawDur)
                } else {
                    0L
                }
                var url = parts[3].trim()
                if (url.isEmpty() || url.equals("NA", ignoreCase = true)) {
                    url = if (target.startsWith("http", ignoreCase = true)) target else ""
                }
                if (url.isEmpty()) continue

                val isTopic = artist.endsWith("- Topic", ignoreCase = true)
                val isVevo = artist.endsWith("VEVO", ignoreCase = true)
                val ytId = extractYouTubeId(url)
                val thumbVariant = if (useCompactArt) "mqdefault.jpg" else "hqdefault.jpg"
                val artworkUrl = ytId?.let { "https://i.ytimg.com/vi/$it/$thumbVariant" }
                val label = when {
                    sourceEngine == OnlineSearchEngine.SOUNDCLOUD && ytId != null -> "SoundCloud • YouTube Fallback"
                    sourceEngine == OnlineSearchEngine.SOUNDCLOUD -> "SoundCloud • Audio"
                    isTopic -> "Spotify • Official Audio"
                    else -> "${sourceEngine.displayName} • Audio"
                }

                results.add(
                    OnlineSearchResult(
                        id = "${sourceEngine.name.lowercase()}_${url.hashCode()}",
                        title = title,
                        artist = artist,
                        album = sourceEngine.displayName,
                        durationMs = durationMs,
                        streamUrl = url,
                        artworkUrl = artworkUrl,
                        sourceEngine = sourceEngine,
                        streamKind = StreamKind.FULL_OPEN_STREAM,
                        matchedSourceLabel = label,
                        sourcePageUrl = url,
                        mimeHint = "audio/mpeg",
                        playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                        externalTrackId = ytId ?: url,
                        channelName = artist,
                        isOfficialUpload = isTopic || isVevo
                    )
                )
            }
            return results
        }

        private fun buildDirectAudioResult(url: String): OnlineSearchResult {
            val title = url.substringAfterLast('/').substringBefore('?').ifBlank { "Direct Audio" }
            return OnlineSearchResult(
                id = "direct_${url.hashCode()}",
                title = title,
                artist = "Direct Audio",
                album = "Online",
                durationMs = 0L,
                streamUrl = url,
                sourceEngine = OnlineSearchEngine.SPOTIFY,
                streamKind = StreamKind.FULL_OPEN_STREAM,
                matchedSourceLabel = "Direct Audio URL",
                sourcePageUrl = url,
                playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                externalTrackId = url
            )
        }

        private fun extractYouTubeId(url: String): String? {
            val vMatch = Regex("""(?:youtube\.com|music\.youtube\.com)/watch\?[^#\s]*\bv=([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE).find(url)
            if (vMatch != null) return vMatch.groupValues[1]
            val shortMatch = Regex("""youtu\.be/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE).find(url)
            return shortMatch?.groupValues?.getOrNull(1)
        }

        private fun parsePercentFromLine(line: String): Float? {
            val pctIdx = line.indexOf('%')
            if (pctIdx <= 0) return null
            val spaceIdx = line.lastIndexOf(' ', pctIdx - 1)
            if (spaceIdx < 0) return null
            val raw = line.substring(spaceIdx + 1, pctIdx).trim().toFloatOrNull() ?: return null
            return (raw / 100f).coerceIn(0f, 1f)
        }

        private fun cleanupPartialFiles(outputDir: File, uuid: String) {
            outputDir.listFiles { _, name -> name.startsWith(uuid) }?.forEach {
                runCatching { it.delete() }
            }
        }

        fun parseExtractedStreamJson(stdout: String): ExtractedStreamSpec? {
            val jsonLine = stdout.lines().firstOrNull { it.trim().startsWith("{") } ?: return null
            return runCatching {
                val root = JsonParser.parseString(jsonLine).asJsonObject
                var url = root.get("url")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                var ext = root.get("ext")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                var codec = root.get("acodec")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                var protocol = root.get("protocol")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                var contentLen = root.get("filesize")?.takeIf { !it.isJsonNull }?.asLong
                    ?: root.get("filesize_approx")?.takeIf { !it.isJsonNull }?.asLong
                    ?: -1L
                var abr = root.get("abr")?.takeIf { !it.isJsonNull }?.asDouble?.toInt() ?: 192
                var headersObj = root.getAsJsonObject("http_headers")

                if (url.isBlank() && root.has("requested_formats") && root.get("requested_formats").isJsonArray) {
                    val req = root.getAsJsonArray("requested_formats")
                    val audioFmt = req.firstOrNull { el ->
                        val o = el.asJsonObject
                        val ac = o.get("acodec")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        ac.isNotBlank() && !ac.equals("none", ignoreCase = true)
                    }?.asJsonObject
                    if (audioFmt != null) {
                        url = audioFmt.get("url")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        if (ext.isBlank()) ext = audioFmt.get("ext")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        if (codec.isBlank()) codec = audioFmt.get("acodec")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        if (protocol.isBlank()) protocol = audioFmt.get("protocol")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        if (contentLen <= 0L) {
                            contentLen = audioFmt.get("filesize")?.takeIf { !it.isJsonNull }?.asLong
                                ?: audioFmt.get("filesize_approx")?.takeIf { !it.isJsonNull }?.asLong
                                ?: -1L
                        }
                        abr = audioFmt.get("abr")?.takeIf { !it.isJsonNull }?.asDouble?.toInt() ?: abr
                        if (headersObj == null) headersObj = audioFmt.getAsJsonObject("http_headers")
                    }
                }

                if (url.isBlank() || !url.startsWith("http", ignoreCase = true)) return@runCatching null
                val protoLower = protocol.lowercase()
                val urlLower = url.lowercase()
                if (protoLower.contains("m3u8") ||
                    protoLower.contains("dash") ||
                    urlLower.contains(".m3u8") ||
                    urlLower.contains("manifest")
                ) {
                    return@runCatching null
                }

                val headers = buildMap<String, String> {
                    headersObj?.entrySet()?.forEach { (k, v) ->
                        if (!v.isJsonNull) put(k, v.asString)
                    }
                }
                val title = root.get("title")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                val artist = (root.get("artist")?.takeIf { !it.isJsonNull }?.asString
                    ?: root.get("uploader")?.takeIf { !it.isJsonNull }?.asString
                    ?: root.get("channel")?.takeIf { !it.isJsonNull }?.asString)
                    ?.takeIf { it.isNotBlank() }
                val durSecs = root.get("duration")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0
                val durMs = (durSecs * 1000.0).toLong().coerceAtLeast(0L)

                ExtractedStreamSpec(
                    url = url,
                    headers = headers,
                    ext = ext,
                    codec = codec,
                    protocol = protocol.ifBlank { "https" },
                    contentLength = contentLen.takeIf { it > 0L } ?: -1L,
                    bitrateKbps = abr.coerceIn(8, 320),
                    title = title,
                    artist = artist,
                    durationMs = durMs
                )
            }.getOrNull()
        }

        private val ITAG_PARAM_REGEX = Regex("""[?&]itag=(\d+)""")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
    }
}

