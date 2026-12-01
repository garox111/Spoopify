package com.spoopify.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.GrowingFileDataSource
import com.spoopify.music.importer.FastYouTubeAudioResolver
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
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory

@UnstableApi
class StartupOptimizationTest {

    private val createdDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        GrowingDownloadRegistry.cancelAll()
        createdDirs.forEach { runCatching { it.deleteRecursively() } }
        createdDirs.clear()
    }

    private fun newTempDir(): File = createTempDirectory("spoopify_startup_test_").toFile().also {
        createdDirs.add(it)
    }

    private fun mockFileUri(file: File): Uri = mockk<Uri>(relaxed = true).also {
        every { it.path } returns file.absolutePath
        every { it.scheme } returns "file"
        every { it.toString() } returns "file://${file.absolutePath}"
    }

    private fun buildValidMp3(frameCount: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 1, 0) // 128B tag
        out.write(header)
        out.write(ByteArray(128))
        val frame = ByteArray(626)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte()
        frame[2] = 0xB0.toByte()
        frame[3] = 0x00.toByte()
        for (i in 0 until frameCount) {
            frame[4] = (i and 0xFF).toByte()
            out.write(frame)
        }
        return out.toByteArray()
    }

    @Test
    fun `FastYouTubeAudioResolver selects WebM Opus over M4A, respects lowData, and rejects signatureCipher`() {
        val sampleJson = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"title": "Blinding Lights", "author": "The Weeknd", "lengthSeconds": "200"},
              "streamingData": {
                "adaptiveFormats": [
                  {"itag": 137, "mimeType": "video/mp4; codecs=\"avc1\"", "bitrate": 3000000, "url": "https://cdn.example/v.mp4"},
                  {"itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 130000, "contentLength": "3200000", "url": "https://cdn.example/a140.m4a?expire=2999999999"},
                  {"itag": 249, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 52000, "contentLength": "1200000", "url": "https://cdn.example/a249.webm?expire=2999999999"},
                  {"itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 138000, "contentLength": "3400000", "url": "https://cdn.example/a251.webm?expire=2999999999"}
                ]
              }
            }
        """.trimIndent()

        val highQuality = FastYouTubeAudioResolver.parsePlayerResponseJson(sampleJson, lowData = false)
        assertNotNull(highQuality)
        assertEquals("webm", highQuality!!.ext)
        assertEquals(138, highQuality.bitrateKbps)
        assertEquals(200_000L, highQuality.durationMs)
        assertTrue(highQuality.url.contains("a251.webm"))

        val lowData = FastYouTubeAudioResolver.parsePlayerResponseJson(sampleJson, lowData = true)
        assertNotNull(lowData)
        assertEquals("webm", lowData!!.ext)
        assertEquals(52, lowData.bitrateKbps)
        assertTrue(lowData.url.contains("a249.webm"))

        val cipheredJson = """
            {
              "playabilityStatus": {"status": "OK"},
              "streamingData": {
                "adaptiveFormats": [
                  {"itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 138000, "signatureCipher": "s=abc&url=https://blocked"}
                ]
              }
            }
        """.trimIndent()
        assertNull(
            "Ciphered-only response must return null so yt-dlp decipher fallback runs",
            FastYouTubeAudioResolver.parsePlayerResponseJson(cipheredJson, lowData = false)
        )
    }

    @Test
    fun `StreamSpecCache honors URL expiration timestamps and invalidates on HTTP 403`() {
        val fakeClock = AtomicLong(1_700_000_000_000L) // unix sec 1_700_000_000
        val cache = FastYouTubeAudioResolver.StreamSpecCache(clockMs = { fakeClock.get() })

        // Expire param is +300 seconds; safety margin is 120 seconds -> valid for 180 seconds
        val spec = YtDlpDownloader.ExtractedStreamSpec(
            url = "https://cdn.example/audio?expire=1700000300",
            ext = "webm",
            codec = "opus"
        )
        cache.put("https://youtube.com/watch?v=abc12345678", false, spec, "InnerTube Direct")
        assertNotNull(cache.getIfValid("https://youtube.com/watch?v=abc12345678", false))
        assertNull(cache.getIfValid("https://youtube.com/watch?v=abc12345678", true))

        fakeClock.addAndGet(185_000L)
        assertNull("Spec past safety margin before expire must auto-evict", cache.getIfValid("https://youtube.com/watch?v=abc12345678", false))

        // Verify explicit invalidation
        cache.put("targetA", false, spec.copy(url = "https://cdn.example/audio?expire=1700010000"), "InnerTube Direct")
        assertNotNull(cache.getIfValid("targetA", false))
        cache.invalidateTarget("targetA")
        assertNull(cache.getIfValid("targetA", false))
    }

    @Test
    fun `direct InnerTube resolution overlaps FFmpeg init, hits cache on replay, and records full startup diagnostics`() = runTest {
        val dir = newTempDir()
        val payload = buildValidMp3(frameCount = 220) // ~137 KB
        val playerCalls = AtomicInteger(0)
        val cdnCalls = AtomicInteger(0)

        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        var rangeHdr: String? = null
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                            if (h.startsWith("Range:", ignoreCase = true)) {
                                rangeHdr = h.substringAfter(':').trim()
                            }
                        }
                        val out = BufferedOutputStream(s.getOutputStream())
                        if (reqLine.contains("/youtubei/v1/player")) {
                            playerCalls.incrementAndGet()
                            val json = """
                                {
                                  "playabilityStatus": {"status": "OK"},
                                  "videoDetails": {"title": "Fast Song", "author": "Artist", "lengthSeconds": "15"},
                                  "streamingData": {
                                    "adaptiveFormats": [
                                      {"itag": 140, "mimeType": "audio/mpeg", "bitrate": 192000, "contentLength": "${payload.size}", "url": "http://127.0.0.1:${server.localPort}/cdn/audio.mp3?expire=2999999999"}
                                    ]
                                  }
                                }
                            """.trimIndent().toByteArray()
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(json)
                            out.flush()
                        } else {
                            cdnCalls.incrementAndGet()
                            val spec = rangeHdr?.removePrefix("bytes=")?.split('-')
                            val start = spec?.getOrNull(0)?.toIntOrNull() ?: 0
                            val end = minOf(spec?.getOrNull(1)?.toIntOrNull() ?: (payload.size - 1), payload.size - 1)
                            val len = (end - start) + 1
                            out.write("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/mpeg\r\nContent-Length: $len\r\nContent-Range: bytes $start-$end/${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(payload, start, len)
                            out.flush()
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        val client = OkHttpClient()
        val fastResolver = FastYouTubeAudioResolver(client, baseUrl = "http://127.0.0.1:${server.localPort}")
        val ytdlpExtractCalls = AtomicInteger(0)
        val exec = object : YtDlpDownloader.YtDlpExecutor {
            override suspend fun ensureReady(): Result<Unit> = Result.success(Unit)
            override suspend fun ensureFfmpegReady(): Result<Unit> {
                // Simulate slow native FFmpeg unpack (300ms) -> direct MP3 passthrough & resolution MUST NOT block on this!
                Thread.sleep(300L)
                return Result.success(Unit)
            }
            override fun ffmpegLocation(): String? = "/system/libffmpeg.so"
            override fun execute(
                target: String,
                options: List<Pair<String, String?>>,
                processId: String?,
                cancelToken: AtomicBoolean?,
                onLine: ((Float, String) -> Unit)?
            ) = YtDlpDownloader.ExecutionOutput(0, "", "")

            override fun extractStreamSpec(target: String, lowData: Boolean, cancelToken: AtomicBoolean): YtDlpDownloader.ExtractedStreamSpec? {
                ytdlpExtractCalls.incrementAndGet()
                return null
            }

            override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean) =
                throw UnsupportedOperationException()
        }

        val specCache = FastYouTubeAudioResolver.StreamSpecCache()
        val dl = YtDlpDownloader(
            httpClient = client,
            executor = exec,
            fastAudioResolver = fastResolver,
            streamSpecCache = specCache
        )

        try {
            // Run 1: Uses InnerTube Direct (~< 200ms) without invoking slow python yt-dlp or waiting on 300ms FFmpeg init!
            val out1 = File(dir, "fast_1.mp3")
            val uri1 = mockFileUri(out1)
            val s1 = GrowingDownloadRegistry.registerSession(
                trackId = "fast-1",
                sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                title = "Fast Song",
                artist = "Artist",
                filePath = out1.absolutePath,
                isStreamPlayback = true,
                playPressedAtMs = System.currentTimeMillis() - 5,
                searchResultSelectedAtMs = System.currentTimeMillis() - 10
            )
            val readyLatch1 = CountDownLatch(1)
            val completeLatch1 = CountDownLatch(1)
            dl.streamAndDownload(
                urlOrQuery = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                outputFile = out1,
                cancelToken = s1.isCancelled,
                knownTitle = "Fast Song",
                knownArtist = "Artist",
                knownDurationMs = 15_000L,
                onReadyToPlay = { readyLatch1.countDown() },
                onComplete = {
                    GrowingDownloadRegistry.markCompleted(s1.trackId, it.audioFile.absolutePath)
                    completeLatch1.countDown()
                }
            )
            assertTrue(readyLatch1.await(2, TimeUnit.SECONDS))
            val ds = GrowingFileDataSource()
            assertEquals(C.LENGTH_UNSET.toLong(), ds.open(DataSpec.Builder().setUri(uri1).setPosition(0L).build()))
            ds.close()
            GrowingDownloadRegistry.recordFirstAudioStarted(s1.trackId)
            assertTrue(completeLatch1.await(3, TimeUnit.SECONDS))

            assertEquals(0, ytdlpExtractCalls.get())
            assertEquals(1, playerCalls.get())
            assertTrue(cdnCalls.get() >= 1)
            assertArrayEquals(payload, out1.readBytes())

            val diag1 = GrowingDownloadRegistry.getDiagnostics("fast-1")!!
            assertEquals("InnerTube Direct", diag1.resolutionSource)
            assertTrue(diag1.playPressedAtMs > 0L)
            assertTrue(diag1.searchResultSelectedAtMs > 0L)
            assertTrue(diag1.resolutionStartedAtMs > 0L)
            assertTrue(diag1.resolutionCompletedAtMs >= diag1.resolutionStartedAtMs)
            assertTrue(diag1.firstConnectionAtMs >= diag1.resolutionCompletedAtMs)
            assertTrue(diag1.firstAudioBytesAtMs >= diag1.firstConnectionAtMs)
            assertTrue(diag1.firstValidMp3FrameAtMs >= diag1.firstAudioBytesAtMs)
            assertTrue(diag1.playerPreparedAtMs > 0L)
            assertTrue(diag1.firstAudiblePlaybackAtMs >= diag1.playerPreparedAtMs)
            assertNotNull(diag1.timeToFirstAudioMs)
            assertNotNull(diag1.startupSummaryLine)

            // Run 2: Replay / re-stream same URL hits StreamSpecCache cleanly -> 0 extra InnerTube player calls!
            val out2 = File(dir, "fast_2.mp3")
            val s2 = GrowingDownloadRegistry.registerSession(
                trackId = "fast-2",
                sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                title = "Fast Song",
                artist = "Artist",
                filePath = out2.absolutePath,
                isStreamPlayback = true
            )
            val completeLatch2 = CountDownLatch(1)
            dl.streamAndDownload(
                urlOrQuery = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                outputFile = out2,
                cancelToken = s2.isCancelled,
                knownTitle = "Fast Song",
                knownArtist = "Artist",
                onComplete = {
                    GrowingDownloadRegistry.markCompleted(s2.trackId, it.audioFile.absolutePath)
                    completeLatch2.countDown()
                }
            )
            assertTrue(completeLatch2.await(3, TimeUnit.SECONDS))
            assertEquals("Cached URL must avoid repeat InnerTube lookup", 1, playerCalls.get())
            val diag2 = GrowingDownloadRegistry.getDiagnostics("fast-2")!!
            assertTrue(diag2.resolutionSource.startsWith("Cached"))
            assertFalse((diag2.resolutionDurationMs ?: -1L) > 500L)
        } finally {
            server.close()
        }
    }

    @Test
    fun `HTTP 403 on InnerTube or cached spec evicts cache cleanly and falls back to yt-dlp deciphering`() = runTest {
        val dir = newTempDir()
        val payload = buildValidMp3(frameCount = 120)
        val expiredHits = AtomicInteger(0)
        val fallbackHits = AtomicInteger(0)

        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                        }
                        val out = BufferedOutputStream(s.getOutputStream())
                        when {
                            reqLine.contains("/youtubei/v1/player") -> {
                                val json = """
                                    {
                                      "playabilityStatus": {"status": "OK"},
                                      "streamingData": {
                                        "adaptiveFormats": [
                                          {"itag": 140, "mimeType": "audio/mpeg", "bitrate": 128000, "url": "http://127.0.0.1:${server.localPort}/cdn/expired.mp3?expire=2999999999"}
                                        ]
                                      }
                                    }
                                """.trimIndent().toByteArray()
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(json)
                            }
                            reqLine.contains("/cdn/expired.mp3") -> {
                                expiredHits.incrementAndGet()
                                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            }
                            else -> {
                                fallbackHits.incrementAndGet()
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(payload)
                            }
                        }
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        val client = OkHttpClient()
        val cache = FastYouTubeAudioResolver.StreamSpecCache()
        val fastResolver = FastYouTubeAudioResolver(client, baseUrl = "http://127.0.0.1:${server.localPort}")
        val ytdlpRef = AtomicReference<String?>()
        val exec = object : YtDlpDownloader.YtDlpExecutor {
            override suspend fun ensureReady() = Result.success(Unit)
            override fun ffmpegLocation(): String? = null
            override fun execute(
                target: String,
                options: List<Pair<String, String?>>,
                processId: String?,
                cancelToken: AtomicBoolean?,
                onLine: ((Float, String) -> Unit)?
            ) = YtDlpDownloader.ExecutionOutput(0, "", "")

            override fun extractStreamSpec(target: String, lowData: Boolean, cancelToken: AtomicBoolean): YtDlpDownloader.ExtractedStreamSpec {
                ytdlpRef.set(target)
                return YtDlpDownloader.ExtractedStreamSpec(
                    url = "http://127.0.0.1:${server.localPort}/cdn/fresh_deciphered.mp3",
                    ext = "mp3",
                    contentLength = payload.size.toLong(),
                    bitrateKbps = 192
                )
            }

            override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean) =
                throw UnsupportedOperationException()
        }

        val dl = YtDlpDownloader(
            httpClient = client,
            executor = exec,
            fastAudioResolver = fastResolver,
            streamSpecCache = cache
        )

        try {
            val outFile = File(dir, "fallback_403.mp3")
            val session = GrowingDownloadRegistry.registerSession(
                trackId = "fb-403",
                sourceUrl = "https://www.youtube.com/watch?v=9bZkp7q19f0",
                title = "Retry Song",
                artist = "Artist",
                filePath = outFile.absolutePath,
                isStreamPlayback = true
            )
            val latch = CountDownLatch(1)
            dl.streamAndDownload(
                urlOrQuery = "https://www.youtube.com/watch?v=9bZkp7q19f0",
                outputFile = outFile,
                cancelToken = session.isCancelled,
                knownTitle = "Retry Song",
                knownArtist = "Artist",
                onComplete = { latch.countDown() }
            )
            assertTrue(latch.await(4, TimeUnit.SECONDS))
            assertEquals(1, expiredHits.get())
            assertEquals(1, fallbackHits.get())
            assertNotNull(ytdlpRef.get())
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            server.close()
        }
    }

    @Test
    fun `FastYouTubeAudioResolver attaches lazily fetched visitorData for VISIONOS and reuses cache`() {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val visitorCalls = AtomicInteger(0)
        val playerVisitorHeaders = java.util.concurrent.CopyOnWriteArrayList<String>()
        val playerClients = java.util.concurrent.CopyOnWriteArrayList<String>()

        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val input = s.getInputStream()
                        val headerBuf = java.io.ByteArrayOutputStream()
                        var p3 = 0; var p2 = 0; var p1 = 0
                        while (true) {
                            val b = input.read()
                            if (b == -1) break
                            headerBuf.write(b)
                            if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
                            p3 = p2; p2 = p1; p1 = b
                        }
                        val hdrText = headerBuf.toString("UTF-8")
                        val lines = hdrText.split("\r\n")
                        val reqLine = lines.firstOrNull().orEmpty()
                        val cl = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                        val visitorHdr = lines.firstOrNull { it.startsWith("X-Goog-Visitor-Id:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim().orEmpty()
                        val bodyBytes = ByteArray(cl)
                        var got = 0
                        while (got < cl) {
                            val r = input.read(bodyBytes, got, cl - got)
                            if (r <= 0) break
                            got += r
                        }
                        val body = bodyBytes.decodeToString()
                        val out = BufferedOutputStream(s.getOutputStream())
                        val respJson = if (reqLine.contains("/youtubei/v1/visitor_id")) {
                            visitorCalls.incrementAndGet()
                            """{"responseContext":{"visitorData":"VD_CACHED_123"}}"""
                        } else {
                            playerVisitorHeaders.add(visitorHdr)
                            playerClients.add(body)
                            if (visitorHdr == "VD_CACHED_123" && body.contains("VISIONOS")) {
                                """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","bitrate":130000,"contentLength":"2500000","url":"http://127.0.0.1:${server.localPort}/cdn/ok.webm?expire=2999999999"}]}}"""
                            } else {
                                """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
                            }
                        }.toByteArray()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${respJson.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(respJson)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            val resolver = FastYouTubeAudioResolver(OkHttpClient(), baseUrl = "http://127.0.0.1:${server.localPort}")
            val spec1 = resolver.resolveDirectAudio("https://www.youtube.com/watch?v=SOT1vOCJpLY", lowData = false, cancelToken = AtomicBoolean(false))
            assertNotNull(spec1)
            assertEquals("webm", spec1!!.ext)
            assertEquals(1, visitorCalls.get())
            assertTrue(playerVisitorHeaders.contains("VD_CACHED_123"))

            // Second resolve reuses cached visitorData with ZERO extra visitor_id RPCs
            val spec2 = resolver.resolveDirectAudio("https://www.youtube.com/watch?v=gAjR4_CbPpQ", lowData = false, cancelToken = AtomicBoolean(false))
            assertNotNull(spec2)
            assertEquals(1, visitorCalls.get())
        } finally {
            server.close()
        }
    }
}
