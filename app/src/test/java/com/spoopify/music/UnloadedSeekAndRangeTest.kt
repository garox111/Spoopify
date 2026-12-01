package com.spoopify.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.Mp3SeekMapper
import com.spoopify.music.audio.RangeCachedHttpDataSource
import com.spoopify.music.audio.SessionHttpRangeCache
import com.spoopify.music.audio.SparseByteRangeTracker
import com.spoopify.music.importer.HttpRangeStreamFetcher
import com.spoopify.music.importer.YtDlpDownloader
import io.mockk.every
import io.mockk.mockk
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

@UnstableApi
class UnloadedSeekAndRangeTest {

    private val createdDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        GrowingDownloadRegistry.cancelAll()
        createdDirs.forEach { runCatching { it.deleteRecursively() } }
        createdDirs.clear()
    }

    private fun newTempDir(): File = createTempDirectory("spoopify_seek_test_").toFile().also {
        createdDirs.add(it)
    }

    private fun mockSeekUri(trackId: String, ext: String, gen: Long = 1L): Uri = mockk<Uri>(relaxed = true).also {
        every { it.scheme } returns SessionHttpRangeCache.SEEK_URI_SCHEME
        every { it.host } returns trackId
        every { it.path } returns ""
        every { it.getQueryParameter("ext") } returns ext
        every { it.toString() } returns "${SessionHttpRangeCache.SEEK_URI_SCHEME}://$trackId?ext=$ext&gen=$gen"
    }

    private fun buildCbrMp3(id3Size: Int, frameCount: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (id3Size >= 0) {
            val header = ByteArray(10)
            header[0] = 'I'.code.toByte()
            header[1] = 'D'.code.toByte()
            header[2] = '3'.code.toByte()
            header[3] = 3
            header[6] = ((id3Size ushr 21) and 0x7F).toByte()
            header[7] = ((id3Size ushr 14) and 0x7F).toByte()
            header[8] = ((id3Size ushr 7) and 0x7F).toByte()
            header[9] = (id3Size and 0x7F).toByte()
            out.write(header)
            if (id3Size > 0) out.write(ByteArray(id3Size))
        }
        // MPEG1 Layer III, 192 kbps, 44100 Hz, Stereo -> 626 bytes per frame
        val frame = ByteArray(626)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte()
        frame[2] = 0xB0.toByte()
        frame[3] = 0x00.toByte()
        for (i in 0 until frameCount) {
            frame[4] = (i and 0xFF).toByte()
            frame[5] = ((i ushr 8) and 0xFF).toByte()
            out.write(frame)
        }
        return out.toByteArray()
    }

    private fun buildXingMp3Header(
        id3Size: Int,
        totalFrames: Int,
        totalAudioBytes: Int,
        tocEntries: IntArray
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (id3Size >= 0) {
            val h = ByteArray(10)
            h[0] = 'I'.code.toByte()
            h[1] = 'D'.code.toByte()
            h[2] = '3'.code.toByte()
            h[3] = 3
            h[6] = ((id3Size ushr 21) and 0x7F).toByte()
            h[7] = ((id3Size ushr 14) and 0x7F).toByte()
            h[8] = ((id3Size ushr 7) and 0x7F).toByte()
            h[9] = (id3Size and 0x7F).toByte()
            out.write(h)
            if (id3Size > 0) out.write(ByteArray(id3Size))
        }
        // Frame 0: Xing VBR frame (626 bytes, MPEG1 Layer III Stereo -> sideInfo = 32 bytes -> Xing at +36)
        val xingFrame = ByteArray(626)
        xingFrame[0] = 0xFF.toByte()
        xingFrame[1] = 0xFB.toByte()
        xingFrame[2] = 0xB0.toByte()
        xingFrame[3] = 0x00.toByte()
        val xOff = 36
        xingFrame[xOff] = 'X'.code.toByte()
        xingFrame[xOff + 1] = 'i'.code.toByte()
        xingFrame[xOff + 2] = 'n'.code.toByte()
        xingFrame[xOff + 3] = 'g'.code.toByte()
        // Flags = 0x07 (frames + bytes + toc)
        xingFrame[xOff + 4] = 0
        xingFrame[xOff + 5] = 0
        xingFrame[xOff + 6] = 0
        xingFrame[xOff + 7] = 0x07
        // Total frames
        xingFrame[xOff + 8] = ((totalFrames ushr 24) and 0xFF).toByte()
        xingFrame[xOff + 9] = ((totalFrames ushr 16) and 0xFF).toByte()
        xingFrame[xOff + 10] = ((totalFrames ushr 8) and 0xFF).toByte()
        xingFrame[xOff + 11] = (totalFrames and 0xFF).toByte()
        // Total bytes
        xingFrame[xOff + 12] = ((totalAudioBytes ushr 24) and 0xFF).toByte()
        xingFrame[xOff + 13] = ((totalAudioBytes ushr 16) and 0xFF).toByte()
        xingFrame[xOff + 14] = ((totalAudioBytes ushr 8) and 0xFF).toByte()
        xingFrame[xOff + 15] = (totalAudioBytes and 0xFF).toByte()
        // 100 TOC bytes
        for (i in 0 until 100) {
            xingFrame[xOff + 16 + i] = (tocEntries[i] and 0xFF).toByte()
        }
        out.write(xingFrame)
        // Follow with a normal valid frame so two-consecutive-frame check confirms sync immediately
        val second = ByteArray(626)
        second[0] = 0xFF.toByte()
        second[1] = 0xFB.toByte()
        second[2] = 0xB0.toByte()
        second[3] = 0x00.toByte()
        out.write(second)
        return out.toByteArray()
    }

    @Test
    fun `Mp3SeekMapper handles ID3v2 skip, Xing VBR TOC non-linear mapping, and CBR alignment`() {
        // Skewed VBR TOC: first half uses lower bitrate (toc[50] = 64/256 = 25% of bytes, instead of linear 50%)
        val toc = IntArray(100) { idx ->
            if (idx <= 50) (idx * 64) / 50 else 64 + ((idx - 50) * 192) / 50
        }
        val id3Len = 16_384
        val audioBytes = 4_000_000
        val frames = 7660 // ~200.1s at 44100Hz / 1152 samples
        val header = buildXingMp3Header(id3Len, frames, audioBytes, toc)
        val totalLen = (id3Len + 10 + audioBytes).toLong()

        val parsed = Mp3SeekMapper.parseHeader(header, knownTotalBytes = totalLen)
        assertEquals(Mp3SeekMapper.VbrType.XING, parsed.vbrType)
        assertEquals(id3Len + 10L, parsed.firstFrameOffset)
        assertTrue("Expected duration ~200s, got ${parsed.durationMs}", parsed.durationMs in 195_000L..205_000L)

        // 50% time should map via toc[50] = 64/256 = 25% of audio payload past firstFrameOffset
        val midOffset = Mp3SeekMapper.mapTimeMsToByteOffset(
            seekInfo = parsed,
            targetMs = parsed.durationMs / 2L,
            knownTotalBytes = totalLen,
            knownDurationMs = parsed.durationMs
        )
        val expectedApprox = parsed.firstFrameOffset + (audioBytes * 64L / 256L)
        assertTrue(
            "Xing 50% seek ($midOffset) should match non-linear TOC (~$expectedApprox) and skip ID3v2",
            kotlin.math.abs(midOffset - expectedApprox) < 35_000L
        )

        // CBR header with ID3v2 skip & proportional sizing
        val cbrBytes = buildCbrMp3(id3Size = 8_192, frameCount = 120)
        val cbrParsed = Mp3SeekMapper.parseHeader(
            headerBytes = cbrBytes,
            knownTotalBytes = 4_808_202L,
            fallbackDurationMs = 200_000L
        )
        assertEquals(Mp3SeekMapper.VbrType.NONE, cbrParsed.vbrType)
        assertEquals(8_202L, cbrParsed.firstFrameOffset)
        assertEquals(192, cbrParsed.bitrateKbps)
        val cbrHalf = Mp3SeekMapper.mapTimeMsToByteOffset(cbrParsed, 100_000L, 4_808_202L, 200_000L)
        assertTrue("CBR half offset ($cbrHalf) should sit near ~2.4 MB past ID3", cbrHalf in 2_380_000L..2_430_000L)
    }

    @Test
    fun `Mp3SeekMapper findValidFrameSyncOffset skips mid-frame junk until 2 consecutive valid frames`() {
        val validFrames = buildCbrMp3(id3Size = -1, frameCount = 6)
        val junkPrefix = ByteArray(187) { 0x55 }
        // Inject one lone false-positive 0xFF 0xFB byte inside junk
        junkPrefix[40] = 0xFF.toByte()
        val combined = junkPrefix + validFrames

        val syncIdx = Mp3SeekMapper.findValidFrameSyncOffset(combined)
        assertEquals(187, syncIdx)
    }

    @Test
    fun `SparseByteRangeTracker merges adjacent ranges, finds gaps, and detects completion`() {
        val tracker = SparseByteRangeTracker()
        tracker.addRange(0L, 65_536L)
        tracker.addRange(1_000_000L, 131_072L)

        assertTrue(tracker.hasRange(0L, 65_536L))
        assertTrue(tracker.hasRange(1_050_000L, 10_000L))
        assertFalse(tracker.hasRange(65_536L, 1024L))
        assertEquals(65_536L, tracker.firstMissingOffset(0L, 1_500_000L))
        assertEquals(1_000_000L, tracker.nextDownloadedStartAfter(500_000L))

        tracker.addRange(65_536L, 1_000_000L - 65_536L)
        tracker.addRange(1_131_072L, 368_928L)
        assertTrue(tracker.isComplete(1_500_000L))
        assertEquals(1_500_000L, tracker.totalDownloadedBytes())
    }

    @Test
    fun `HttpRangeStreamFetcher fetchRangeWindow handles 206, 200 OK abort without full drain, and 416 EOF`() {
        val payload = buildCbrMp3(id3Size = 512, frameCount = 600) // ~376 KB
        val bodyBytesWrittenOn200 = AtomicInteger(0)
        val requestedRanges = CopyOnWriteArrayList<String>()

        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val force200 = AtomicBoolean(false)
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        rangeHeader?.let { requestedRanges.add(it) }
                        val out = BufferedOutputStream(s.getOutputStream())
                        if (force200.get()) {
                            out.write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray()
                            )
                            out.flush()
                            // Stream in small writes so client closing early prevents full download
                            var off = 0
                            while (off < payload.size) {
                                val step = minOf(8_192, payload.size - off)
                                val ok = runCatching {
                                    out.write(payload, off, step)
                                    out.flush()
                                }.isSuccess
                                if (!ok) break
                                bodyBytesWrittenOn200.addAndGet(step)
                                off += step
                                Thread.sleep(10)
                            }
                            return@use
                        }
                        val spec = rangeHeader?.removePrefix("bytes=")?.split('-')
                        val start = spec?.getOrNull(0)?.toIntOrNull() ?: 0
                        val rawEnd = spec?.getOrNull(1)?.toIntOrNull() ?: (payload.size - 1)
                        val end = minOf(rawEnd, payload.size - 1)
                        if (start >= payload.size || start > end) {
                            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.flush()
                            return@use
                        }
                        val sliceLen = (end - start) + 1
                        out.write(
                            ("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/mpeg\r\nContent-Length: $sliceLen\r\nContent-Range: bytes $start-$end/${payload.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray()
                        )
                        out.write(payload, start, sliceLen)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestFetchRangeServer").apply { isDaemon = true; start() }

        try {
            val fetcher = HttpRangeStreamFetcher(OkHttpClient(), readTimeoutSeconds = 5)
            val httpSpec = HttpRangeStreamFetcher.StreamHttpSpec(
                url = "http://127.0.0.1:${server.localPort}/song.mp3"
            )
            // 1. 206 Partial Content mid-track range fetch
            val res206 = fetcher.fetchRangeWindow(httpSpec, startOffset = 200_000L, requestedLength = 32_768L, cancelToken = AtomicBoolean(false))
            assertTrue(res206 is HttpRangeStreamFetcher.RangeWindowResult.RangeData)
            val data206 = res206 as HttpRangeStreamFetcher.RangeWindowResult.RangeData
            assertEquals(200_000L, data206.startOffset)
            assertEquals(payload.size.toLong(), data206.totalRemoteBytes)
            assertTrue(data206.isPartialResponse)
            assertArrayEquals(payload.copyOfRange(200_000, 232_768), data206.bytes)

            // 2. 416 Range Not Satisfiable beyond EOF -> clean EOF result
            val res416 = fetcher.fetchRangeWindow(httpSpec, startOffset = payload.size.toLong() + 5_000L, requestedLength = 16_384L, cancelToken = AtomicBoolean(false))
            assertTrue(res416 is HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof)
            assertEquals(payload.size.toLong(), (res416 as HttpRangeStreamFetcher.RangeWindowResult.RangeOutOfBoundsEof).totalRemoteBytes)

            // 3. Server ignores Range and responds 200 OK -> abort immediately without draining full body
            force200.set(true)
            val res200 = fetcher.fetchRangeWindow(httpSpec, startOffset = 150_000L, requestedLength = 32_768L, cancelToken = AtomicBoolean(false))
            assertTrue(res200 is HttpRangeStreamFetcher.RangeWindowResult.RangeNotSupported200Ok)
            Thread.sleep(80)
            assertTrue(
                "200 OK must abort immediately rather than downloading entire payload (${bodyBytesWrittenOn200.get()}/${payload.size})",
                bodyBytesWrittenOn200.get() < payload.size / 2
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun `unloaded seek fetches target range directly without waiting for earlier prefix ranges and survives completion`() {
        val payload = buildCbrMp3(id3Size = 2_048, frameCount = 2_500) // ~1.567 MB
        val requestedOffsets = CopyOnWriteArrayList<Long>()
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        val spec = rangeHeader?.removePrefix("bytes=")?.split('-')
                        val start = spec?.getOrNull(0)?.toIntOrNull() ?: 0
                        val rawEnd = spec?.getOrNull(1)?.toIntOrNull() ?: (payload.size - 1)
                        val end = minOf(rawEnd, payload.size - 1)
                        requestedOffsets.add(start.toLong())
                        val sliceLen = (end - start) + 1
                        val out = BufferedOutputStream(s.getOutputStream())
                        out.write(
                            ("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/mpeg\r\nContent-Length: $sliceLen\r\nContent-Range: bytes $start-$end/${payload.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray()
                        )
                        out.write(payload, start, sliceLen)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestSeekJumpServer").apply { isDaemon = true; start() }

        try {
            val dir = newTempDir()
            val localFile = File(dir, "unloaded_seek.mp3")
            // Seed ONLY first 32 KB on disk (far short of 75% ~ 1.17 MB)
            localFile.writeBytes(payload.copyOfRange(0, 32_768))

            val trackId = "track-unloaded-jump"
            GrowingDownloadRegistry.registerSession(
                trackId = trackId,
                sourceUrl = "http://127.0.0.1:${server.localPort}/track.mp3",
                title = "Seek Track",
                artist = "Tester",
                filePath = localFile.absolutePath,
                isStreamPlayback = true,
                bitrateKbps = 192,
                durationMs = 65_000L
            )
            // Initial stream status is clean user-facing "Loading..." (no internal "Preparing audio...")
            assertEquals("Loading...", GrowingDownloadRegistry.activeDownloads.value[trackId]?.statusMessage)

            val streamSpec = YtDlpDownloader.ExtractedStreamSpec(
                url = "http://127.0.0.1:${server.localPort}/track.mp3",
                ext = "mp3",
                codec = "mp3",
                contentLength = payload.size.toLong(),
                bitrateKbps = 192,
                durationMs = 65_000L
            )
            GrowingDownloadRegistry.attachStreamSpec(trackId, streamSpec, OkHttpClient())
            val cache = GrowingDownloadRegistry.getOrCreateRangeCache(trackId)!!

            // Seek to ~75% (~48.7s -> ~1.17 MB) while disk only has 32 KB
            val ok = cache.prepareForSeek(requestedMs = 48_750L, durationMs = 65_000L, cancelToken = AtomicBoolean(false))
            assertTrue(ok)
            assertNotNull(cache.parsedMp3SeekInfo)

            // Assert HTTP server was ONLY asked for header + ~1.17 MB grid chunk, NEVER intermediate [65KB..900KB) chunks!
            assertTrue(
                "Expected jump straight past 900 KB without downloading prefix gaps; requested=$requestedOffsets",
                requestedOffsets.any { it >= 900_000L } && requestedOffsets.none { it in 100_000L..850_000L }
            )

            // Activate range seek -> playable horizon unlocks cleanly for full seekbar
            GrowingDownloadRegistry.activateRangeSeek(trackId)
            assertNull(GrowingDownloadRegistry.getPlayableHorizonMs(trackId, localFile.absolutePath, 0L, 65_000L))

            // Consume target seek offset via RangeCachedHttpDataSource
            val targetByte = Mp3SeekMapper.mapTimeMsToByteOffset(
                cache.parsedMp3SeekInfo!!,
                targetMs = 48_750L,
                knownTotalBytes = payload.size.toLong(),
                knownDurationMs = 65_000L
            )
            val ds = RangeCachedHttpDataSource()
            val openedLen = ds.open(DataSpec.Builder().setUri(mockSeekUri(trackId, "mp3")).setPosition(targetByte).build())
            assertEquals(payload.size.toLong() - targetByte, openedLen)
            val readBuf = ByteArray(1024)
            var totalGot = 0
            while (totalGot < readBuf.size) {
                val n = ds.read(readBuf, totalGot, readBuf.size - totalGot)
                if (n <= 0) break
                totalGot += n
            }
            assertEquals(1024, totalGot)
            assertArrayEquals(payload.copyOfRange(targetByte.toInt(), targetByte.toInt() + 1024), readBuf)
            ds.close()

            // Verify retained seek cache STILL serves reads even after background download marks completed!
            GrowingDownloadRegistry.markCompleted(trackId, localFile.absolutePath)
            val dsAfterComplete = RangeCachedHttpDataSource()
            dsAfterComplete.open(DataSpec.Builder().setUri(mockSeekUri(trackId, "mp3")).setPosition(targetByte).build())
            val afterBuf = ByteArray(512)
            assertTrue(dsAfterComplete.read(afterBuf, 0, 512) > 0)
            dsAfterComplete.close()
        } finally {
            server.close()
        }
    }

    @Test
    fun `rapid superseded seek cancels stalled HTTP request cleanly and pinned container header stays cached`() {
        val payload = ByteArray(1_024 * 1024) { idx -> (idx % 251).toByte() }
        val req1Started = CountDownLatch(1)
        val req1Gate = CountDownLatch(1)
        val headerRequestCount = AtomicInteger(0)

        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        val start = rangeHeader?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                        if (start == 0) headerRequestCount.incrementAndGet()
                        // Gate specifically mid-track seek at ~300 KB (simulating slow first scrub)
                        if (start in 200_000..400_000) {
                            req1Started.countDown()
                            req1Gate.await(10, TimeUnit.SECONDS)
                        }
                        val rawEnd = rangeHeader?.removePrefix("bytes=")?.substringAfter('-')?.toIntOrNull() ?: (payload.size - 1)
                        val end = minOf(rawEnd, payload.size - 1)
                        val len = (end - start) + 1
                        val out = BufferedOutputStream(s.getOutputStream())
                        out.write(
                            ("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/webm\r\nContent-Length: $len\r\nContent-Range: bytes $start-$end/${payload.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray()
                        )
                        out.write(payload, start, len)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestRapidCancelServer").apply { isDaemon = true; start() }

        try {
            val spec = YtDlpDownloader.ExtractedStreamSpec(
                url = "http://127.0.0.1:${server.localPort}/audio.webm",
                ext = "webm",
                codec = "opus",
                contentLength = payload.size.toLong(),
                bitrateKbps = 128,
                durationMs = 100_000L
            )
            // Small LRU max cache (256 KB) to verify pinned header block at offset 0 is NEVER evicted!
            val cache = SessionHttpRangeCache(
                trackId = "rapid-webm",
                streamSpec = spec,
                httpClient = OkHttpClient(),
                chunkSizeBytes = 65_536L,
                maxCachedBytes = 256 * 1024L
            )

            // Pre-warm header + seek 1 (hits gated ~300 KB probe), then cancel rapidly!
            val cancel1 = AtomicBoolean(false)
            val done1 = CountDownLatch(1)
            val result1 = AtomicBoolean(true)
            Thread {
                result1.set(
                    runCatching {
                        cache.prepareForSeek(requestedMs = 30_000L, durationMs = 100_000L, cancelToken = cancel1)
                    }.getOrDefault(false)
                )
                done1.countDown()
            }.start()

            assertTrue("Expected stalled seek 1 to start", req1Started.await(3, TimeUnit.SECONDS))
            val cancelStartMs = System.currentTimeMillis()
            cancel1.set(true)
            cache.cancelActiveRequests()
            assertTrue("Superseded seek 1 must cancel quickly", done1.await(2, TimeUnit.SECONDS))
            assertFalse(result1.get())
            assertTrue("Cancel latency too slow (${System.currentTimeMillis() - cancelStartMs} ms)", System.currentTimeMillis() - cancelStartMs < 1500L)

            // Unblock thread 1 in mock server after verifying cancel happened immediately
            req1Gate.countDown()

            // Immediately issue Seek 2 to ~80% (~800 KB) and multiple LRU fills
            assertTrue(cache.prepareForSeek(requestedMs = 80_000L, durationMs = 100_000L, cancelToken = AtomicBoolean(false)))
            val headReqsBeforeLruEviction = headerRequestCount.get()
            val buf = ByteArray(1024)
            assertEquals(1024, cache.readAt(500_000L, buf, 0, 1024, AtomicBoolean(false)))
            assertEquals(1024, cache.readAt(600_000L, buf, 0, 1024, AtomicBoolean(false)))
            assertEquals(1024, cache.readAt(700_000L, buf, 0, 1024, AtomicBoolean(false)))
            // Re-reading header [0..1024) must STILL hit pinned cache (no extra HTTP request to offset 0!)
            assertEquals(1024, cache.readAt(0L, buf, 0, 1024, AtomicBoolean(false)))
            assertArrayEquals(payload.copyOfRange(0, 1024), buf)
            assertEquals(headReqsBeforeLruEviction, headerRequestCount.get())
        } finally {
            req1Gate.countDown()
            server.close()
        }
    }

    @Test
    fun `HttpRangeStreamFetcher streamToSink recovers mid-stream from 403 via onHttpAuthRefresh without losing bytes`() {
        val payload = ByteArray(400_000) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }
        val cutoffBytes = 128_000
        val refreshCount = AtomicInteger(0)
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        val path = reqLine.substringAfter(' ').substringBefore(' ')
                        val start = rangeHeader?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                        val rawEnd = rangeHeader?.removePrefix("bytes=")?.substringAfter('-')?.toIntOrNull() ?: (payload.size - 1)
                        val end = minOf(rawEnd, payload.size - 1)
                        val out = BufferedOutputStream(s.getOutputStream())
                        if (path.startsWith("/expired") && start >= cutoffBytes) {
                            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            out.flush()
                            return@use
                        }
                        val len = (end - start) + 1
                        out.write(
                            ("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/mpeg\r\nContent-Length: $len\r\nContent-Range: bytes $start-$end/${payload.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray()
                        )
                        out.write(payload, start, len)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestMidStream403Server").apply { isDaemon = true; start() }

        try {
            val fetcher = HttpRangeStreamFetcher(
                httpClient = OkHttpClient(),
                firstChunkSizeBytes = 64_000L,
                chunkSizeBytes = 64_000L
            )
            val sink = ByteArrayOutputStream()
            val result = fetcher.streamToSink(
                spec = HttpRangeStreamFetcher.StreamHttpSpec(
                    url = "http://127.0.0.1:${server.localPort}/expired.mp3",
                    contentLength = payload.size.toLong()
                ),
                cancelToken = AtomicBoolean(false),
                onHttpAuthRefresh = { failedOffset, _ ->
                    assertEquals(cutoffBytes.toLong(), failedOffset)
                    refreshCount.incrementAndGet()
                    HttpRangeStreamFetcher.StreamHttpSpec(
                        url = "http://127.0.0.1:${server.localPort}/fresh.mp3",
                        contentLength = payload.size.toLong()
                    )
                },
                writeChunk = { buf, off, len -> sink.write(buf, off, len) }
            )
            assertEquals(1, refreshCount.get())
            assertEquals(payload.size.toLong(), result.totalBytesDownloaded)
            assertArrayEquals(payload, sink.toByteArray())
        } finally {
            server.close()
        }
    }

    @Test
    fun `SessionHttpRangeCache recovers from 403 on unloaded seek via onSpecAuthRefresh`() {
        val payload = ByteArray(1_000_000) { idx -> ((idx * 19 + 7) and 0xFF).toByte() }
        val refreshCount = AtomicInteger(0)
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        val path = reqLine.substringAfter(' ').substringBefore(' ')
                        val start = rangeHeader?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                        val rawEnd = rangeHeader?.removePrefix("bytes=")?.substringAfter('-')?.toIntOrNull() ?: (payload.size - 1)
                        val end = minOf(rawEnd, payload.size - 1)
                        val out = BufferedOutputStream(s.getOutputStream())
                        if (path.startsWith("/expired") && start >= 128_000) {
                            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            out.flush()
                            return@use
                        }
                        val len = (end - start) + 1
                        out.write(
                            ("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/webm\r\nContent-Length: $len\r\nContent-Range: bytes $start-$end/${payload.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray()
                        )
                        out.write(payload, start, len)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestSeek403Server").apply { isDaemon = true; start() }

        try {
            val cache = SessionHttpRangeCache(
                trackId = "seek-403-webm",
                streamSpec = YtDlpDownloader.ExtractedStreamSpec(
                    url = "http://127.0.0.1:${server.localPort}/expired.webm",
                    ext = "webm",
                    codec = "opus",
                    contentLength = payload.size.toLong(),
                    bitrateKbps = 128,
                    durationMs = 100_000L
                ),
                httpClient = OkHttpClient(),
                chunkSizeBytes = 65_536L,
                onSpecAuthRefresh = { _ ->
                    refreshCount.incrementAndGet()
                    YtDlpDownloader.ExtractedStreamSpec(
                        url = "http://127.0.0.1:${server.localPort}/fresh.webm",
                        ext = "webm",
                        codec = "opus",
                        contentLength = payload.size.toLong(),
                        bitrateKbps = 128,
                        durationMs = 100_000L
                    )
                }
            )

            assertTrue(cache.prepareForSeek(requestedMs = 80_000L, durationMs = 100_000L, cancelToken = AtomicBoolean(false)))
            assertEquals(1, refreshCount.get())
            val readBuf = ByteArray(2048)
            assertEquals(2048, cache.readAt(800_000L, readBuf, 0, 2048, AtomicBoolean(false)))
            assertArrayEquals(payload.copyOfRange(800_000, 802_048), readBuf)
        } finally {
            server.close()
        }
    }
}
