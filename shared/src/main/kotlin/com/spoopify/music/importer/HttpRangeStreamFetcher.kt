package com.spoopify.music.importer

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams remote audio in explicit byte-range chunks with strict per-chunk read timeouts
 * and exact-offset retry recovery. Prevents silent TCP socket stalls and YouTube single-stream
 * throttling hangs without buffering the whole track in RAM.
 */
class HttpRangeStreamFetcher(
    httpClient: OkHttpClient,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
    readTimeoutSeconds: Int = DEFAULT_READ_TIMEOUT_SECONDS,
    private val maxRetriesPerChunk: Int = DEFAULT_MAX_RETRIES_PER_CHUNK,
    private val sleepFn: (Long) -> Unit = { Thread.sleep(it) },
    private val firstChunkSizeBytes: Long = chunkSizeBytes
) {
    private val chunkClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(readTimeoutSeconds.toLong().coerceAtLeast(5L), TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds.toLong().coerceAtLeast(5L), TimeUnit.SECONDS)
        .writeTimeout(10L, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    data class StreamHttpSpec(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val contentLength: Long = -1L
    )

    data class FetchProgress(
        val networkBytesDownloaded: Long,
        val totalRemoteBytes: Long,
        val throughputBps: Long,
        val lastNetworkDataTimestampMs: Long,
        val retryCount: Int,
        val lastRetryReason: String?
    )

    data class FetchResult(
        val totalBytesDownloaded: Long,
        val totalRemoteBytes: Long,
        val retryCount: Int,
        val lastRetryReason: String?,
        val finalThroughputBps: Long
    )

    sealed class RangeWindowResult {
        data class RangeData(
            val startOffset: Long,
            val bytes: ByteArray,
            val totalRemoteBytes: Long,
            val isPartialResponse: Boolean
        ) : RangeWindowResult()

        data class RangeNotSupported200Ok(
            val discoveredTotalBytes: Long
        ) : RangeWindowResult()

        data class RangeOutOfBoundsEof(
            val totalRemoteBytes: Long
        ) : RangeWindowResult()
    }

    data class ParsedContentRange(
        val start: Long,
        val end: Long,
        val total: Long?
    )

    class HttpStatusException(val statusCode: Int, message: String) : IOException(message)

    /**
     * Fetches a bounded HTTP byte range `[startOffset, startOffset + requestedLength - 1]` with
     * strict `206 Partial Content` / `Content-Range` verification, fast abort on unexpected `200 OK`
     * when `startOffset > 0`, `416` EOF handling, per-chunk retries, and immediate Call cancellation.
     */
    fun fetchRangeWindow(
        spec: StreamHttpSpec,
        startOffset: Long,
        requestedLength: Long,
        cancelToken: AtomicBoolean,
        allowPrefixReadOn200AtZero: Boolean = false,
        onConnected: (() -> Unit)? = null,
        onActiveCall: ((Call?) -> Unit)? = null
    ): RangeWindowResult {
        val safeStart = startOffset.coerceAtLeast(0L)
        val safeLen = requestedLength.coerceIn(1L, 2_097_152L)
        val knownTotal = spec.contentLength.takeIf { it > 0L } ?: -1L
        val rangeEnd = if (knownTotal > 0L) {
            minOf(safeStart + safeLen - 1L, knownTotal - 1L)
        } else {
            safeStart + safeLen - 1L
        }
        if (knownTotal > 0L && safeStart >= knownTotal) {
            return RangeWindowResult.RangeOutOfBoundsEof(knownTotal)
        }

        var consecutiveErrors = 0
        while (!cancelToken.get()) {
            val reqBuilder = buildSpecRequest(spec)
            reqBuilder.header("Range", "bytes=$safeStart-$rangeEnd")
            var activeCall: Call? = null
            try {
                activeCall = chunkClient.newCall(reqBuilder.build())
                onActiveCall?.invoke(activeCall)
                val response = activeCall.execute()
                return response.use { resp ->
                    val code = resp.code
                    if (code == 416) {
                        val parsedTotal = parseContentRangeTotal(resp.header("Content-Range")) ?: knownTotal
                        if (parsedTotal > 0L && safeStart >= parsedTotal) {
                            return@use RangeWindowResult.RangeOutOfBoundsEof(parsedTotal)
                        }
                        throw HttpStatusException(code, "HTTP 416 at offset $safeStart")
                    }
                    if (code == 401 || code == 403 || code == 404 || code == 410) {
                        throw HttpStatusException(code, "Non-retryable HTTP $code")
                    }
                    if (!resp.isSuccessful) {
                        throw IOException("Transient HTTP $code")
                    }

                    onConnected?.invoke()
                    val body = resp.body ?: throw IOException("Empty response body (HTTP $code)")
                    val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
                    if (safeStart == 0L && (contentType.contains("text/html") || contentType.contains("application/json"))) {
                        throw IOException("Invalid audio Content-Type: $contentType")
                    }

                    if (code != 206) {
                        val fullLen = body.contentLength().takeIf { it > 0L } ?: knownTotal
                        if (safeStart > 0L || !allowPrefixReadOn200AtZero) {
                            return@use RangeWindowResult.RangeNotSupported200Ok(fullLen)
                        }
                        val out = readBoundedBytes(body.byteStream(), safeLen.toInt(), cancelToken)
                        return@use RangeWindowResult.RangeData(
                            startOffset = 0L,
                            bytes = out,
                            totalRemoteBytes = fullLen,
                            isPartialResponse = false
                        )
                    }

                    val contentRange = parseContentRangeHeader(resp.header("Content-Range"))
                    if (contentRange != null && contentRange.start > safeStart) {
                        throw IOException("Server returned mismatched Content-Range start ${contentRange.start} > $safeStart")
                    }
                    val actualStart = contentRange?.start ?: safeStart
                    val discoveredTotal = contentRange?.total?.takeIf { it > 0L } ?: knownTotal
                    val skipInBody = (safeStart - actualStart).coerceAtLeast(0L)
                    val stream = body.byteStream()
                    if (skipInBody > 0L) {
                        skipExactly(stream, skipInBody, cancelToken)
                    }
                    val out = readBoundedBytes(stream, safeLen.toInt(), cancelToken)
                    RangeWindowResult.RangeData(
                        startOffset = safeStart,
                        bytes = out,
                        totalRemoteBytes = discoveredTotal,
                        isPartialResponse = true
                    )
                }
            } catch (e: HttpStatusException) {
                runCatching { activeCall?.cancel() }
                throw e
            } catch (e: CancellationException) {
                runCatching { activeCall?.cancel() }
                throw e
            } catch (e: Exception) {
                runCatching { activeCall?.cancel() }
                if (cancelToken.get() || Thread.currentThread().isInterrupted || e is java.io.InterruptedIOException) {
                    throw CancellationException("Range fetch cancelled")
                }
                consecutiveErrors++
                if (consecutiveErrors > maxRetriesPerChunk) {
                    throw IOException("Range fetch failed after $consecutiveErrors retries (${e.message})", e)
                }
                backoffSleep(consecutiveErrors, cancelToken)
            } finally {
                onActiveCall?.invoke(null)
            }
        }
        throw CancellationException("Range fetch cancelled")
    }

    private fun buildSpecRequest(spec: StreamHttpSpec): Request.Builder {
        val reqBuilder = Request.Builder().url(spec.url)
        spec.headers.forEach { (key, value) ->
            if (!key.equals("Range", ignoreCase = true) && !key.equals("Host", ignoreCase = true)) {
                reqBuilder.header(key, value)
            }
        }
        return reqBuilder
    }

    private fun backoffSleep(attempt: Int, cancelToken: AtomicBoolean) {
        val backoffMs = minOf(300L * (1L shl minOf(attempt - 1, 4)), 4_000L)
        val step = 25L
        var elapsed = 0L
        while (elapsed < backoffMs) {
            if (cancelToken.get() || Thread.currentThread().isInterrupted) {
                throw CancellationException("Range fetch cancelled during retry backoff")
            }
            val slice = minOf(step, backoffMs - elapsed)
            try {
                sleepFn(slice)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("Interrupted during retry backoff")
            }
            elapsed += slice
        }
    }

    private fun skipExactly(input: java.io.InputStream, bytesToSkip: Long, cancelToken: AtomicBoolean) {
        val buf = ByteArray(IO_BUFFER_SIZE)
        var remaining = bytesToSkip
        while (remaining > 0L && !cancelToken.get()) {
            val step = minOf(remaining, buf.size.toLong()).toInt()
            val n = input.read(buf, 0, step)
            if (n == -1) break
            if (n > 0) remaining -= n
        }
        if (cancelToken.get()) throw CancellationException("Range fetch cancelled")
    }

    private fun readBoundedBytes(
        input: java.io.InputStream,
        maxBytes: Int,
        cancelToken: AtomicBoolean
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 65_536))
        val buf = ByteArray(IO_BUFFER_SIZE)
        var total = 0
        while (total < maxBytes && !cancelToken.get()) {
            val toRead = minOf(buf.size, maxBytes - total)
            val n = input.read(buf, 0, toRead)
            if (n == -1) break
            if (n > 0) {
                out.write(buf, 0, n)
                total += n
            }
        }
        if (cancelToken.get()) {
            throw CancellationException("Range fetch cancelled")
        }
        return out.toByteArray()
    }

    fun streamToSink(
        spec: StreamHttpSpec,
        cancelToken: AtomicBoolean,
        onProgress: ((FetchProgress) -> Unit)? = null,
        onConnected: (() -> Unit)? = null,
        onFirstBytes: (() -> Unit)? = null,
        onHttpAuthRefresh: ((failedOffsetBytes: Long, currentSpec: StreamHttpSpec) -> StreamHttpSpec?)? = null,
        writeChunk: (buffer: ByteArray, offset: Int, length: Int) -> Unit
    ): FetchResult {
        var activeSpec = spec
        var cursor = 0L
        var knownTotalBytes = activeSpec.contentLength.takeIf { it > 0L } ?: -1L
        var supportsRange = true
        var totalRetries = 0
        var consecutiveErrors = 0
        var lastRetryReason: String? = null
        var lastNetworkTimestampMs = 0L
        var connectedFired = false
        var firstBytesFired = false
        var authRefreshAttemptedAtCursor = -1L

        val startTimeNs = System.nanoTime()
        var windowStartNs = startTimeNs
        var windowBytes = 0L
        var currentThroughputBps = 0L
        var lastProgressEmitMs = 0L

        while (!cancelToken.get()) {
            if (knownTotalBytes > 0L && cursor >= knownTotalBytes) {
                break
            }

            val reqBuilder = Request.Builder().url(activeSpec.url)
            activeSpec.headers.forEach { (key, value) ->
                if (!key.equals("Range", ignoreCase = true) && !key.equals("Host", ignoreCase = true)) {
                    reqBuilder.header(key, value)
                }
            }
            if (supportsRange) {
                val activeChunk = if (cursor == 0L) firstChunkSizeBytes.coerceAtLeast(16_384L) else chunkSizeBytes
                val rangeEnd = if (knownTotalBytes > 0L) {
                    minOf(cursor + activeChunk - 1L, knownTotalBytes - 1L)
                } else {
                    cursor + activeChunk - 1L
                }
                reqBuilder.header("Range", "bytes=$cursor-$rangeEnd")
            }

            var activeCall: Call? = null
            try {
                activeCall = chunkClient.newCall(reqBuilder.build())
                val response = activeCall.execute()
                val finished = response.use { resp ->
                    val code = resp.code
                    if (code == 416) {
                        val parsedTotal = parseContentRangeTotal(resp.header("Content-Range"))
                        if (parsedTotal != null && cursor >= parsedTotal) {
                            knownTotalBytes = parsedTotal
                            return FetchResult(
                                totalBytesDownloaded = cursor,
                                totalRemoteBytes = knownTotalBytes,
                                retryCount = totalRetries,
                                lastRetryReason = lastRetryReason,
                                finalThroughputBps = currentThroughputBps
                            )
                        }
                        if (supportsRange && cursor == 0L) {
                            supportsRange = false
                            return@use false
                        }
                        throw HttpStatusException(code, "HTTP 416 at offset $cursor")
                    }

                    if (code == 401 || code == 403) {
                        if (onHttpAuthRefresh != null && authRefreshAttemptedAtCursor != cursor) {
                            authRefreshAttemptedAtCursor = cursor
                            val refreshed = runCatching { onHttpAuthRefresh.invoke(cursor, activeSpec) }.getOrNull()
                            if (refreshed != null && refreshed.url != activeSpec.url) {
                                activeSpec = refreshed
                                if (refreshed.contentLength > 0L) {
                                    knownTotalBytes = refreshed.contentLength
                                }
                                consecutiveErrors = 0
                                return@use false
                            }
                        }
                        throw HttpStatusException(code, "Non-retryable HTTP $code")
                    }
                    if (code == 404 || code == 410) {
                        throw HttpStatusException(code, "Non-retryable HTTP $code")
                    }
                    if (!resp.isSuccessful) {
                        throw IOException("Transient HTTP $code")
                    }

                    if (!connectedFired) {
                        connectedFired = true
                        onConnected?.invoke()
                    }

                    val body = resp.body ?: throw IOException("Empty response body (HTTP $code)")
                    val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
                    if (cursor == 0L && (contentType.contains("text/html") || contentType.contains("application/json"))) {
                        throw IOException("Invalid audio Content-Type: $contentType")
                    }

                    val isPartial = (code == 206)
                    var bytesToSkip = 0L
                    if (isPartial) {
                        parseContentRangeTotal(resp.header("Content-Range"))?.let { total ->
                            if (total > 0L) knownTotalBytes = total
                        }
                    } else {
                        // Server ignored Range and returned 200 OK from byte 0.
                        supportsRange = false
                        val contentLen = body.contentLength()
                        if (contentLen > 0L && knownTotalBytes <= 0L) {
                            knownTotalBytes = contentLen
                        }
                        if (cursor > 0L) {
                            bytesToSkip = cursor
                        }
                    }

                    val input = body.byteStream()
                    val buf = ByteArray(IO_BUFFER_SIZE)
                    var bytesInThisResponse = 0L
                    var remainingToSkip = bytesToSkip

                    while (!cancelToken.get()) {
                        val n = input.read(buf)
                        if (n == -1) break
                        if (n == 0) continue

                        if (remainingToSkip > 0L) {
                            if (n <= remainingToSkip) {
                                remainingToSkip -= n
                                continue
                            } else {
                                val startOff = remainingToSkip.toInt()
                                val validLen = n - startOff
                                remainingToSkip = 0L
                                if (!firstBytesFired) {
                                    firstBytesFired = true
                                    onFirstBytes?.invoke()
                                }
                                writeChunk(buf, startOff, validLen)
                                cursor += validLen
                                bytesInThisResponse += validLen
                                windowBytes += validLen
                            }
                        } else {
                            if (!firstBytesFired) {
                                firstBytesFired = true
                                onFirstBytes?.invoke()
                            }
                            writeChunk(buf, 0, n)
                            cursor += n
                            bytesInThisResponse += n
                            windowBytes += n
                        }

                        lastNetworkTimestampMs = System.currentTimeMillis()
                        val nowNs = System.nanoTime()
                        val windowElapsedNs = nowNs - windowStartNs
                        if (windowElapsedNs >= 250_000_000L) {
                            currentThroughputBps = (windowBytes * 1_000_000_000L) / windowElapsedNs.coerceAtLeast(1L)
                            if (windowElapsedNs >= 2_000_000_000L) {
                                windowStartNs = nowNs
                                windowBytes = 0L
                            }
                        } else if (currentThroughputBps == 0L && (nowNs - startTimeNs) > 50_000_000L) {
                            currentThroughputBps = (cursor * 1_000_000_000L) / (nowNs - startTimeNs)
                        }

                        val nowMs = lastNetworkTimestampMs
                        if (onProgress != null && (nowMs - lastProgressEmitMs >= 150L || (knownTotalBytes > 0L && cursor >= knownTotalBytes))) {
                            lastProgressEmitMs = nowMs
                            onProgress(
                                FetchProgress(
                                    networkBytesDownloaded = cursor,
                                    totalRemoteBytes = knownTotalBytes,
                                    throughputBps = currentThroughputBps,
                                    lastNetworkDataTimestampMs = lastNetworkTimestampMs,
                                    retryCount = totalRetries,
                                    lastRetryReason = lastRetryReason
                                )
                            )
                        }
                    }

                    if (cancelToken.get()) {
                        throw CancellationException("Download cancelled")
                    }

                    // Success for this response: reset consecutive failure count.
                    consecutiveErrors = 0

                    when {
                        !isPartial -> {
                            // Full 200 OK body finished naturally; check knownTotalBytes if specified.
                            if (knownTotalBytes > 0L && cursor < knownTotalBytes) {
                                throw IOException("Truncated 200 OK stream at $cursor/$knownTotalBytes bytes")
                            }
                            true
                        }
                        bytesInThisResponse == 0L -> {
                            if (knownTotalBytes <= 0L) knownTotalBytes = cursor
                            true
                        }
                        knownTotalBytes > 0L && cursor >= knownTotalBytes -> true
                        else -> false
                    }
                }
                if (finished) break
            } catch (e: HttpStatusException) {
                runCatching { activeCall?.cancel() }
                throw e
            } catch (e: CancellationException) {
                runCatching { activeCall?.cancel() }
                throw e
            } catch (e: Exception) {
                runCatching { activeCall?.cancel() }
                if (cancelToken.get()) {
                    throw CancellationException("Download cancelled")
                }
                consecutiveErrors++
                totalRetries++
                lastRetryReason = "${e.javaClass.simpleName}: ${e.message ?: "network stall"}"
                onProgress?.invoke(
                    FetchProgress(
                        networkBytesDownloaded = cursor,
                        totalRemoteBytes = knownTotalBytes,
                        throughputBps = currentThroughputBps,
                        lastNetworkDataTimestampMs = lastNetworkTimestampMs,
                        retryCount = totalRetries,
                        lastRetryReason = lastRetryReason
                    )
                )
                if (consecutiveErrors > maxRetriesPerChunk) {
                    throw IOException("Failed after $consecutiveErrors chunk retries ($lastRetryReason)", e)
                }
                val backoffMs = minOf(300L * (1L shl minOf(consecutiveErrors - 1, 4)), 4_000L)
                try {
                    sleepFn(backoffMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException("Interrupted during retry backoff")
                }
            }
        }

        if (cancelToken.get()) {
            throw CancellationException("Download cancelled")
        }

        val totalElapsedNs = (System.nanoTime() - startTimeNs).coerceAtLeast(1L)
        if (currentThroughputBps == 0L && cursor > 0L) {
            currentThroughputBps = (cursor * 1_000_000_000L) / totalElapsedNs
        }
        onProgress?.invoke(
            FetchProgress(
                networkBytesDownloaded = cursor,
                totalRemoteBytes = knownTotalBytes,
                throughputBps = currentThroughputBps,
                lastNetworkDataTimestampMs = lastNetworkTimestampMs,
                retryCount = totalRetries,
                lastRetryReason = lastRetryReason
            )
        )

        return FetchResult(
            totalBytesDownloaded = cursor,
            totalRemoteBytes = if (knownTotalBytes > 0L) knownTotalBytes else cursor,
            retryCount = totalRetries,
            lastRetryReason = lastRetryReason,
            finalThroughputBps = currentThroughputBps
        )
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES = 262_144L // 256 KB ranges avoid TCP throttling/blackhole stalls
        const val DEFAULT_READ_TIMEOUT_SECONDS = 10
        const val DEFAULT_MAX_RETRIES_PER_CHUNK = 5
        private const val IO_BUFFER_SIZE = 8_192

        fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val slashIdx = header.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx >= header.length - 1) return null
            val totalPart = header.substring(slashIdx + 1).trim()
            if (totalPart == "*") return null
            return totalPart.toLongOrNull()
        }

        fun parseContentRangeHeader(header: String?): ParsedContentRange? {
            if (header.isNullOrBlank()) return null
            val normalized = header.trim()
            if (!normalized.startsWith("bytes", ignoreCase = true)) return null
            val rest = normalized.substring(5).trim()
            val slashIdx = rest.indexOf('/')
            if (slashIdx <= 0) return null
            val rangePart = rest.substring(0, slashIdx).trim()
            val totalPart = rest.substring(slashIdx + 1).trim()
            if (rangePart == "*") return null
            val dashIdx = rangePart.indexOf('-')
            if (dashIdx <= 0) return null
            val start = rangePart.substring(0, dashIdx).trim().toLongOrNull() ?: return null
            val end = rangePart.substring(dashIdx + 1).trim().toLongOrNull() ?: return null
            val total = if (totalPart == "*") null else totalPart.toLongOrNull()
            return ParsedContentRange(start = start, end = end, total = total)
        }
    }
}
