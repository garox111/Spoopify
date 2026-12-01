package com.spoopify.music.audio

import com.spoopify.music.importer.HttpRangeStreamFetcher
import com.spoopify.music.importer.YtDlpDownloader
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.LinkedHashMap
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.withLock

/**
 * Thrown when the origin ignores `Range` and responds with `200 OK` at a non-zero offset,
 * allowing callers to avoid duplicate full-file downloads and fall back to the active linear stream.
 */
class RangeNotSupportedException(message: String) : IOException(message)

/**
 * Bounded LRU chunk cache + on-demand HTTP Range fetcher shared by seek-playback DataSources
 * for an active streaming session.
 *
 * Key guarantees:
 * - Pinned container/MP3 header prefix (`offset == 0`) survives seek scrubs so container seek tables
 *   (WebM Cues, M4A moov, MP3 ID3/Xing/VBRI) do not need re-downloading on repeated seeks.
 * - Verifies `206 Partial Content` and `Content-Range`; disables Range mode on `200 OK` without
 *   draining redundant full bodies.
 * - Cancels in-flight OkHttp calls immediately when superseded or closed.
 * - For direct MP3 streams, optionally shares validated frame-synced chunks and seeds headers
 *   from local progressive output to avoid duplicate network fetches.
 */
class SessionHttpRangeCache(
    val trackId: String,
    @Volatile var streamSpec: YtDlpDownloader.ExtractedStreamSpec,
    httpClient: OkHttpClient,
    private val chunkSizeBytes: Long = DEFAULT_SEEK_CHUNK_BYTES,
    private val maxCachedBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    private val supportsRangeFlag: AtomicBoolean = AtomicBoolean(true),
    private val localSeedFile: File? = null,
    fetcherReadTimeoutSeconds: Int = DEFAULT_SEEK_READ_TIMEOUT_SECONDS,
    fetcherMaxRetries: Int = DEFAULT_SEEK_MAX_RETRIES,
    private val onSpecAuthRefresh: ((AtomicBoolean) -> YtDlpDownloader.ExtractedStreamSpec?)? = null
) {
    private val fetcher = HttpRangeStreamFetcher(
        httpClient = httpClient,
        chunkSizeBytes = chunkSizeBytes,
        readTimeoutSeconds = fetcherReadTimeoutSeconds,
        maxRetriesPerChunk = fetcherMaxRetries,
        firstChunkSizeBytes = INITIAL_PROBE_BYTES
    )

    private data class CachedBlock(
        val startOffset: Long,
        val bytes: ByteArray,
        val pinned: Boolean = false
    ) {
        val endExclusive: Long get() = startOffset + bytes.size
    }

    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val blocks = LinkedHashMap<Long, CachedBlock>(32, 0.75f, true)
    private var totalCachedBytes: Long = 0L

    @Volatile
    var knownTotalBytes: Long = streamSpec.contentLength.takeIf { it > 0L } ?: -1L
        private set

    @Volatile
    var parsedMp3SeekInfo: Mp3SeekMapper.ParsedMp3SeekInfo? = null
        private set

    private val requestGeneration = AtomicLong(0L)
    private val activeCancelTokens = ConcurrentHashMap.newKeySet<AtomicBoolean>()
    private val activePrefetchTokens = ConcurrentHashMap.newKeySet<AtomicBoolean>()
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val activeCallsByToken = ConcurrentHashMap<AtomicBoolean, Call>()
    private val inFlightPrefetches = ConcurrentHashMap<Long, CompletableFuture<CachedBlock?>>()
    private val specRefreshLock = Any()

    private fun refreshSpecIfExpired(failedUrl: String, cancelToken: AtomicBoolean): Boolean {
        val refresher = onSpecAuthRefresh ?: return false
        synchronized(specRefreshLock) {
            if (streamSpec.url != failedUrl) {
                // Already refreshed by another thread
                return true
            }
            if (cancelToken.get() || Thread.currentThread().isInterrupted) return false
            val fresh = runCatching { refresher.invoke(cancelToken) }.getOrNull() ?: return false
            if (fresh.url.isBlank() || fresh.url == failedUrl) return false
            val oldLen = streamSpec.contentLength
            streamSpec = fresh
            if (fresh.contentLength > 0L) {
                knownTotalBytes = fresh.contentLength
            }
            if (oldLen > 0L && fresh.contentLength > 0L && oldLen != fresh.contentLength) {
                lock.withLock {
                    blocks.clear()
                    totalCachedBytes = 0L
                }
            }
            supportsRangeFlag.set(true)
            return true
        }
    }

    val supportsRange: Boolean
        get() = supportsRangeFlag.get()

    fun currentGeneration(): Long = requestGeneration.get()

    /** Cancels only background read-ahead prefetches without invalidating active DataSource generations. */
    fun abortPrefetches() {
        activePrefetchTokens.forEach { cancelRequestsForToken(it) }
        activePrefetchTokens.clear()
        inFlightPrefetches.values.forEach { fut -> fut.complete(null) }
        inFlightPrefetches.clear()
    }

    fun cancelActiveRequests() {
        requestGeneration.incrementAndGet()
        activeCancelTokens.forEach { it.set(true) }
        activePrefetchTokens.forEach { it.set(true) }
        activePrefetchTokens.clear()
        activeCalls.forEach { call -> runCatching { call.cancel() } }
        activeCalls.clear()
        activeCallsByToken.clear()
        inFlightPrefetches.values.forEach { fut -> fut.complete(null) }
        inFlightPrefetches.clear()
    }

    fun cancelRequestsForToken(token: AtomicBoolean) {
        token.set(true)
        activeCallsByToken.remove(token)?.let { call ->
            activeCalls.remove(call)
            runCatching { call.cancel() }
        }
    }

    private fun fetchRangeWindowTracked(
        spec: HttpRangeStreamFetcher.StreamHttpSpec,
        startOffset: Long,
        requestedLength: Long,
        cancelToken: AtomicBoolean,
        allowPrefixReadOn200AtZero: Boolean
    ): HttpRangeStreamFetcher.RangeWindowResult {
        if (cancelToken.get() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Range fetch cancelled")
        }
        activeCancelTokens.add(cancelToken)
        var trackedCall: Call? = null
        try {
            val activeSpec = if (streamSpec.url != spec.url) {
                HttpRangeStreamFetcher.StreamHttpSpec(
                    url = streamSpec.url,
                    headers = streamSpec.headers,
                    contentLength = knownTotalBytes
                )
            } else {
                spec
            }
            return try {
                fetcher.fetchRangeWindow(
                    spec = activeSpec,
                    startOffset = startOffset,
                    requestedLength = requestedLength,
                    cancelToken = cancelToken,
                    allowPrefixReadOn200AtZero = allowPrefixReadOn200AtZero,
                    onActiveCall = { call ->
                        trackedCall?.let { prev ->
                            if (prev !== call) {
                                activeCalls.remove(prev)
                                activeCallsByToken.remove(cancelToken, prev)
                            }
                        }
                        trackedCall = call
                        if (call != null) {
                            activeCalls.add(call)
                            activeCallsByToken[cancelToken] = call
                            if (cancelToken.get()) {
                                runCatching { call.cancel() }
                            }
                        }
                    }
                )
            } catch (authErr: HttpRangeStreamFetcher.HttpStatusException) {
                if ((authErr.statusCode == 403 || authErr.statusCode == 401) &&
                    refreshSpecIfExpired(activeSpec.url, cancelToken)
                ) {
                    val refreshed = HttpRangeStreamFetcher.StreamHttpSpec(
                        url = streamSpec.url,
                        headers = streamSpec.headers,
                        contentLength = knownTotalBytes
                    )
                    fetcher.fetchRangeWindow(
                        spec = refreshed,
                        startOffset = startOffset,
                        requestedLength = requestedLength,
                        cancelToken = cancelToken,
                        allowPrefixReadOn200AtZero = allowPrefixReadOn200AtZero,
                        onActiveCall = { call ->
                            trackedCall = call
                            if (call != null) {
                                activeCalls.add(call)
                                activeCallsByToken[cancelToken] = call
                                if (cancelToken.get()) runCatching { call.cancel() }
                            }
                        }
                    )
                } else {
                    throw authErr
                }
            }
        } finally {
            trackedCall?.let { prev ->
                activeCalls.remove(prev)
                activeCallsByToken.remove(cancelToken, prev)
            }
            activeCancelTokens.remove(cancelToken)
        }
    }

    private fun isDirectMp3Stream(): Boolean {
        val extLower = streamSpec.ext.trim().lowercase()
        return extLower == "mp3" || streamSpec.codec.equals("mp3", ignoreCase = true)
    }

    fun clear() {
        cancelActiveRequests()
        lock.withLock {
            blocks.clear()
            totalCachedBytes = 0L
        }
    }

    fun seedFromLocalFileIfReady() {
        val file = localSeedFile ?: return
        if (!file.exists() || !file.canRead()) return
        val len = minOf(file.length(), INITIAL_PROBE_BYTES)
        if (len < 1024L) return
        val alreadyPinned = lock.withLock { blocks[0L]?.bytes?.size ?: 0 }
        if (alreadyPinned >= len) return
        val data = runCatching {
            val arr = ByteArray(len.toInt())
            RandomAccessFile(file, "r").use { raf ->
                var got = 0
                while (got < arr.size) {
                    val r = raf.read(arr, got, arr.size - got)
                    if (r <= 0) break
                    got += r
                }
                if (got == arr.size) arr else arr.copyOf(got)
            }
        }.getOrNull() ?: return
        if (data.isNotEmpty()) {
            putBlock(0L, data, pinned = true)
        }
    }

    /**
     * Pre-flights Range support, ensures container/MP3 header bytes at `[0..64KB)` are cached,
     * and for direct MP3 verifies Xing/VBRI/CBR byte offset mapping and MPEG frame boundaries
     * around [requestedMs] before ExoPlayer switches DataSource.
     *
     * Returns false if the server does not support HTTP Range requests (`200 OK`), true when ready.
     */
    @Throws(IOException::class)
    fun prepareForSeek(
        requestedMs: Long,
        durationMs: Long,
        cancelToken: AtomicBoolean
    ): Boolean {
        if (!supportsRangeFlag.get()) return false
        if (cancelToken.get()) throw CancellationException("Seek cancelled")

        // Ensure head chunk exists cleanly in cache (prefer local seed for direct MP3, else HTTP Range)
        val isDirectMp3 = isDirectMp3Stream()
        if (isDirectMp3) {
            seedFromLocalFileIfReady()
        }

        val httpSpec = HttpRangeStreamFetcher.StreamHttpSpec(
            url = streamSpec.url,
            headers = streamSpec.headers,
            contentLength = knownTotalBytes
        )

        // For non-MP3 containers (WebM Cues / M4A moov), fetch prefix up to 128 KB and run target probe concurrently when total size is known.
        val headProbeBytes = if (isDirectMp3) INITIAL_PROBE_BYTES else minOf(chunkSizeBytes, 131_072L)
        val needHead = getCachedSpan(0L) == null || knownTotalBytes <= 0L

        if (isDirectMp3) {
            if (needHead) {
                val headRes = fetchRangeWindowTracked(
                    spec = httpSpec,
                    startOffset = 0L,
                    requestedLength = headProbeBytes,
                    cancelToken = cancelToken,
                    allowPrefixReadOn200AtZero = false
                )
                when (headRes) {
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok -> {
                        supportsRangeFlag.set(false)
                        if (headRes.discoveredTotalBytes > 0L) knownTotalBytes = headRes.discoveredTotalBytes
                        return false
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof -> {
                        if (headRes.totalRemoteBytes > 0L) knownTotalBytes = headRes.totalRemoteBytes
                        return false
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeData -> {
                        if (headRes.totalRemoteBytes > 0L) knownTotalBytes = headRes.totalRemoteBytes
                        putBlock(headRes.startOffset, headRes.bytes, pinned = true)
                    }
                }
            }

            if (cancelToken.get()) throw CancellationException("Seek cancelled")

            val totalLen = knownTotalBytes
            val headBytes = getCachedSpan(0L)?.bytes ?: ByteArray(0)
            val seekInfo = Mp3SeekMapper.parseHeader(
                headerBytes = headBytes,
                knownTotalBytes = totalLen,
                fallbackDurationMs = maxOf(durationMs, streamSpec.durationMs),
                fallbackBitrateKbps = streamSpec.bitrateKbps
            )
            parsedMp3SeekInfo = seekInfo
            val effDur = maxOf(durationMs, seekInfo.durationMs)
            val rawTargetOffset = Mp3SeekMapper.mapTimeMsToByteOffset(
                seekInfo = seekInfo,
                targetMs = requestedMs,
                knownTotalBytes = totalLen,
                knownDurationMs = effDur
            )
            val audioStart = maxOf(seekInfo.id3SizeBytes, seekInfo.firstFrameOffset)
            // Back up at least 4 KB before targetOffset and align to 64 KB grid when past header
            val safeTargetStart = maxOf(audioStart, rawTargetOffset - 4_096L)
            val fetchStart = alignFetchStart(safeTargetStart)
            val alignedWindowLen = chunkSizeBytes

            if (getCachedSpan(safeTargetStart) == null) {
                val targetRes = fetchRangeWindowTracked(
                    spec = HttpRangeStreamFetcher.StreamHttpSpec(
                        url = streamSpec.url,
                        headers = streamSpec.headers,
                        contentLength = totalLen
                    ),
                    startOffset = fetchStart,
                    requestedLength = alignedWindowLen,
                    cancelToken = cancelToken,
                    allowPrefixReadOn200AtZero = false
                )
                when (targetRes) {
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok -> {
                        supportsRangeFlag.set(false)
                        return false
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof -> {
                        if (targetRes.totalRemoteBytes > 0L) knownTotalBytes = targetRes.totalRemoteBytes
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeData -> {
                        if (targetRes.totalRemoteBytes > 0L) knownTotalBytes = targetRes.totalRemoteBytes
                        val buf = targetRes.bytes
                        val validSync = Mp3SeekMapper.findValidFrameSyncOffset(buf)
                        if (validSync >= 0 || buf.isNotEmpty()) {
                            putBlock(targetRes.startOffset, buf, pinned = false)
                        }
                        if (requestedMs > 0L && targetRes.startOffset > 0L) {
                            schedulePrefetchNextBlock(targetRes.startOffset + buf.size, currentGeneration())
                        }
                    }
                }
            } else if (requestedMs > 0L) {
                getCachedSpan(safeTargetStart)?.let { cached ->
                    if (cached.startOffset > 0L) {
                        schedulePrefetchNextBlock(cached.endExclusive, currentGeneration())
                    }
                }
            }
        } else {
            // Non-MP3 container: if knownTotalBytes is already set, probe head and target in parallel to halve cold seek RTT!
            val totalBefore = knownTotalBytes
            val approxOffset = if (totalBefore > INITIAL_PROBE_BYTES && effProbeMidpoint(requestedMs, durationMs, totalBefore) > INITIAL_PROBE_BYTES) {
                alignFetchStart(effProbeMidpoint(requestedMs, durationMs, totalBefore))
            } else {
                -1L
            }
            val needTarget = approxOffset > INITIAL_PROBE_BYTES && getCachedSpan(approxOffset) == null

            if (needHead && needTarget) {
                val headFuture = CompletableFuture.supplyAsync({
                    fetchRangeWindowTracked(
                        spec = httpSpec,
                        startOffset = 0L,
                        requestedLength = headProbeBytes,
                        cancelToken = cancelToken,
                        allowPrefixReadOn200AtZero = false
                    )
                }, rangePrefetchExecutor)

                val targetRes = fetchRangeWindowTracked(
                    spec = httpSpec,
                    startOffset = approxOffset,
                    requestedLength = chunkSizeBytes,
                    cancelToken = cancelToken,
                    allowPrefixReadOn200AtZero = false
                )
                val headRes = try {
                    headFuture.get()
                } catch (ce: java.util.concurrent.ExecutionException) {
                    throw (ce.cause ?: ce)
                }

                when (headRes) {
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok -> {
                        supportsRangeFlag.set(false)
                        if (headRes.discoveredTotalBytes > 0L) knownTotalBytes = headRes.discoveredTotalBytes
                        return false
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof -> {
                        if (headRes.totalRemoteBytes > 0L) knownTotalBytes = headRes.totalRemoteBytes
                        return false
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeData -> {
                        if (headRes.totalRemoteBytes > 0L) knownTotalBytes = headRes.totalRemoteBytes
                        putBlock(headRes.startOffset, headRes.bytes, pinned = true)
                    }
                }
                when (targetRes) {
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok -> {
                        supportsRangeFlag.set(false)
                        return false
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof -> {
                        if (targetRes.totalRemoteBytes > 0L) knownTotalBytes = targetRes.totalRemoteBytes
                    }
                    is HttpRangeStreamFetcher.RangeWindowResult.RangeData -> {
                        if (targetRes.totalRemoteBytes > 0L) knownTotalBytes = targetRes.totalRemoteBytes
                        putBlock(targetRes.startOffset, targetRes.bytes, pinned = false)
                        if (requestedMs > 0L) {
                            schedulePrefetchNextBlock(targetRes.startOffset + targetRes.bytes.size, currentGeneration())
                        }
                    }
                }
            } else {
                if (needHead) {
                    val headRes = fetchRangeWindowTracked(
                        spec = httpSpec,
                        startOffset = 0L,
                        requestedLength = headProbeBytes,
                        cancelToken = cancelToken,
                        allowPrefixReadOn200AtZero = false
                    )
                    when (headRes) {
                        is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok -> {
                            supportsRangeFlag.set(false)
                            if (headRes.discoveredTotalBytes > 0L) knownTotalBytes = headRes.discoveredTotalBytes
                            return false
                        }
                        is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof -> {
                            if (headRes.totalRemoteBytes > 0L) knownTotalBytes = headRes.totalRemoteBytes
                            return false
                        }
                        is HttpRangeStreamFetcher.RangeWindowResult.RangeData -> {
                            if (headRes.totalRemoteBytes > 0L) knownTotalBytes = headRes.totalRemoteBytes
                            putBlock(headRes.startOffset, headRes.bytes, pinned = true)
                        }
                    }
                }
                if (cancelToken.get()) throw CancellationException("Seek cancelled")
                val totalLen = knownTotalBytes
                if (totalLen > INITIAL_PROBE_BYTES && effProbeMidpoint(requestedMs, durationMs, totalLen) > INITIAL_PROBE_BYTES) {
                    val fallbackApprox = alignFetchStart(effProbeMidpoint(requestedMs, durationMs, totalLen))
                    if (getCachedSpan(fallbackApprox) == null) {
                        val probeRes = fetchRangeWindowTracked(
                            spec = HttpRangeStreamFetcher.StreamHttpSpec(
                                url = streamSpec.url,
                                headers = streamSpec.headers,
                                contentLength = totalLen
                            ),
                            startOffset = fallbackApprox,
                            requestedLength = chunkSizeBytes,
                            cancelToken = cancelToken,
                            allowPrefixReadOn200AtZero = false
                        )
                        when (probeRes) {
                            is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok -> {
                                supportsRangeFlag.set(false)
                                return false
                            }
                            is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof -> {
                                if (probeRes.totalRemoteBytes > 0L) knownTotalBytes = probeRes.totalRemoteBytes
                            }
                            is HttpRangeStreamFetcher.RangeWindowResult.RangeData -> {
                                if (probeRes.totalRemoteBytes > 0L) knownTotalBytes = probeRes.totalRemoteBytes
                                putBlock(probeRes.startOffset, probeRes.bytes, pinned = false)
                                if (requestedMs > 0L) {
                                    schedulePrefetchNextBlock(probeRes.startOffset + probeRes.bytes.size, currentGeneration())
                                }
                            }
                        }
                    }
                }
            }
        }

        return supportsRangeFlag.get()
    }

    /**
     * Reads up to [length] bytes starting at [offset] from LRU cache, fetching the next
     * bounded HTTP Range chunk on miss. Returns -1 only at verified EOF.
     */
    @Throws(IOException::class)
    fun readAt(
        offset: Long,
        outBuffer: ByteArray,
        outOffset: Int,
        length: Int,
        cancelToken: AtomicBoolean
    ): Int {
        if (length == 0) return 0
        if (cancelToken.get() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Range read cancelled")
        }
        val total = knownTotalBytes
        if (total > 0L && offset >= total) return -1

        getCachedSpan(offset)?.let { block ->
            val rel = (offset - block.startOffset).toInt()
            val avail = block.bytes.size - rel
            if (avail > 0) {
                val copyLen = minOf(length, avail)
                System.arraycopy(block.bytes, rel, outBuffer, outOffset, copyLen)
                // Proactively prefetch the next sequential block once reading reaches past 40% of a non-zero seek chunk.
                if (block.startOffset > 0L && rel >= (block.bytes.size * 2) / 5) {
                    schedulePrefetchNextBlock(block.endExclusive, currentGeneration())
                }
                return copyLen
            }
        }

        val alignedStart = alignFetchStart(offset)
        // If background read-ahead is already downloading this aligned block, join it instead of issuing a duplicate request.
        inFlightPrefetches[alignedStart]?.let { inflight ->
            while (!inflight.isDone) {
                if (cancelToken.get() || Thread.currentThread().isInterrupted) {
                    throw CancellationException("Range read cancelled")
                }
                try {
                    inflight.get(25, TimeUnit.MILLISECONDS)
                    break
                } catch (_: TimeoutException) {
                    // Continue waiting cleanly until chunk lands or cancelToken fires
                } catch (_: Exception) {
                    break
                }
            }
            getCachedSpan(offset)?.let { block ->
                val rel = (offset - block.startOffset).toInt()
                val avail = block.bytes.size - rel
                if (avail > 0) {
                    val copyLen = minOf(length, avail)
                    System.arraycopy(block.bytes, rel, outBuffer, outOffset, copyLen)
                    if (block.startOffset > 0L && rel >= (block.bytes.size * 2) / 5) {
                        schedulePrefetchNextBlock(block.endExclusive, currentGeneration())
                    }
                    return copyLen
                }
            }
        }

        // For direct-MP3 passthrough streams, any bytes already written to localSeedFile have identical offsets
        if (isDirectMp3Stream()) {
            val localFile = localSeedFile
            if (localFile != null && localFile.exists() && localFile.canRead()) {
                val localLen = localFile.length()
                if (localLen > offset + 1024L || (total > 0L && localLen >= total && offset < localLen)) {
                    val got = runCatching {
                        RandomAccessFile(localFile, "r").use { raf ->
                            raf.seek(offset)
                            raf.read(outBuffer, outOffset, length)
                        }
                    }.getOrDefault(-1)
                    if (got > 0) return got
                }
            }
        }

        if (!supportsRangeFlag.get() && offset > 0L) {
            throw RangeNotSupportedException("Server does not support HTTP Range requests")
        }

        val alignedStartForMiss = alignFetchStart(offset)
        val fetchLen = if (alignedStartForMiss == 0L) {
            maxOf(INITIAL_PROBE_BYTES, length.toLong()).coerceAtMost(chunkSizeBytes)
        } else {
            maxOf(chunkSizeBytes, length.toLong()).coerceAtMost(524_288L)
        }

        fun fetchAndDeliver(reqStart: Long, reqLen: Long): Int? {
            val res = fetchRangeWindowTracked(
                spec = HttpRangeStreamFetcher.StreamHttpSpec(
                    url = streamSpec.url,
                    headers = streamSpec.headers,
                    contentLength = knownTotalBytes
                ),
                startOffset = reqStart,
                requestedLength = reqLen,
                cancelToken = cancelToken,
                allowPrefixReadOn200AtZero = (reqStart == 0L)
            )
            return when (res) {
                is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok -> {
                    supportsRangeFlag.set(false)
                    throw RangeNotSupportedException("Server returned 200 OK instead of 206 Partial Content")
                }
                is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof -> {
                    if (res.totalRemoteBytes > 0L) knownTotalBytes = res.totalRemoteBytes
                    -1
                }
                is HttpRangeStreamFetcher.RangeWindowResult.RangeData -> {
                    if (res.totalRemoteBytes > 0L) knownTotalBytes = res.totalRemoteBytes
                    if (!res.isPartialResponse && reqStart == 0L) {
                        supportsRangeFlag.set(false)
                    }
                    if (res.bytes.isEmpty()) {
                        val effectiveTotal = knownTotalBytes
                        if (effectiveTotal > 0L && offset < effectiveTotal && reqStart == offset) {
                            throw IOException("Empty HTTP Range response at $offset / $effectiveTotal")
                        }
                        if (knownTotalBytes <= 0L && reqStart == offset) {
                            knownTotalBytes = offset
                        }
                        return if (reqStart == offset) -1 else null
                    }
                    putBlock(res.startOffset, res.bytes, pinned = (res.startOffset == 0L))
                    if (res.startOffset > 0L) {
                        schedulePrefetchNextBlock(res.startOffset + res.bytes.size, currentGeneration(), depth = 2)
                    }
                    val rel = (offset - res.startOffset).toInt()
                    if (rel in 0 until res.bytes.size) {
                        val copyLen = minOf(length, res.bytes.size - rel)
                        System.arraycopy(res.bytes, rel, outBuffer, outOffset, copyLen)
                        copyLen
                    } else {
                        null
                    }
                }
            }
        }

        fetchAndDeliver(alignedStartForMiss, fetchLen)?.let { return it }

        // Aligned window came back truncated before covering target `offset`: retry from exact `offset`.
        if (alignedStartForMiss != offset) {
            val curTotal = knownTotalBytes
            if (curTotal > 0L && offset >= curTotal) return -1
            val directLen = maxOf(chunkSizeBytes, length.toLong()).coerceAtMost(524_288L)
            fetchAndDeliver(offset, directLen)?.let { return it }
        }

        val postTotal = knownTotalBytes
        if (postTotal > 0L && offset < postTotal) {
            throw IOException("Truncated HTTP Range response before offset $offset / $postTotal")
        }
        return -1
    }

    private fun alignFetchStart(offset: Long): Long {
        if (offset <= 0L) return 0L
        return (offset / INITIAL_PROBE_BYTES) * INITIAL_PROBE_BYTES
    }

    fun effectiveTotalBytesForSeek(): Long {
        if (knownTotalBytes > 0L) return knownTotalBytes
        val info = parsedMp3SeekInfo
        if (info != null) {
            if (info.totalBytes > 0L) return info.totalBytes
            if (info.durationMs > 0L && info.bitrateKbps > 0) {
                return maxOf(info.id3SizeBytes, info.firstFrameOffset) +
                    ((info.durationMs * info.bitrateKbps.toLong()) / 8L)
            }
        }
        if (streamSpec.ext.equals("mp3", ignoreCase = true) && streamSpec.durationMs > 0L && streamSpec.bitrateKbps > 0) {
            return (streamSpec.durationMs * streamSpec.bitrateKbps.toLong()) / 8L
        }
        return -1L
    }

    private fun effProbeMidpoint(requestedMs: Long, durationMs: Long, totalLen: Long): Long {
        val effDur = maxOf(durationMs, streamSpec.durationMs).coerceAtLeast(1_000L)
        val frac = (requestedMs.toDouble() / effDur.toDouble()).coerceIn(0.05, 0.92)
        return (totalLen * frac).toLong().coerceIn(INITIAL_PROBE_BYTES, (totalLen - 4_096L).coerceAtLeast(INITIAL_PROBE_BYTES))
    }

    private fun getCachedSpan(offset: Long): CachedBlock? {
        lock.withLock {
            // Fast path exact key hit
            blocks[offset]?.let { return it }
            // General scan across LRU map (at most ~32-64 entries)
            for (block in blocks.values) {
                if (offset in block.startOffset until block.endExclusive) {
                    // Touch key for LRU access order
                    blocks[block.startOffset]
                    return block
                }
            }
            return null
        }
    }

    private fun putBlock(startOffset: Long, bytes: ByteArray, pinned: Boolean) {
        if (bytes.isEmpty()) return
        lock.withLock {
            val prev = blocks.remove(startOffset)
            if (prev != null) {
                totalCachedBytes -= prev.bytes.size.toLong()
            }
            val block = CachedBlock(startOffset, bytes, pinned = pinned || prev?.pinned == true)
            blocks[startOffset] = block
            totalCachedBytes += bytes.size.toLong()

            if (totalCachedBytes > maxCachedBytes) {
                val it = blocks.entries.iterator()
                while (totalCachedBytes > maxCachedBytes && it.hasNext()) {
                    val entry = it.next()
                    if (!entry.value.pinned) {
                        totalCachedBytes -= entry.value.bytes.size.toLong()
                        it.remove()
                    }
                }
            }
        }
    }

    private fun schedulePrefetchNextBlock(nextOffset: Long, expectedGen: Long, depth: Int = 1) {
        if (nextOffset <= 0L || !supportsRangeFlag.get() || depth <= 0) return
        val total = knownTotalBytes
        if (total <= 0L || nextOffset >= total) return
        val aligned = alignFetchStart(nextOffset).coerceAtLeast(INITIAL_PROBE_BYTES)
        if (aligned >= total || getCachedSpan(nextOffset) != null || getCachedSpan(aligned) != null) return
        if (inFlightPrefetches.size >= 3) return

        val future = CompletableFuture<CachedBlock?>()
        if (inFlightPrefetches.putIfAbsent(aligned, future) != null) return

        rangePrefetchExecutor.execute {
            val prefetchCancel = AtomicBoolean(false)
            activePrefetchTokens.add(prefetchCancel)
            try {
                if (prefetchCancel.get() || expectedGen != requestGeneration.get() || !supportsRangeFlag.get() || getCachedSpan(aligned) != null) {
                    future.complete(null)
                    return@execute
                }
                val res = fetchRangeWindowTracked(
                    spec = HttpRangeStreamFetcher.StreamHttpSpec(
                        url = streamSpec.url,
                        headers = streamSpec.headers,
                        contentLength = knownTotalBytes
                    ),
                    startOffset = aligned,
                    requestedLength = chunkSizeBytes,
                    cancelToken = prefetchCancel,
                    allowPrefixReadOn200AtZero = false
                )
                if (res is HttpRangeStreamFetcher.RangeWindowResult.RangeData &&
                    res.bytes.isNotEmpty() &&
                    !prefetchCancel.get() &&
                    expectedGen == requestGeneration.get()
                ) {
                    if (res.totalRemoteBytes > 0L) knownTotalBytes = res.totalRemoteBytes
                    putBlock(res.startOffset, res.bytes, pinned = false)
                    future.complete(CachedBlock(res.startOffset, res.bytes, pinned = false))
                    if (depth > 1 && res.startOffset + res.bytes.size < knownTotalBytes) {
                        schedulePrefetchNextBlock(res.startOffset + res.bytes.size, expectedGen, depth - 1)
                    }
                } else {
                    future.complete(null)
                }
            } catch (_: Throwable) {
                future.complete(null)
            } finally {
                prefetchCancel.set(true)
                activePrefetchTokens.remove(prefetchCancel)
                inFlightPrefetches.remove(aligned, future)
            }
        }
    }

    companion object {
        const val INITIAL_PROBE_BYTES = 65_536L
        const val DEFAULT_SEEK_CHUNK_BYTES = 262_144L
        const val DEFAULT_MAX_CACHE_BYTES = 12L * 1024L * 1024L
        const val DEFAULT_SEEK_READ_TIMEOUT_SECONDS = 8
        const val DEFAULT_SEEK_MAX_RETRIES = 2
        const val SEEK_URI_SCHEME = "spoopify-seek"

        private val rangePrefetchExecutor = Executors.newFixedThreadPool(3) { runnable ->
            Thread(runnable, "SpoopifyRangePrefetch").apply { isDaemon = true }
        }

        fun buildSeekUriString(trackId: String, ext: String, generation: Long): String {
            val cleanExt = ext.trim().lowercase().ifBlank { "mp3" }
            return "$SEEK_URI_SCHEME://$trackId?ext=$cleanExt&gen=$generation"
        }

        fun mimeTypeForExtension(ext: String?): String {
            return when (ext?.trim()?.lowercase()) {
                "webm" -> "audio/webm"
                "m4a", "mp4", "aac" -> "audio/mp4"
                "ogg", "opus" -> "audio/ogg"
                else -> "audio/mpeg"
            }
        }
    }
}
