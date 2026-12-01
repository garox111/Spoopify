package com.spoopify.music.audio

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Media3 [androidx.media3.datasource.DataSource] backed by [SessionHttpRangeCache] for
 * instant HTTP Range seeking on active streaming tracks (`spoopify-seek://<trackId>`).
 */
@UnstableApi
class RangeCachedHttpDataSource(
    private val cacheLookup: (trackId: String) -> SessionHttpRangeCache? = { trackId ->
        GrowingDownloadRegistry.getSeekCache(trackId)
    }
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentUri: Uri? = null
    private var activeCache: SessionHttpRangeCache? = null
    private var readPosition: Long = 0L
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false
    private val openCancel = AtomicBoolean(false)
    @Volatile
    private var openGeneration: Long = -1L

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        currentUri = uri
        openCancel.set(false)
        val trackId = uri.host?.takeIf { it.isNotBlank() }
            ?: uri.path?.trimStart('/')?.takeIf { it.isNotBlank() }
            ?: throw IOException("Missing trackId in seek URI: $uri")

        val cache = cacheLookup(trackId)
            ?: throw IOException("Seek session cache unavailable for track $trackId")
        activeCache = cache
        openGeneration = cache.currentGeneration()

        transferInitializing(dataSpec)

        readPosition = dataSpec.position.coerceAtLeast(0L)
        if (cache.knownTotalBytes <= 0L) {
            // Touch offset 0 cleanly to discover total size via Content-Range before reporting length
            val scratch = ByteArray(1)
            try {
                cache.readAt(0L, scratch, 0, 1, openCancel)
            } catch (_: CancellationException) {
                throw InterruptedIOException("Seek open cancelled")
            }
        }
        val total = cache.effectiveTotalBytesForSeek()
        if (cache.knownTotalBytes > 0L && readPosition > cache.knownTotalBytes) {
            throw EOFException("Requested position $readPosition beyond remote length ${cache.knownTotalBytes}")
        }

        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            total > 0L -> (total - readPosition).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (openCancel.get() || Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Range read cancelled")
        }
        if (bytesRemaining == 0L) {
            return C.RESULT_END_OF_INPUT
        }
        val cache = activeCache ?: return C.RESULT_END_OF_INPUT
        if (openGeneration >= 0L && cache.currentGeneration() != openGeneration) {
            // Superseded by a newer seek before close() executed
            throw InterruptedIOException("Range read superseded by newer seek")
        }

        val maxReq = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        if (maxReq <= 0) return C.RESULT_END_OF_INPUT

        val n = try {
            cache.readAt(readPosition, buffer, offset, maxReq, openCancel)
        } catch (_: CancellationException) {
            // Always convert coroutine/fetch cancellation into InterruptedIOException so Media3
            // aborts cleanly without confusing cancellation with genuine EOF (STATE_ENDED).
            throw InterruptedIOException("Range read cancelled")
        }
        if (n <= 0) {
            return C.RESULT_END_OF_INPUT
        }
        readPosition += n
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= n
        }
        bytesTransferred(n)
        return n
    }

    override fun getResponseHeaders(): MutableMap<String, MutableList<String>> {
        val ext = activeCache?.streamSpec?.ext ?: currentUri?.getQueryParameter("ext")
        val mime = SessionHttpRangeCache.mimeTypeForExtension(ext)
        return mutableMapOf("Content-Type" to mutableListOf(mime))
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        openCancel.set(true)
        activeCache?.cancelRequestsForToken(openCancel)
        activeCache = null
        currentUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
