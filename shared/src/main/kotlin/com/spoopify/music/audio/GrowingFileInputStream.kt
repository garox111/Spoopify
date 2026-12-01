package com.spoopify.music.audio

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Producer-consumer InputStream for reading an actively growing MP3 file while a background
 * download/transcode is writing to it.
 *
 * When a [GrowingDownloadRegistry.ActiveSession] is attached, waiting uses the session's
 * [java.util.concurrent.locks.Condition] so readers wake immediately when new bytes are appended.
 * Standalone unit-test usage falls back cleanly to timed waiting at [pollIntervalMs].
 */
class GrowingFileInputStream @JvmOverloads constructor(
    private val file: File,
    private val isDownloading: AtomicBoolean,
    private val isCancelled: AtomicBoolean? = null,
    private val isFailed: AtomicBoolean? = null,
    private val pollIntervalMs: Long = POLL_INTERVAL_MS,
    private val maxWaitStallMs: Long = MAX_WAIT_STALL_MS,
    private val session: GrowingDownloadRegistry.ActiveSession? = null
) : InputStream() {

    private val raf: RandomAccessFile = RandomAccessFile(file, "r")
    private val closed = AtomicBoolean(false)
    @Volatile
    private var readPos: Long = 0L

    fun seek(position: Long) {
        readPos = position.coerceAtLeast(0L)
    }

    fun position(): Long = readPos

    @Throws(IOException::class)
    override fun read(): Int {
        val b = ByteArray(1)
        val r = read(b, 0, 1)
        return if (r == -1) -1 else (b[0].toInt() and 0xFF)
    }

    @Throws(IOException::class)
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || len > b.size - off) {
            throw IndexOutOfBoundsException("Invalid buffer bounds: off=$off, len=$len, size=${b.size}")
        }
        if (len == 0) return 0
        if (closed.get()) return -1

        var waitElapsedMs = 0L
        var lastLen = -1L
        var waitingMarked = false

        try {
            while (!closed.get()) {
                if (isCancelled?.get() == true || Thread.currentThread().isInterrupted) {
                    return -1
                }
                if (session?.isRangeSeekActive?.get() == true) {
                    return -1
                }

                raf.seek(readPos)
                val fileLen = raf.length()
                val available = fileLen - readPos

                if (available > 0L) {
                    val toRead = minOf(len.toLong(), available).toInt()
                    val bytesRead = raf.read(b, off, toRead)
                    if (bytesRead > 0) {
                        readPos += bytesRead
                        return bytesRead
                    }
                }

                if (isFailed?.get() == true && readPos >= raf.length()) {
                    throw IOException(session?.errorMessage ?: "Background download failed")
                }

                if (!isDownloading.get()) {
                    // Re-check length once after producer exits in case the final write landed concurrently.
                    if (readPos >= raf.length()) {
                        return -1
                    }
                    continue
                }

                if (fileLen != lastLen) {
                    lastLen = fileLen
                    waitElapsedMs = 0L
                } else if (waitElapsedMs >= maxWaitStallMs) {
                    // Never disguise a stalled download as natural EOF (-1).
                    throw IOException("Timed out waiting for additional audio data")
                }

                if (!waitingMarked && session != null) {
                    waitingMarked = true
                    session.isPlayerBuffering = true
                }

                val waitStartNs = System.nanoTime()
                val sliceMs = if (session != null) {
                    minOf(maxOf(pollIntervalMs, 10L), 100L)
                } else {
                    pollIntervalMs
                }

                if (session != null) {
                    val lock = session.dataLock
                    lock.lock()
                    try {
                        // Guard against lost signal between raf.length() and await().
                        val latestLen = maxOf(raf.length(), session.bytesWrittenToSource)
                        if (!closed.get() &&
                            !Thread.currentThread().isInterrupted &&
                            isCancelled?.get() != true &&
                            isFailed?.get() != true &&
                            session.isRangeSeekActive.get().not() &&
                            isDownloading.get() &&
                            latestLen <= readPos
                        ) {
                            session.dataCondition.await(sliceMs, TimeUnit.MILLISECONDS)
                        }
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return -1
                    } finally {
                        lock.unlock()
                    }
                } else {
                    try {
                        Thread.sleep(sliceMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return -1
                    }
                }

                val elapsedDeltaMs = ((System.nanoTime() - waitStartNs) / 1_000_000L).coerceAtLeast(0L)
                val stepMs = if (session != null) elapsedDeltaMs else maxOf(elapsedDeltaMs, sliceMs)
                waitElapsedMs += stepMs
                if (waitingMarked && session != null && stepMs > 0L) {
                    session.totalStallMs += stepMs
                }
            }
        } finally {
            if (waitingMarked && session != null) {
                session.isPlayerBuffering = false
            }
        }
        return -1
    }

    @Throws(IOException::class)
    override fun available(): Int {
        if (closed.get()) return 0
        val avail = raf.length() - readPos
        return avail.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            session?.signalDataChanged()
            try {
                raf.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val POLL_INTERVAL_MS = 25L
        const val MAX_WAIT_STALL_MS = 120_000L
        const val MIN_READY_BYTES = 8_192L
        const val MIN_AUDIO_FRAMES_BYTES = 16_384L
    }
}
