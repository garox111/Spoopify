package com.spoopify.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.GrowingFileDataSource
import com.spoopify.music.audio.Mp3FrameValidator
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.HttpRangeStreamFetcher
import com.spoopify.music.importer.YtDlpDownloader
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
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
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory

@UnstableApi
class ProgressiveStreamingArchitectureTest {

    private val createdDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        GrowingDownloadRegistry.cancelAll()
        createdDirs.forEach { runCatching { it.deleteRecursively() } }
        createdDirs.clear()
    }

    private fun newTempDir(): File = createTempDirectory("spoopify_prog_test_").toFile().also {
        createdDirs.add(it)
    }

    private fun mockFileUri(file: File): Uri = mockk<Uri>(relaxed = true).also {
        every { it.path } returns file.absolutePath
        every { it.scheme } returns "file"
        every { it.toString() } returns "file://${file.absolutePath}"
    }

    /**
     * Generates a synthetically valid ID3v2.3 + MPEG1 Layer III CBR 192 kbps MP3 byte stream.
     * Frame header: 0xFF 0xFB 0xB0 0x00 -> MPEG1 (3), Layer III (1), 192 kbps (idx 11), 44100 Hz (0) -> 626 bytes/frame.
     */
    private fun buildValidMp3Payload(id3PaddingBytes: Int, frameCount: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (id3PaddingBytes >= 0) {
            val tagSize = id3PaddingBytes
            val header = ByteArray(10)
            header[0] = 'I'.code.toByte()
            header[1] = 'D'.code.toByte()
            header[2] = '3'.code.toByte()
            header[3] = 3
            header[4] = 0
            header[5] = 0
            header[6] = ((tagSize ushr 21) and 0x7F).toByte()
            header[7] = ((tagSize ushr 14) and 0x7F).toByte()
            header[8] = ((tagSize ushr 7) and 0x7F).toByte()
            header[9] = (tagSize and 0x7F).toByte()
            out.write(header)
            if (tagSize > 0) {
                out.write(ByteArray(tagSize) { 0x00 })
            }
        }
        val frameSize = 626
        val frame = ByteArray(frameSize)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte()
        frame[2] = 0xB0.toByte()
        frame[3] = 0x00.toByte()
        for (idx in 0 until frameCount) {
            frame[4] = (idx and 0xFF).toByte()
            frame[5] = ((idx ushr 8) and 0xFF).toByte()
            out.write(frame)
        }
        return out.toByteArray()
    }

    private fun startRangeServer(
        payload: ByteArray,
        contentType: String = "audio/mpeg",
        forceRangeUnsupported: Boolean = false,
        dropAfterBytesOnRequestNumber: Pair<Int, Int>? = null, // (requestIndex 1-based, dropAfterBytes)
        holdRequestFromTwoLatch: CountDownLatch? = null
    ): Pair<ServerSocket, Thread> {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val reqCounter = AtomicInteger(0)
        val thread = Thread({
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    socket.use sock@{ s ->
                        val reqIdx = reqCounter.incrementAndGet()
                        val reader = s.getInputStream().bufferedReader()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        if (reqIdx >= 2 && holdRequestFromTwoLatch != null) {
                            holdRequestFromTwoLatch.await(15, TimeUnit.SECONDS)
                        }
                        val out = BufferedOutputStream(s.getOutputStream())
                        if (!forceRangeUnsupported && rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                            val spec = rangeHeader.removePrefix("bytes=").split('-')
                            val start = spec.getOrNull(0)?.toLongOrNull()?.toInt() ?: 0
                            val rawEnd = spec.getOrNull(1)?.toLongOrNull()?.toInt() ?: (payload.size - 1)
                            val end = minOf(rawEnd, payload.size - 1)
                            if (start >= payload.size || start > end) {
                                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.flush()
                                return@sock
                            }
                            val sliceLen = (end - start) + 1
                            val headers = "HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Type: $contentType\r\n" +
                                "Content-Length: $sliceLen\r\n" +
                                "Content-Range: bytes $start-$end/${payload.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            out.write(headers.toByteArray())
                            val limit = if (dropAfterBytesOnRequestNumber != null && dropAfterBytesOnRequestNumber.first == reqIdx) {
                                minOf(sliceLen, dropAfterBytesOnRequestNumber.second)
                            } else {
                                sliceLen
                            }
                            out.write(payload, start, limit)
                            out.flush()
                        } else {
                            val headers = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: $contentType\r\n" +
                                "Content-Length: ${payload.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            out.write(headers.toByteArray())
                            val limit = if (dropAfterBytesOnRequestNumber != null && dropAfterBytesOnRequestNumber.first == reqIdx) {
                                minOf(payload.size, dropAfterBytesOnRequestNumber.second)
                            } else {
                                payload.size
                            }
                            out.write(payload, 0, limit)
                            out.flush()
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestRangeServer").apply { isDaemon = true; start() }
        return server to thread
    }

    @Test
    fun `Mp3FrameValidator skips ID3v2 header size and verifies MPEG frames before playback`() {
        val dir = newTempDir()
        // Case 1: File containing ONLY a large 24 KB ID3v2 header (e.g., album art) + 1 KB incomplete audio
        val id3OnlyFile = File(dir, "id3_only.mp3")
        val fullValid = buildValidMp3Payload(id3PaddingBytes = 24_000, frameCount = 40)
        id3OnlyFile.writeBytes(fullValid.copyOfRange(0, 24_010 + 1_024))
        assertEquals(24_010L, Mp3FrameValidator.parseId3v2HeaderSize(id3OnlyFile))
        assertTrue(Mp3FrameValidator.hasId3Header(id3OnlyFile))
        assertFalse("Must not mark ready when ID3 + audio < 8 KB audio", Mp3FrameValidator.hasValidMp3Start(id3OnlyFile, 8_192L))

        // Case 2: HTML error payload disguised as .mp3 must fail validation cleanly
        val htmlJunk = File(dir, "html.mp3")
        htmlJunk.writeBytes(("<html><body>403 Forbidden</body></html>" + " ".repeat(20_000)).toByteArray())
        assertFalse(Mp3FrameValidator.hasValidMp3Start(htmlJunk, 8_192L))

        // Case 3: Complete ID3v2 + valid consecutive MPEG frames >= 8 KB past header passes
        val readyFile = File(dir, "ready.mp3")
        readyFile.writeBytes(fullValid)
        assertTrue(Mp3FrameValidator.hasValidMp3Start(readyFile, 8_192L))
    }

    @Test
    fun `HttpRangeStreamFetcher downloads in chunked ranges and recovers seamlessly from dropped socket stall`() {
        val payload = buildValidMp3Payload(id3PaddingBytes = 512, frameCount = 600) // ~376 KB
        val (server, _) = startRangeServer(
            payload = payload,
            dropAfterBytesOnRequestNumber = 2 to 16_384 // chunk 2 drops abruptly after 16 KB
        )
        try {
            val fetcher = HttpRangeStreamFetcher(
                httpClient = OkHttpClient(),
                chunkSizeBytes = 128_000L,
                readTimeoutSeconds = 5,
                maxRetriesPerChunk = 4,
                sleepFn = {}
            )
            val collected = ByteArrayOutputStream()
            val progressEvents = mutableListOf<HttpRangeStreamFetcher.FetchProgress>()
            val result = fetcher.streamToSink(
                spec = HttpRangeStreamFetcher.StreamHttpSpec(url = "http://127.0.0.1:${server.localPort}/song.mp3"),
                cancelToken = AtomicBoolean(false),
                onProgress = { progressEvents.add(it) }
            ) { buf, off, len ->
                collected.write(buf, off, len)
            }

            assertArrayEquals("Recovered stream must be byte-identical", payload, collected.toByteArray())
            assertEquals(payload.size.toLong(), result.totalBytesDownloaded)
            assertEquals(payload.size.toLong(), result.totalRemoteBytes)
            assertTrue("Should record recovery retry after mid-chunk drop", result.retryCount >= 1)
            assertNotNull(result.lastRetryReason)
            assertTrue(progressEvents.isNotEmpty())
        } finally {
            server.close()
        }
    }

    @Test
    fun `HttpRangeStreamFetcher handles non-range 200 OK servers and skips duplicate bytes on reconnect`() {
        val payload = buildValidMp3Payload(id3PaddingBytes = 128, frameCount = 300) // ~188 KB
        val (server, _) = startRangeServer(
            payload = payload,
            forceRangeUnsupported = true,
            dropAfterBytesOnRequestNumber = 1 to 65_536
        )
        try {
            val fetcher = HttpRangeStreamFetcher(
                httpClient = OkHttpClient(),
                chunkSizeBytes = 65_536L,
                readTimeoutSeconds = 5,
                maxRetriesPerChunk = 3,
                sleepFn = {}
            )
            val out = ByteArrayOutputStream()
            val result = fetcher.streamToSink(
                spec = HttpRangeStreamFetcher.StreamHttpSpec(url = "http://127.0.0.1:${server.localPort}/direct.mp3"),
                cancelToken = AtomicBoolean(false)
            ) { buf, off, len ->
                out.write(buf, off, len)
            }
            assertArrayEquals(payload, out.toByteArray())
            assertEquals(payload.size.toLong(), result.totalBytesDownloaded)
            assertTrue(result.retryCount >= 1)
        } finally {
            server.close()
        }
    }

    @Test
    fun `streamAndDownload starts direct progressive playback immediately while download continues concurrently`() = runTest {
        val dir = newTempDir()
        val outFile = File(dir, "track_prog_s1.mp3")
        val payload = buildValidMp3Payload(id3PaddingBytes = 512, frameCount = 900) // ~564 KB (> 2 chunks of 256 KB)
        val serverHoldLatch = CountDownLatch(1)
        val (server, _) = startRangeServer(
            payload = payload,
            holdRequestFromTwoLatch = serverHoldLatch
        )

        val outUri = mockFileUri(outFile)
        val sourceUrl = "http://127.0.0.1:${server.localPort}/track.mp3"
        val session = GrowingDownloadRegistry.registerSession(
            trackId = "prog-1",
            sourceUrl = sourceUrl,
            title = "Progressive Direct",
            artist = "Tester",
            filePath = outFile.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 24_000L
        )

        val readyLatch = CountDownLatch(1)
        val completeLatch = CountDownLatch(1)
        val completedResult = AtomicReference<YtDlpDownloader.DownloadResult?>(null)
        val errorRef = AtomicReference<Throwable?>(null)

        try {
            val dl = YtDlpDownloader(executor = object : YtDlpDownloader.YtDlpExecutor {
                override suspend fun ensureReady() = Result.success(Unit)
                override fun ffmpegLocation(): String? = null
                override fun execute(
                    target: String,
                    options: List<Pair<String, String?>>,
                    processId: String?,
                    cancelToken: AtomicBoolean?,
                    onLine: ((Float, String) -> Unit)?
                ) = YtDlpDownloader.ExecutionOutput(0, "", "")

                override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean) =
                    throw UnsupportedOperationException("Direct HTTP path used")
            })

            dl.streamAndDownload(
                urlOrQuery = sourceUrl,
                outputFile = outFile,
                cancelToken = session.isCancelled,
                knownTitle = "Progressive Direct",
                knownArtist = "Tester",
                knownDurationMs = 24_000L,
                progressCallback = { state, msg, prog ->
                    GrowingDownloadRegistry.updateProgress(session.trackId, state, prog, msg, outFile.length())
                },
                onReadyToPlay = {
                    GrowingDownloadRegistry.recordFirstAudioStarted(session.trackId)
                    readyLatch.countDown()
                },
                onComplete = { res ->
                    GrowingDownloadRegistry.markCompleted(session.trackId, res.audioFile.absolutePath)
                    completedResult.set(res)
                    completeLatch.countDown()
                },
                onError = { err ->
                    errorRef.set(err)
                    completeLatch.countDown()
                }
            )

            // 1. Playback MUST trigger BEFORE chunk 2 finishes (Request 2 is STILL gated by serverHoldLatch!)
            assertTrue("Expected onReadyToPlay while chunk 2 is held", readyLatch.await(3, TimeUnit.SECONDS))
            val bytesAtReady = outFile.length()
            assertTrue(
                "Ready signaled cleanly before full 564 KB download: bytes=$bytesAtReady",
                bytesAtReady in 8_192L until payload.size.toLong()
            )

            // 2. Consume beginning via GrowingFileDataSource while Request 2 is still held
            val ds = GrowingFileDataSource()
            val openedLen = ds.open(DataSpec.Builder().setUri(outUri).setPosition(0L).build())
            assertEquals(C.LENGTH_UNSET.toLong(), openedLen)
            val headBuf = ByteArray(1024)
            assertEquals(1024, ds.read(headBuf, 0, headBuf.size))
            assertArrayEquals(payload.copyOfRange(0, 1024), headBuf)
            ds.close()

            // 3. Seek inside already-written portion opens immediately without waiting for release
            val seekWithinDs = GrowingFileDataSource()
            seekWithinDs.open(DataSpec.Builder().setUri(outUri).setPosition(4096L).build())
            val midBuf = ByteArray(512)
            assertEquals(512, seekWithinDs.read(midBuf, 0, midBuf.size))
            assertArrayEquals(payload.copyOfRange(4096, 4608), midBuf)
            seekWithinDs.close()

            // 4. Seek BEYOND current written frontier (offset 400 KB while <= 262 KB is on disk)
            val targetOffset = 400_000L
            assertTrue("Expected written bytes < 400 KB while chunk 2 held, got ${outFile.length()}", outFile.length() < targetOffset)
            val seekBeyondDs = GrowingFileDataSource()
            val openStartMs = System.currentTimeMillis()
            assertEquals(C.LENGTH_UNSET.toLong(), seekBeyondDs.open(DataSpec.Builder().setUri(outUri).setPosition(targetOffset).build()))
            val openElapsedMs = System.currentTimeMillis() - openStartMs
            assertTrue("Seek open past frontier must not block ($openElapsedMs ms)", openElapsedMs < 500L)

            val readBeyondResult = AtomicReference<ByteArray?>(null)
            val readLatch = CountDownLatch(1)
            Thread {
                val b = ByteArray(512)
                var got = 0
                while (got < b.size) {
                    val r = seekBeyondDs.read(b, got, b.size - got)
                    if (r <= 0) break
                    got += r
                }
                readBeyondResult.set(b.copyOfRange(0, got))
                readLatch.countDown()
            }.start()

            Thread.sleep(60)
            serverHoldLatch.countDown() // Unblock chunks 2 & 3!

            assertTrue("Seek read beyond buffer should resume as data arrives", readLatch.await(4, TimeUnit.SECONDS))
            assertArrayEquals(payload.copyOfRange(targetOffset.toInt(), targetOffset.toInt() + 512), readBeyondResult.get())
            seekBeyondDs.close()

            assertTrue(completeLatch.await(4, TimeUnit.SECONDS))
            assertNull(errorRef.get())
            assertArrayEquals(payload, completedResult.get()!!.audioFile.readBytes())
            val diag = GrowingDownloadRegistry.getDiagnostics(session.trackId)
            assertNotNull(diag?.timeToFirstAudioMs)
            assertEquals(payload.size.toLong(), diag?.bytesWrittenToSource)
        } finally {
            serverHoldLatch.countDown()
            server.close()
        }
    }

    @Test
    fun `streamAndDownload supports non-MP3 extracted stream through progressive FFmpeg pipe before completion`() = runTest {
        val dir = newTempDir()
        val outFile = File(dir, "pipe_track.mp3")
        val rawOpusLikeInput = ByteArray(350_000) { (it % 251).toByte() } // > 256 KB so Request 2 hits latch
        val encodedMp3Output = buildValidMp3Payload(id3PaddingBytes = 256, frameCount = 120) // ~75 KB

        val holdLatch = CountDownLatch(1)
        val (server, _) = startRangeServer(
            payload = rawOpusLikeInput,
            contentType = "audio/webm",
            holdRequestFromTwoLatch = holdLatch
        )

        val stdinFromFetcher = PipedOutputStream()
        val stdinSink = PipedInputStream(stdinFromFetcher, 65_536)
        val stdoutPipeOut = PipedOutputStream()
        val stdoutToReader = PipedInputStream(stdoutPipeOut, 65_536)
        val procFinished = CountDownLatch(1)
        val exitCode = AtomicInteger(0)

        Thread {
            try {
                val buf = ByteArray(8192)
                var totalIn = 0
                var emittedFirstPart = false
                while (true) {
                    val r = stdinSink.read(buf)
                    if (r == -1) break
                    totalIn += r
                    if (!emittedFirstPart && totalIn >= 16_384) {
                        emittedFirstPart = true
                        stdoutPipeOut.write(encodedMp3Output, 0, 32_000)
                        stdoutPipeOut.flush()
                    }
                }
                if (!emittedFirstPart) {
                    stdoutPipeOut.write(encodedMp3Output, 0, 32_000)
                }
                stdoutPipeOut.write(encodedMp3Output, 32_000, encodedMp3Output.size - 32_000)
                stdoutPipeOut.flush()
            } catch (_: Throwable) {
                exitCode.set(1)
            } finally {
                runCatching { stdoutPipeOut.close() }
                runCatching { stdinSink.close() }
                procFinished.countDown()
            }
        }.start()

        val fakeProc = object : Process() {
            override fun getOutputStream(): OutputStream = stdinFromFetcher
            override fun getInputStream(): InputStream = stdoutToReader
            override fun getErrorStream(): InputStream = InputStream.nullInputStream()
            override fun waitFor(): Int {
                procFinished.await(5, TimeUnit.SECONDS)
                return exitCode.get()
            }
            override fun exitValue(): Int = if (procFinished.count == 0L) exitCode.get() else throw IllegalThreadStateException()
            override fun destroy() {
                runCatching { stdinSink.close() }
                runCatching { stdoutPipeOut.close() }
            }
        }

        val session = GrowingDownloadRegistry.registerSession(
            trackId = "pipe-1",
            sourceUrl = "https://www.youtube.com/watch?v=pipe1234567",
            title = "Pipe Song",
            artist = "Artist",
            filePath = outFile.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 60_000L
        )

        val readyLatch = CountDownLatch(1)
        val completeLatch = CountDownLatch(1)
        val resRef = AtomicReference<YtDlpDownloader.DownloadResult?>(null)

        try {
            val dl = YtDlpDownloader(executor = object : YtDlpDownloader.YtDlpExecutor {
                override suspend fun ensureReady() = Result.success(Unit)
                override fun ffmpegLocation(): String? = "/system/libffmpeg.so"
                override fun execute(
                    target: String,
                    options: List<Pair<String, String?>>,
                    processId: String?,
                    cancelToken: AtomicBoolean?,
                    onLine: ((Float, String) -> Unit)?
                ) = YtDlpDownloader.ExecutionOutput(0, "", "")

                override fun extractStreamSpec(target: String, lowData: Boolean, cancelToken: AtomicBoolean) =
                    YtDlpDownloader.ExtractedStreamSpec(
                        url = "http://127.0.0.1:${server.localPort}/audio.webm",
                        ext = "webm",
                        codec = "opus",
                        protocol = "https",
                        contentLength = rawOpusLikeInput.size.toLong(),
                        bitrateKbps = 160
                    )

                override fun startFfmpegPipe(
                    inputExt: String,
                    bitrateKbps: Int,
                    durationMs: Long,
                    cancelToken: AtomicBoolean
                ) = YtDlpDownloader.FfmpegPipeProcess(
                    process = fakeProc,
                    inputStream = stdinFromFetcher,
                    outputStream = stdoutToReader
                )

                override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean) =
                    throw UnsupportedOperationException("Should use HTTP+FFmpeg pipe")
            })

            dl.streamAndDownload(
                urlOrQuery = "https://www.youtube.com/watch?v=pipe1234567",
                outputFile = outFile,
                cancelToken = session.isCancelled,
                knownTitle = "Pipe Song",
                knownArtist = "Artist",
                knownDurationMs = 60_000L,
                onReadyToPlay = { readyLatch.countDown() },
                onComplete = {
                    resRef.set(it)
                    GrowingDownloadRegistry.markCompleted(session.trackId, it.audioFile.absolutePath)
                    completeLatch.countDown()
                }
            )

            assertTrue("Expected FFmpeg pipe progressive ready signal before chunk 2 begins", readyLatch.await(3, TimeUnit.SECONDS))
            assertTrue(outFile.length() in 8_192L until encodedMp3Output.size.toLong())

            holdLatch.countDown()
            assertTrue(completeLatch.await(4, TimeUnit.SECONDS))
            assertNotNull(resRef.get())
            assertFalse(resRef.get()!!.replacedByFallback)
            assertArrayEquals(encodedMp3Output, resRef.get()!!.audioFile.readBytes())
            val diag = GrowingDownloadRegistry.getDiagnostics(session.trackId)!!
            assertTrue(diag.ffmpegInputBytes > 0L)
            assertEquals(encodedMp3Output.size.toLong(), diag.ffmpegOutputBytes)
        } finally {
            holdLatch.countDown()
            server.close()
        }
    }

    @Test
    fun `parseExtractedStreamJson parses yt-dlp metadata accurately and skips HLS manifests`() {
        val webmJson = """
            {"title":"Test Song","uploader":"Creator","duration":184.5,"url":"https://rr1.example.com/videoplayback?mime=audio/webm","ext":"webm","acodec":"opus","protocol":"https","filesize":3456789,"abr":132.4,"http_headers":{"User-Agent":"UA/1.0"}}
        """.trim()
        val parsed = YtDlpDownloader.parseExtractedStreamJson(webmJson)
        assertNotNull(parsed)
        assertEquals("https://rr1.example.com/videoplayback?mime=audio/webm", parsed!!.url)
        assertEquals("webm", parsed.ext)
        assertEquals("opus", parsed.codec)
        assertEquals(3_456_789L, parsed.contentLength)
        assertEquals(184_500L, parsed.durationMs)
        assertEquals("UA/1.0", parsed.headers["User-Agent"])

        val hlsJson = """
            {"url":"https://manifest.example.com/index.m3u8","ext":"mp4","protocol":"m3u8_native"}
        """.trim()
        assertNull("HLS streams should fall back to yt-dlp pipeline", YtDlpDownloader.parseExtractedStreamJson(hlsJson))
    }

    @Test
    fun `rapid track switching with shared trackId does not delete newer session file or state`() {
        val dir = newTempDir()
        val oldFile = File(dir, "same_id_s1.mp3").apply { writeBytes(ByteArray(8192)) }
        val newFile = File(dir, "same_id_s2.mp3").apply { writeBytes(ByteArray(8192)) }

        val s1 = GrowingDownloadRegistry.registerSession(
            trackId = "same_id",
            sourceUrl = "https://www.youtube.com/watch?v=111",
            title = "Song",
            artist = "Artist",
            filePath = oldFile.absolutePath,
            isStreamPlayback = true
        )
        val s2 = GrowingDownloadRegistry.registerSession(
            trackId = "same_id",
            sourceUrl = "https://www.youtube.com/watch?v=111",
            title = "Song",
            artist = "Artist",
            filePath = newFile.absolutePath,
            isStreamPlayback = true
        )

        GrowingDownloadRegistry.markCompleted("same_id", newFile.absolutePath)
        assertFalse(s2.isFailed.get())
        assertTrue(newFile.exists())
        s1.isCancelled.set(true)
        assertTrue(newFile.exists())

        val completedTrack = Track(
            id = "same_id",
            title = "Song",
            artist = "Artist",
            album = "Online",
            durationMs = 120_000L,
            filePath = newFile.absolutePath,
            downloadStatus = DownloadStatus.COMPLETED
        )
        assertTrue(completedTrack.isLocalAudioReady(isActivelyDownloading = false))
    }

    @Test
    fun `downloadAudio includes socket-timeout chunk-size and retry resilience flags`() = runTest {
        val dir = newTempDir()
        var recordedOpts: List<Pair<String, String?>> = emptyList()
        val exec = object : YtDlpDownloader.YtDlpExecutor {
            override suspend fun ensureReady() = Result.success(Unit)
            override fun ffmpegLocation(): String = "/system/libffmpeg.so"
            override fun execute(
                target: String,
                options: List<Pair<String, String?>>,
                processId: String?,
                cancelToken: AtomicBoolean?,
                onLine: ((Float, String) -> Unit)?
            ): YtDlpDownloader.ExecutionOutput {
                recordedOpts = options
                val outOpt = options.first { it.first == "-o" }.second!!
                File(outOpt.replace("%(ext)s", "mp3")).writeBytes(buildValidMp3Payload(128, 30))
                return YtDlpDownloader.ExecutionOutput(0, "", "")
            }

            override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean) =
                throw UnsupportedOperationException()
        }

        val dl = YtDlpDownloader(executor = exec)
        val res = dl.downloadAudio(
            urlOrQuery = "https://www.youtube.com/watch?v=resilient1",
            outputDir = dir,
            uuid = "res1",
            knownTitle = "Resilient Song",
            knownArtist = "Artist",
            knownDurationMs = 150_000L
        )
        assertTrue(res.audioFile.exists())
        assertTrue(recordedOpts.contains("--socket-timeout" to "10"))
        assertTrue(recordedOpts.contains("--retries" to "5"))
        assertTrue(recordedOpts.contains("--fragment-retries" to "5"))
        assertTrue(recordedOpts.contains("--http-chunk-size" to HttpRangeStreamFetcher.DEFAULT_CHUNK_SIZE_BYTES.toString()))
    }

    @Test
    fun `mid-stream cancellation aborts HttpRangeStreamFetcher immediately and sequential tracks stay isolated`() = runTest {
        val dir = newTempDir()
        val payload1 = buildValidMp3Payload(id3PaddingBytes = 128, frameCount = 600)
        val payload2 = buildValidMp3Payload(id3PaddingBytes = 256, frameCount = 240)
        val holdLatch = CountDownLatch(1)
        val (server, _) = startRangeServer(payload = payload1, holdRequestFromTwoLatch = holdLatch)
        try {
            val cancelToken = AtomicBoolean(false)
            val fetcher = HttpRangeStreamFetcher(OkHttpClient(), chunkSizeBytes = 131_072L, readTimeoutSeconds = 5)
            val errRef = AtomicReference<Throwable?>(null)
            val finished = CountDownLatch(1)
            val startMs = System.currentTimeMillis()
            Thread {
                try {
                    fetcher.streamToSink(
                        spec = HttpRangeStreamFetcher.StreamHttpSpec("http://127.0.0.1:${server.localPort}/slow.mp3"),
                        cancelToken = cancelToken
                    ) { _, _, _ ->
                        cancelToken.set(true)
                    }
                } catch (t: Throwable) {
                    errRef.set(t)
                } finally {
                    finished.countDown()
                }
            }.start()

            assertTrue("Cancellation should abort immediately", finished.await(2, TimeUnit.SECONDS))
            val cancelElapsed = System.currentTimeMillis() - startMs
            assertTrue("Cancelled rapidly ($cancelElapsed ms)", cancelElapsed < 2000L)

            val f1 = File(dir, "seq1.mp3")
            val f2 = File(dir, "seq2.mp3")
            val s1 = GrowingDownloadRegistry.registerSession("seq-1", "http://example/1", "Track 1", "A", f1.absolutePath, true)
            f1.writeBytes(payload1)
            GrowingDownloadRegistry.markCompleted("seq-1", f1.absolutePath)
            val s2 = GrowingDownloadRegistry.registerSession("seq-2", "http://example/2", "Track 2", "B", f2.absolutePath, true)
            f2.writeBytes(payload2)
            GrowingDownloadRegistry.markCompleted("seq-2", f2.absolutePath)

            assertFalse(s1.isDownloading.get())
            assertFalse(s2.isDownloading.get())
            assertTrue(GrowingDownloadRegistry.activeDownloads.value.isEmpty())
            val offlineReady = Track(
                id = "seq-1",
                title = "Track 1",
                artist = "A",
                album = "Online",
                durationMs = 120_000L,
                filePath = f1.absolutePath,
                downloadStatus = DownloadStatus.COMPLETED
            )
            assertTrue(offlineReady.isLocalAudioReady(isActivelyDownloading = false))
        } finally {
            holdLatch.countDown()
            server.close()
        }
    }
}
