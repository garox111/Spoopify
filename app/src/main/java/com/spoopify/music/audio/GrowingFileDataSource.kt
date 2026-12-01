package com.spoopify.music.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Custom Media3 DataSource enabling ExoPlayer to play an MP3 file while the producer
 * (chunked HTTP range fetcher + optional FFmpeg pipe) is still actively writing to it.
 *
 * Key properties:
 * - For initial playback (`position == 0`): waits via the session's producer-consumer
 *   Condition until the file has passed any ID3v2 header plus playable MPEG audio frames
 *   (or enough fallback audio bytes if FFmpeg produced frame-aligned output without ID3).
 * - For forward/backward seeks while downloading (`position > 0`): opens immediately once the
 *   file exists so ExoPlayer enters STATE_BUFFERING cleanly and reads resume via
 *   [GrowingFileInputStream] the moment bytes past the seek offset arrive.
 * - Returns [C.LENGTH_UNSET] while downloading so ExoPlayer consumes the growing stream
 *   continuously without premature EOF.
 */
@UnstableApi
class GrowingFileDataSource(
    private val readyThresholdBytes: Long = GrowingFileInputStream.MIN_READY_BYTES,
    private val initialWaitTimeoutMs: Long = 90_000L
) : BaseDataSource(/* isNetwork = */ false) {

    private var currentUri: Uri? = null
    @Volatile
    private var growingStream: GrowingFileInputStream? = null
    private var staticRaf: RandomAccessFile? = null
    @Volatile
    private var activeSession: GrowingDownloadRegistry.ActiveSession? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false
    @Volatile
    private var closedFlag = false

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        currentUri = uri
        closedFlag = false
        val path = uri.path ?: throw IOException("Missing file path in URI: $uri")
        val file = File(path)
        val session = GrowingDownloadRegistry.getSessionForPath(file.absolutePath)
        activeSession = session

        transferInitializing(dataSpec)

        if (session != null && (session.isDownloading.get() || !file.exists() || file.length() < readyThresholdBytes)) {
            val isSeekOpen = dataSpec.position > 0L
            val startWait = System.currentTimeMillis()
            while (!closedFlag && !Thread.currentThread().isInterrupted && session.isDownloading.get()) {
                if (session.isCancelled.get()) {
                    throw IOException("Stream cancelled")
                }
                if (session.isRangeSeekActive.get()) {
                    throw java.io.InterruptedIOException("Switched to HTTP Range seek")
                }
                if (session.isFailed.get()) {
                    throw IOException(session.errorMessage ?: "Stream download failed")
                }

                if (file.exists()) {
                    if (isSeekOpen) {
                        // On seek opens while downloading, open the growing stream immediately so
                        // ExoPlayer transitions to STATE_BUFFERING and GrowingFileInputStream waits on dataCondition.
                        break
                    }
                    val requiredBytes = Mp3FrameValidator.minimumReadyFileSize(file, readyThresholdBytes)
                    val len = file.length()
                    if (len >= requiredBytes) {
                        val validFrames = Mp3FrameValidator.hasValidMp3Start(file, readyThresholdBytes)
                        val elapsed = System.currentTimeMillis() - startWait
                        if (validFrames || (!Mp3FrameValidator.hasId3Header(file) && elapsed >= 500L)) {
                            break
                        }
                    }
                }

                if (System.currentTimeMillis() - startWait > initialWaitTimeoutMs) {
                    throw IOException("Timed out waiting for audio stream data")
                }

                val lock = session.dataLock
                lock.lock()
                try {
                    if (!closedFlag &&
                        !Thread.currentThread().isInterrupted &&
                        session.isDownloading.get() &&
                        !session.isCancelled.get() &&
                        !session.isRangeSeekActive.get() &&
                        !session.isFailed.get()
                    ) {
                        session.dataCondition.await(GrowingFileInputStream.POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw java.io.InterruptedIOException("Interrupted while waiting for audio stream")
                } finally {
                    lock.unlock()
                }
            }

            if (Thread.currentThread().isInterrupted || closedFlag) {
                throw java.io.InterruptedIOException("Open interrupted or closed")
            }
            if (session.isRangeSeekActive.get()) {
                throw java.io.InterruptedIOException("Switched to HTTP Range seek")
            }

            if (session.isCancelled.get()) {
                throw IOException("Stream cancelled")
            }
            if (session.isFailed.get() && (!file.exists() || file.length() < 64L)) {
                throw IOException(session.errorMessage ?: "Stream download failed")
            }
            if (!file.exists() || !file.canRead()) {
                throw IOException("Audio file does not exist or is unreadable: ${file.absolutePath}")
            }

            val stream = GrowingFileInputStream(
                file = file,
                isDownloading = session.isDownloading,
                isCancelled = session.isCancelled,
                isFailed = session.isFailed,
                session = session
            )
            if (dataSpec.position > 0L) {
                stream.seek(dataSpec.position)
            }
            growingStream = stream
            bytesRemaining = C.LENGTH_UNSET.toLong()
            opened = true
            transferStarted(dataSpec)
            if (dataSpec.position == 0L) {
                GrowingDownloadRegistry.markPlayerPrepared(session.trackId)
            }
            return C.LENGTH_UNSET.toLong()
        }

        // Completed local file path
        if (!file.exists() || !file.canRead()) {
            throw IOException("Audio file not found: ${file.absolutePath}")
        }
        val raf = RandomAccessFile(file, "r")
        val fileLen = raf.length()
        if (dataSpec.position > fileLen) {
            raf.close()
            throw EOFException("Position ${dataSpec.position} beyond EOF $fileLen")
        }
        raf.seek(dataSpec.position)
        val remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, fileLen - dataSpec.position)
        } else {
            fileLen - dataSpec.position
        }
        staticRaf = raf
        bytesRemaining = remaining
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (closedFlag) return C.RESULT_END_OF_INPUT

        val stream = growingStream
        if (stream != null) {
            val read = stream.read(buffer, offset, length)
            if (read <= 0) {
                if (activeSession?.isFailed?.get() == true) {
                    throw IOException(activeSession?.errorMessage ?: "Background download failed")
                }
                return C.RESULT_END_OF_INPUT
            }
            bytesTransferred(read)
            return read
        }

        val raf = staticRaf ?: return C.RESULT_END_OF_INPUT
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        if (toRead <= 0) return C.RESULT_END_OF_INPUT
        val read = raf.read(buffer, offset, toRead)
        if (read <= 0) {
            return C.RESULT_END_OF_INPUT
        }
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= read
        }
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        closedFlag = true
        currentUri = null
        activeSession?.signalDataChanged()
        activeSession = null
        try {
            growingStream?.close()
        } catch (_: Exception) {
        } finally {
            growingStream = null
        }
        try {
            staticRaf?.close()
        } catch (_: Exception) {
        } finally {
            staticRaf = null
        }
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/**
 * DataSource.Factory that routes actively growing local MP3 files through [GrowingFileDataSource]
 * and delegates completed local files, content:// URIs, and HTTP URLs to [DefaultDataSource].
 */
@UnstableApi
class SpoopifyDataSourceFactory(
    context: Context,
    private val baseUpstreamFactory: DataSource.Factory
) : DataSource.Factory {

    private val defaultFactory = DefaultDataSource.Factory(context.applicationContext, baseUpstreamFactory)

    override fun createDataSource(): DataSource {
        val defaultSource = defaultFactory.createDataSource()
        return RoutingDataSource(defaultSource)
    }

    private class RoutingDataSource(
        private val defaultSource: DataSource
    ) : DataSource {
        private var delegate: DataSource? = null
        private val listeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            listeners.add(transferListener)
            defaultSource.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val uri = dataSpec.uri
            if (uri.scheme.equals(SessionHttpRangeCache.SEEK_URI_SCHEME, ignoreCase = true)) {
                val chosen = RangeCachedHttpDataSource().also { ds ->
                    listeners.forEach { ds.addTransferListener(it) }
                }
                delegate = chosen
                return chosen.open(dataSpec)
            }
            val isLocalFile = uri.scheme == null || uri.scheme.equals("file", ignoreCase = true)
            val path = uri.path
            val useGrowing = isLocalFile && !path.isNullOrBlank() &&
                GrowingDownloadRegistry.getSessionForPath(path) != null

            val chosen: DataSource = if (useGrowing) {
                GrowingFileDataSource().also { ds ->
                    listeners.forEach { ds.addTransferListener(it) }
                }
            } else {
                defaultSource
            }
            delegate = chosen
            return chosen.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            return delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        }

        override fun getUri(): Uri? = delegate?.uri

        override fun getResponseHeaders(): MutableMap<String, MutableList<String>> {
            return delegate?.responseHeaders ?: mutableMapOf()
        }

        override fun close() {
            try {
                delegate?.close()
            } finally {
                delegate = null
            }
        }
    }
}
