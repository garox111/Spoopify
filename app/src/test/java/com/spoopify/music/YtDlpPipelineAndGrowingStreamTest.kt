package com.spoopify.music

import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.GrowingFileInputStream
import com.spoopify.music.audio.QueueManager
import com.spoopify.music.data.db.dao.QueueDao
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.PipelineState
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.FastYouTubeSearch
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.YtDlpAndroidRuntime
import com.spoopify.music.importer.YtDlpDownloader
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory

class YtDlpPipelineAndGrowingStreamTest {

    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        GrowingDownloadRegistry.cancelAll()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun newTempDir(): File {
        return createTempDirectory("spoopify_test_").toFile().also { tempDirs.add(it) }
    }

    private class FakeExecutor(
        var ffmpegPath: String? = "/data/app/lib/arm64/libffmpeg.so",
        var refreshResult: Boolean = false,
        val handler: (
            target: String,
            options: List<Pair<String, String?>>,
            onLine: ((Float, String) -> Unit)?
        ) -> YtDlpDownloader.ExecutionOutput
    ) : YtDlpDownloader.YtDlpExecutor {
        val recordedCalls = mutableListOf<Pair<String, List<Pair<String, String?>>>>()
        var refreshCount = 0

        override suspend fun ensureReady(): Result<Unit> = Result.success(Unit)
        override fun ffmpegLocation(): String? = ffmpegPath
        override suspend fun refreshExtractorIfNeeded(): Boolean {
            refreshCount++
            return refreshResult
        }

        override fun execute(
            target: String,
            options: List<Pair<String, String?>>,
            processId: String?,
            cancelToken: AtomicBoolean?,
            onLine: ((Float, String) -> Unit)?
        ): YtDlpDownloader.ExecutionOutput {
            recordedCalls.add(target to options)
            return handler(target, options, onLine)
        }

        override fun startStreamPipeline(
            target: String,
            outputFile: File,
            cancelToken: AtomicBoolean
        ): YtDlpDownloader.StreamProcesses {
            throw UnsupportedOperationException("Simulated stream failure for fallback test")
        }
    }

    @Test
    fun `resolveSpotifyMetadata extracts oEmbed title and embed artist without API keys`() {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (mime, body) = when {
                    url.contains("open.spotify.com/oembed") ->
                        "application/json" to """{"title":"Blinding Lights","thumbnail_url":"https://i.scdn.co/image/blinding"}"""
                    url.contains("open.spotify.com/embed/track/0VjIjW4GlUZAMYd2vXMi3b") ->
                        "text/html" to """{"entity":{"type":"track","name":"Blinding Lights"},"artists":[{"name":"The Weeknd"}]}"""
                    else -> "text/plain" to ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(mime.toMediaType()))
                    .build()
            }
            .build()

        val dl = YtDlpDownloader(httpClient = client, executor = FakeExecutor { _, _, _ ->
            YtDlpDownloader.ExecutionOutput(0, "", "")
        })
        val meta = dl.resolveSpotifyMetadata("https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b?si=abc")
        assertNotNull(meta)
        assertEquals("Blinding Lights", meta?.title)
        assertEquals("The Weeknd", meta?.artist)
        assertEquals("https://i.scdn.co/image/blinding", meta?.thumbnailUrl)
    }

    @Test
    fun `resolveSpotifyMetadata handles missing embed artist and unavailable metadata gracefully`() {
        val oembedOnlyClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val code = if (url.contains("oembed")) 200 else 500
                val body = if (url.contains("oembed")) """{"title":"Solo Song"}""" else ""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val dl1 = YtDlpDownloader(httpClient = oembedOnlyClient, executor = FakeExecutor { _, _, _ ->
            YtDlpDownloader.ExecutionOutput(0, "", "")
        })
        val meta1 = dl1.resolveSpotifyMetadata("https://open.spotify.com/track/123")
        assertNotNull(meta1)
        assertEquals("Solo Song", meta1?.title)
        assertEquals("Spotify", meta1?.artist)

        val brokenClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()
        val dl2 = YtDlpDownloader(httpClient = brokenClient, executor = FakeExecutor { _, _, _ ->
            YtDlpDownloader.ExecutionOutput(0, "", "")
        })
        assertNull(dl2.resolveSpotifyMetadata("https://open.spotify.com/track/doesnotexist"))
    }

    @Test
    fun `searchMusic executes exact ytsearch official audio args and falls back to plain query`() = runTest {
        val exec = FakeExecutor { target, _, _ ->
            when {
                target == "ytsearch10:Rare Indie Song official audio" ->
                    YtDlpDownloader.ExecutionOutput(0, "", "")
                target == "ytsearch10:Rare Indie Song" ->
                    YtDlpDownloader.ExecutionOutput(
                        0,
                        "Rare Indie Song###Indie Band###3:45###https://www.youtube.com/watch?v=abc12345678\n" +
                            "Rare Indie Song (Live)###Fan Channel###4:10###https://www.youtube.com/watch?v=def12345678",
                        ""
                    )
                else -> YtDlpDownloader.ExecutionOutput(0, "", "")
            }
        }
        val dl = YtDlpDownloader(executor = exec)
        val service = OnlineMusicSearchService(ytDlpDownloader = dl)

        val results = service.search("Rare Indie Song", OnlineSearchEngine.SPOTIFY, limit = 10).getOrThrow()
        assertEquals(2, exec.recordedCalls.size)
        assertEquals("ytsearch10:Rare Indie Song official audio", exec.recordedCalls[0].first)
        assertEquals("ytsearch10:Rare Indie Song", exec.recordedCalls[1].first)

        val opts = exec.recordedCalls[0].second
        assertTrue(opts.contains("--no-warnings" to null))
        assertTrue(opts.contains("--flat-playlist" to null))
        assertTrue(opts.contains("--print" to YtDlpDownloader.SEARCH_PRINT_TEMPLATE))

        assertEquals(2, results.size)
        assertEquals("Rare Indie Song", results[0].title)
        assertEquals("Indie Band", results[0].artist)
        assertEquals(225_000L, results[0].durationMs)
        assertEquals("https://www.youtube.com/watch?v=abc12345678", results[0].sourcePageUrl)
        assertEquals(PlaybackMethod.EXOPLAYER_STREAM, results[0].playbackMethod)
        assertEquals(StreamKind.FULL_OPEN_STREAM, results[0].streamKind)
    }

    @Test
    fun `searchMusic resolves Spotify URL then searches YouTube Official Audio`() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (mime, body) = when {
                    url.contains("open.spotify.com/oembed") ->
                        "application/json" to """{"title":"Starboy","thumbnail_url":"https://art/starboy.jpg"}"""
                    url.contains("open.spotify.com/embed/track/") ->
                        "text/html" to """{"entity":{"type":"track","name":"Starboy"},"artists":[{"name":"The Weeknd"}]}"""
                    else -> "text/plain" to ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(mime.toMediaType()))
                    .build()
            }
            .build()

        val exec = FakeExecutor { target, _, _ ->
            if (target == "ytsearch10:The Weeknd - Starboy Official Audio") {
                YtDlpDownloader.ExecutionOutput(
                    0,
                    "The Weeknd - Starboy (Official Audio)###The Weeknd###3:50###https://www.youtube.com/watch?v=34Na4j8AVgA\n" +
                        "Starboy (Karaoke)###KaraokeKing###3:49###https://www.youtube.com/watch?v=kar12345678",
                    ""
                )
            } else {
                YtDlpDownloader.ExecutionOutput(0, "", "")
            }
        }
        val dl = YtDlpDownloader(httpClient = client, executor = exec)
        val results = dl.searchMusic("https://open.spotify.com/track/7MXVkk9YMctZqd1Srtv4MB", limit = 10)

        assertEquals("ytsearch10:The Weeknd - Starboy Official Audio", exec.recordedCalls.single().first)
        assertEquals(2, results.size)
        assertEquals("https://www.youtube.com/watch?v=34Na4j8AVgA", results[0].sourcePageUrl)
        assertEquals("https://art/starboy.jpg", results[0].artworkUrl)
        assertEquals(OnlineSearchEngine.SPOTIFY, results[0].sourceEngine)
    }

    @Test
    fun `searchMusic caches repeat queries and applies low-data limits and mq thumbnails`() = runTest {
        var cacheHits = 0
        val exec = FakeExecutor { target, _, _ ->
            if (target == "ytsearch5:Blinding Lights official audio") {
                YtDlpDownloader.ExecutionOutput(
                    0,
                    "Blinding Lights###The Weeknd###3:20###https://www.youtube.com/watch?v=4NRXx6U8ABQ",
                    ""
                )
            } else {
                YtDlpDownloader.ExecutionOutput(0, "", "")
            }
        }
        val dl = YtDlpDownloader(
            isLowDataMode = { true },
            onCacheHit = { cacheHits++ },
            executor = exec
        )

        val first = dl.searchMusic("Blinding Lights", limit = 10)
        val second = dl.searchMusic("blinding lights", limit = 10)

        assertEquals(1, exec.recordedCalls.size)
        assertEquals("ytsearch5:Blinding Lights official audio", exec.recordedCalls.single().first)
        assertEquals(1, cacheHits)
        assertEquals(1, first.size)
        assertEquals(first, second)
        assertEquals("https://i.ytimg.com/vi/4NRXx6U8ABQ/mqdefault.jpg", first[0].artworkUrl)
    }

    @Test
    fun `searchMusic SoundCloud uses scsearch and falls back to ytsearch`() = runTest {
        val exec = FakeExecutor { target, _, _ ->
            when (target) {
                "scsearch5:obscure synth" -> YtDlpDownloader.ExecutionOutput(0, "", "")
                "ytsearch5:obscure synth" -> YtDlpDownloader.ExecutionOutput(
                    0,
                    "Obscure Synth###SynthArtist###2:30###https://www.youtube.com/watch?v=syn12345678",
                    ""
                )
                else -> YtDlpDownloader.ExecutionOutput(0, "", "")
            }
        }
        val dl = YtDlpDownloader(executor = exec)
        val results = dl.searchMusic("obscure synth", limit = 5, engine = OnlineSearchEngine.SOUNDCLOUD)

        assertEquals(listOf("scsearch5:obscure synth", "ytsearch5:obscure synth"), exec.recordedCalls.map { it.first })
        assertEquals(1, results.size)
        assertEquals(OnlineSearchEngine.SOUNDCLOUD, results[0].sourceEngine)
    }

    @Test
    fun `downloadAudio uses exact ffmpeg mp3 extraction args and verifies output file exists`() = runTest {
        val outDir = newTempDir()
        val uuid = "track_uuid_1"
        val progressMessages = mutableListOf<Pair<String, Float>>()

        val exec = FakeExecutor { _, options, onLine ->
            val outOpt = options.firstOrNull { it.first == "-o" }?.second
            if (outOpt != null) {
                onLine?.invoke(50f, "[download]  50.0% of 3.20MiB at 1.20MiB/s ETA 00:01")
                onLine?.invoke(100f, "[ExtractAudio] Destination: ${File(outDir, "$uuid.mp3").absolutePath}")
                File(outDir, "$uuid.mp3").writeBytes(ByteArray(12_000) { 0x55 })
                YtDlpDownloader.ExecutionOutput(0, "", "")
            } else {
                // metadata call
                YtDlpDownloader.ExecutionOutput(0, "Blinding Lights###The Weeknd###TheWeekndVEVO###200.5", "")
            }
        }
        val dl = YtDlpDownloader(executor = exec)
        val res = dl.downloadAudio(
            urlOrQuery = "https://www.youtube.com/watch?v=fHI8X4OXluQ",
            outputDir = outDir,
            uuid = uuid
        ) { _, msg, prog ->
            progressMessages.add(msg to prog)
        }

        assertTrue(res.audioFile.exists())
        assertEquals("$uuid.mp3", res.audioFile.name)
        assertEquals("Blinding Lights", res.title)
        assertEquals("The Weeknd", res.artist)
        assertEquals(200_500L, res.durationMs)
        assertTrue(progressMessages.any { it.first.contains("50%") })
        assertTrue(progressMessages.any { it.first.contains("Converting to MP3") })

        val dlOpts = exec.recordedCalls[1].second
        assertTrue(dlOpts.contains("--no-playlist" to null))
        assertTrue(dlOpts.contains("--no-warnings" to null))
        assertTrue(dlOpts.contains("--ffmpeg-location" to "/data/app/lib/arm64/libffmpeg.so"))
        assertTrue(dlOpts.contains("-x" to null))
        assertTrue(dlOpts.contains("--audio-format" to "mp3"))
    }

    @Test(expected = IOException::class)
    fun `downloadAudio never reports success when output file is missing`() = runTest {
        val outDir = newTempDir()
        val exec = FakeExecutor { _, _, _ ->
            YtDlpDownloader.ExecutionOutput(1, "", "ERROR: Video unavailable")
        }
        val dl = YtDlpDownloader(executor = exec)
        dl.downloadAudio("https://www.youtube.com/watch?v=missing", outDir, "missing_uuid")
    }

    @Test
    fun `streamAndDownload falls back automatically to downloadAudio when stream fails`() = runTest {
        val outDir = newTempDir()
        val outFile = File(outDir, "fallback_uuid.mp3")
        val readyCalled = AtomicBoolean(false)
        val completeLatch = CountDownLatch(1)
        val resultRef = AtomicReference<YtDlpDownloader.DownloadResult?>(null)

        val exec = FakeExecutor { _, options, _ ->
            if (options.any { it.first == "-o" }) {
                outFile.writeBytes(ByteArray(16_384) { 0x42 })
                YtDlpDownloader.ExecutionOutput(0, "", "")
            } else {
                YtDlpDownloader.ExecutionOutput(0, "Fallback Title###Fallback Artist###Uploader###180", "")
            }
        }
        val dl = YtDlpDownloader(executor = exec)
        dl.streamAndDownload(
            urlOrQuery = "https://www.youtube.com/watch?v=test1234567",
            outputFile = outFile,
            onReadyToPlay = { readyCalled.set(true) },
            onComplete = {
                resultRef.set(it)
                completeLatch.countDown()
            },
            onError = { completeLatch.countDown() }
        )

        assertTrue(completeLatch.await(5, TimeUnit.SECONDS))
        assertTrue(readyCalled.get())
        assertNotNull(resultRef.get())
        assertEquals(outFile.absolutePath, resultRef.get()?.audioFile?.absolutePath)
    }

    @Test
    fun `GrowingFileInputStream waits for growing writes and only returns EOF after download finishes`() {
        val dir = newTempDir()
        val growingFile = File(dir, "growing.mp3")
        val initialBytes = ByteArray(8192) { 0x11 }
        val secondChunk = ByteArray(4096) { 0x22 }
        growingFile.writeBytes(initialBytes)

        val isDownloading = AtomicBoolean(true)
        val stream = GrowingFileInputStream(growingFile, isDownloading, pollIntervalMs = 15L, maxWaitStallMs = 5000L)

        // Read initial 8192 bytes immediately
        val firstBuf = ByteArray(8192)
        var totalFirst = 0
        while (totalFirst < 8192) {
            val r = stream.read(firstBuf, totalFirst, 8192 - totalFirst)
            assertTrue(r > 0)
            totalFirst += r
        }
        assertEquals(8192, totalFirst)

        // Start a writer thread that appends 4096 bytes after 120ms and then marks download complete
        val writerThread = Thread {
            Thread.sleep(120L)
            FileOutputStream(growingFile, true).use { fos ->
                fos.write(secondChunk)
                fos.flush()
            }
            Thread.sleep(60L)
            isDownloading.set(false)
        }
        writerThread.start()

        // Next read must wait (NOT return -1 prematurely) and receive the newly appended 4096 bytes!
        val secondBuf = ByteArray(4096)
        var totalSecond = 0
        while (totalSecond < 4096) {
            val r = stream.read(secondBuf, totalSecond, 4096 - totalSecond)
            assertTrue("Expected positive read while growing, got $r", r > 0)
            totalSecond += r
        }
        assertEquals(4096, totalSecond)
        assertTrue(secondBuf.all { it == 0x22.toByte() })

        // Now that download finished and all 12288 bytes were read, next read must return -1 (true EOF)
        assertEquals(-1, stream.read(ByteArray(64), 0, 64))
        stream.close()
        writerThread.join(2000L)
    }

    @Test
    fun `GrowingFileInputStream stops waiting immediately on cancellation`() {
        val dir = newTempDir()
        val file = File(dir, "cancel.mp3")
        file.writeBytes(ByteArray(128))

        val isDownloading = AtomicBoolean(true)
        val isCancelled = AtomicBoolean(false)
        val stream = GrowingFileInputStream(file, isDownloading, isCancelled, pollIntervalMs = 20L)

        val buf = ByteArray(128)
        assertEquals(128, stream.read(buf, 0, 128))

        Thread {
            Thread.sleep(80L)
            isCancelled.set(true)
        }.start()

        val eof = stream.read(buf, 0, 128)
        assertEquals(-1, eof)
        stream.close()
    }

    @Test
    fun `Track isLocalAudioReady distinguishes actively streaming tracks from completed local MP3s`() {
        val dir = newTempDir()
        val file = File(dir, "song.mp3").apply { writeBytes(ByteArray(10_000) { 0x33 }) }

        val streamingTrack = Track(
            id = "t1",
            title = "Song",
            artist = "Artist",
            album = "Spotify",
            filePath = file.absolutePath,
            sourceUrl = "https://www.youtube.com/watch?v=123",
            downloadStatus = DownloadStatus.STREAMING
        )
        assertFalse(streamingTrack.isLocalAudioReady(isActivelyDownloading = true))
        assertFalse(streamingTrack.isLocalAudioReady(isActivelyDownloading = false))

        val completedTrack = streamingTrack.copy(downloadStatus = DownloadStatus.COMPLETED)
        assertFalse(completedTrack.isLocalAudioReady(isActivelyDownloading = true))
        assertTrue(completedTrack.isLocalAudioReady(isActivelyDownloading = false))

        val session = GrowingDownloadRegistry.registerSession(
            trackId = "t1",
            sourceUrl = "https://www.youtube.com/watch?v=123",
            title = "Song",
            artist = "Artist",
            filePath = file.absolutePath,
            isStreamPlayback = true
        )
        assertTrue(GrowingDownloadRegistry.isActivelyDownloadingPath(file.absolutePath))
        assertEquals(PipelineState.PREPARING_AUDIO, GrowingDownloadRegistry.activeDownloads.value["t1"]?.pipelineState)

        GrowingDownloadRegistry.markCompleted("t1", file.absolutePath)
        assertFalse(session.isDownloading.get())
        assertFalse(GrowingDownloadRegistry.isActivelyDownloadingPath(file.absolutePath))
    }

    @Test
    fun `FastYouTubeSearch parses InnerTube Web, Music Songs, and oEmbed JSON accurately`() {
        val webJson = """
            {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "itemSectionRenderer": {
                            "contents": [
                              {
                                "videoRenderer": {
                                  "videoId": "4NRXx6U8ABQ",
                                  "title": {"runs": [{"text": "The Weeknd - Blinding Lights (Official Audio)"}]},
                                  "ownerText": {"runs": [{"text": "The Weeknd - Topic"}]},
                                  "lengthText": {"simpleText": "3:22"}
                                }
                              },
                              {
                                "videoRenderer": {
                                  "videoId": "dQw4w9WgXcQ",
                                  "title": {"runs": [{"text": "Rick Astley - Never Gonna Give You Up"}]},
                                  "longBylineText": {"runs": [{"text": "RickAstleyVEVO"}]},
                                  "lengthText": {}
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val webParsed = FastYouTubeSearch.parseYouTubeWebSearchJson(webJson, limit = 10, compactArt = true)
        assertEquals(2, webParsed.size)
        assertEquals("https://www.youtube.com/watch?v=4NRXx6U8ABQ", webParsed[0].streamUrl)
        assertEquals("The Weeknd - Topic", webParsed[0].artist)
        assertEquals(202_000L, webParsed[0].durationMs)
        assertTrue(webParsed[0].isOfficialUpload)
        assertEquals("https://i.ytimg.com/vi/4NRXx6U8ABQ/mqdefault.jpg", webParsed[0].artworkUrl)

        assertEquals("RickAstleyVEVO", webParsed[1].artist)
        assertEquals(0L, webParsed[1].durationMs)
        assertTrue(webParsed[1].isOfficialUpload)

        val ytmJson = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": {"videoId": "fHI8X4OXluQ"},
                                        "flexColumns": [
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": {"runs": [{"text": "Blinding Lights"}]}
                                            }
                                          },
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": {
                                                "runs": [
                                                  {"text": "Song"},
                                                  {"text": " • "},
                                                  {"text": "The Weeknd"},
                                                  {"text": " • "},
                                                  {"text": "After Hours"},
                                                  {"text": " • "},
                                                  {"text": "3:20"}
                                                ]
                                              }
                                            }
                                          }
                                        ],
                                        "thumbnail": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [{"url": "https://lh3.googleusercontent.com/art_226"}]
                                            }
                                          }
                                        }
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val ytmParsed = FastYouTubeSearch.parseYouTubeMusicSongsJson(ytmJson, limit = 10, compactArt = false)
        assertEquals(1, ytmParsed.size)
        assertEquals("Blinding Lights", ytmParsed[0].title)
        assertEquals("The Weeknd", ytmParsed[0].artist)
        assertEquals(200_000L, ytmParsed[0].durationMs)
        assertEquals("https://lh3.googleusercontent.com/art_226", ytmParsed[0].artworkUrl)
        assertTrue(ytmParsed[0].isOfficialUpload)

        val oembedJson = """
            {
              "title": "Midnight City",
              "author_name": "M83 - Topic",
              "thumbnail_url": "https://i.ytimg.com/vi/dX3k_QDnzHE/hqdefault.jpg"
            }
        """.trimIndent()
        val oembed = FastYouTubeSearch.parseYouTubeOEmbedJson(oembedJson, videoId = "dX3k_QDnzHE")
        assertNotNull(oembed)
        assertEquals("Midnight City", oembed!!.title)
        assertEquals("M83 - Topic", oembed.artist)
        assertTrue(oembed.isOfficialUpload)
    }

    @Test
    fun `downloadAudio skips metadata probe when knownTitle is provided`() = runTest {
        val outDir = newTempDir()
        val exec = FakeExecutor { _, options, _ ->
            val outPattern = options.first { it.first == "-o" }.second!!
            val outFile = File(outPattern.replace("%(ext)s", "mp3"))
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { it.write(ByteArray(16_384) { 1 }) }
            YtDlpDownloader.ExecutionOutput(exitCode = 0, stdout = "", stderr = "")
        }
        val downloader = YtDlpDownloader(executor = exec, httpClient = OkHttpClient())

        val result = downloader.downloadAudio(
            urlOrQuery = "https://www.youtube.com/watch?v=4NRXx6U8ABQ",
            outputDir = outDir,
            uuid = "track-fast",
            knownTitle = "Blinding Lights",
            knownArtist = "The Weeknd",
            knownDurationMs = 200_000L
        )

        assertEquals(1, exec.recordedCalls.size)
        assertEquals("Blinding Lights", result.title)
        assertEquals("The Weeknd", result.artist)
        assertEquals(200_000L, result.durationMs)
        assertTrue(result.audioFile.exists())
    }

    @Test
    fun `downloadAudio retries once after 403 when extractor refresh succeeds`() = runTest {
        val outDir = newTempDir()
        var attempt = 0
        val exec = FakeExecutor(refreshResult = true) { _, options, onLine ->
            attempt++
            if (attempt == 1) {
                onLine?.invoke(-1f, "ERROR: unable to download video data: HTTP Error 403: Forbidden")
                YtDlpDownloader.ExecutionOutput(
                    exitCode = 1,
                    stdout = "",
                    stderr = "ERROR: HTTP Error 403: Forbidden"
                )
            } else {
                val outPattern = options.first { it.first == "-o" }.second!!
                val outFile = File(outPattern.replace("%(ext)s", "mp3"))
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { it.write(ByteArray(12_000) { 2 }) }
                YtDlpDownloader.ExecutionOutput(exitCode = 0, stdout = "", stderr = "")
            }
        }
        val downloader = YtDlpDownloader(executor = exec, httpClient = OkHttpClient())

        val result = downloader.downloadAudio(
            urlOrQuery = "https://www.youtube.com/watch?v=4NRXx6U8ABQ",
            outputDir = outDir,
            uuid = "track-403",
            knownTitle = "Blinding Lights",
            knownArtist = "The Weeknd",
            knownDurationMs = 200_000L
        )

        assertEquals(1, exec.refreshCount)
        assertEquals(2, exec.recordedCalls.size)
        assertTrue(result.audioFile.exists())
    }

    @Test
    fun `GrowingDownloadRegistry promoteToManualDownload protects download from stream playback cancellation`() {
        val dir = newTempDir()
        val streamFile = File(dir, "stream.mp3")
        val promotedFile = File(dir, "promoted.mp3")

        val streamSession = GrowingDownloadRegistry.registerSession(
            trackId = "stream-only",
            sourceUrl = "https://www.youtube.com/watch?v=aaa111bbb22",
            title = "Stream Song",
            artist = "Artist",
            filePath = streamFile.absolutePath,
            isStreamPlayback = true,
            isManualDownload = false
        )
        val promotedSession = GrowingDownloadRegistry.registerSession(
            trackId = "promoted-id",
            sourceUrl = "https://www.youtube.com/watch?v=ccc333ddd44",
            title = "Promoted Song",
            artist = "Artist",
            filePath = promotedFile.absolutePath,
            isStreamPlayback = true,
            isManualDownload = false
        )

        val found = GrowingDownloadRegistry.findActiveStreamBySourceUrl("https://www.youtube.com/watch?v=ccc333ddd44")
        assertNotNull(found)
        assertEquals("promoted-id", found!!.trackId)
        assertTrue(GrowingDownloadRegistry.promoteToManualDownload("promoted-id"))

        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = null)

        assertTrue(streamSession.isCancelled.get())
        assertFalse(promotedSession.isCancelled.get())
        assertTrue(promotedSession.isManualDownload)
    }

    @Test
    fun `QueueManager playImmediately replaces queued remote track with updated local path`() {
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val remoteTrack = Track(
            id = "online-1",
            title = "Starboy",
            artist = "The Weeknd",
            album = "Starboy",
            durationMs = 230_000L,
            filePath = "https://www.youtube.com/watch?v=34Na4j8AVgA",
            fileHash = "hash1",
            dateAdded = 1000L
        )
        queueManager.playImmediately(remoteTrack)
        assertEquals("https://www.youtube.com/watch?v=34Na4j8AVgA", queueManager.currentTrack?.filePath)

        val localTrack = remoteTrack.copy(filePath = "/data/user/0/com.spoopify.music/cache/online_streams/online-1.mp3")
        val idx = queueManager.playImmediately(localTrack)

        assertEquals(0, idx)
        assertEquals(1, queueManager.queue.value.size)
        assertEquals(localTrack.filePath, queueManager.currentTrack?.filePath)
    }

    @Test
    fun `YtDlpAndroidRuntime isVersionOlderThan compares CalVer versions accurately`() {
        assertTrue(YtDlpAndroidRuntime.isVersionOlderThan("2025.11.12", "2026.11.23"))
        assertTrue(YtDlpAndroidRuntime.isVersionOlderThan("2026.01.05", "2026.11.23"))
        assertTrue(YtDlpAndroidRuntime.isVersionOlderThan(null, "2026.11.23"))
        assertFalse(YtDlpAndroidRuntime.isVersionOlderThan("2026.11.23", "2026.11.23"))
        assertFalse(YtDlpAndroidRuntime.isVersionOlderThan("2026.12.01", "2026.11.23"))
        assertFalse(YtDlpAndroidRuntime.isVersionOlderThan("v2027.01.01", "2026.11.23"))
    }
}
