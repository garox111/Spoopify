package com.spoopify.music

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.session.MediaController
import com.spoopify.music.audio.AudioEffectsManager
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.GrowingFileDataSource
import com.spoopify.music.audio.GrowingFileInputStream
import com.spoopify.music.audio.PlaybackController
import com.spoopify.music.audio.QueueManager
import com.spoopify.music.audio.RangeCachedHttpDataSource
import com.spoopify.music.audio.RangeNotSupportedException
import com.spoopify.music.audio.SessionHttpRangeCache
import com.spoopify.music.audio.SpoopifyPlaybackService
import com.spoopify.music.data.db.dao.QueueDao
import com.spoopify.music.data.prefs.SettingsRepository
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.HttpRangeStreamFetcher
import com.spoopify.music.importer.YtDlpDownloader
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class SeekDuringBufferingRegressionTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val createdDirs = mutableListOf<File>()
    private val createdControllers = mutableListOf<PlaybackController>()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        createdControllers.forEach { controller ->
            runCatching { controller.clearQueue() }
            runCatching { controller.release() }
        }
        createdControllers.clear()
        GrowingDownloadRegistry.cancelAll()
        createdDirs.forEach { runCatching { it.deleteRecursively() } }
        createdDirs.clear()
        Dispatchers.resetMain()
    }

    private fun newTempDir(): File = createTempDirectory("spoopify_buffering_seek_").toFile().also {
        createdDirs.add(it)
    }

    private fun mockFileUri(file: File): Uri = mockk<Uri>(relaxed = true).also {
        every { it.path } returns file.absolutePath
        every { it.scheme } returns "file"
        every { it.toString() } returns "file://${file.absolutePath}"
    }

    private fun mockSeekUri(trackId: String, ext: String, gen: Long): Uri = mockk<Uri>(relaxed = true).also {
        every { it.scheme } returns SessionHttpRangeCache.SEEK_URI_SCHEME
        every { it.host } returns trackId
        every { it.path } returns ""
        every { it.getQueryParameter("ext") } returns ext
        every { it.toString() } returns "${SessionHttpRangeCache.SEEK_URI_SCHEME}://$trackId?ext=$ext&gen=$gen"
    }

    private fun buildValidMp3(frameCount: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val id3 = ByteArray(10).apply {
            this[0] = 'I'.code.toByte()
            this[1] = 'D'.code.toByte()
            this[2] = '3'.code.toByte()
            this[3] = 3
        }
        out.write(id3)
        val frame = ByteArray(626).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xFB.toByte()
            this[2] = 0xB0.toByte()
            this[3] = 0x00.toByte()
        }
        for (i in 0 until frameCount) {
            frame[4] = (i and 0xFF).toByte()
            frame[5] = ((i ushr 8) and 0xFF).toByte()
            out.write(frame)
        }
        return out.toByteArray()
    }

    @Test
    fun `cancelling stalled RangeCachedHttpDataSource seek aborts without retry storm and never poisons subsequent seek`() {
        val payload = ByteArray(1024 * 1024) { i -> (i % 241).toByte() }
        val seek1Started = CountDownLatch(1)
        val seek1Release = CountDownLatch(1)
        val requestStarts = CopyOnWriteArrayList<Int>()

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
                        requestStarts.add(start)
                        // Stall specifically Seek 1 (~200KB..350KB) simulating slow CDN while user scrubs away
                        if (start in 200_000..350_000) {
                            seek1Started.countDown()
                            seek1Release.await(15, TimeUnit.SECONDS)
                        }
                        val rawEnd = rangeHeader?.removePrefix("bytes=")?.substringAfter('-')?.toIntOrNull() ?: (payload.size - 1)
                        val end = minOf(rawEnd, payload.size - 1)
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
        }, "TestStalledRangeSeekServer").apply { isDaemon = true; start() }

        try {
            val spec = YtDlpDownloader.ExtractedStreamSpec(
                url = "http://127.0.0.1:${server.localPort}/song.mp3",
                ext = "mp3",
                codec = "mp3",
                contentLength = payload.size.toLong(),
                bitrateKbps = 192,
                durationMs = 45_000L
            )
            val cache = SessionHttpRangeCache(
                trackId = "track-stall-seek",
                streamSpec = spec,
                httpClient = OkHttpClient(),
                fetcherReadTimeoutSeconds = 6,
                fetcherMaxRetries = 3
            )

            // Pre-populate header [0..64KB) cleanly
            val prepOk = cache.prepareForSeek(requestedMs = 0L, durationMs = 45_000L, cancelToken = AtomicBoolean(false))
            assertTrue(prepOk)

            // Start Seek 1 via RangeCachedHttpDataSource (stalls at 262_144)
            val ds1 = RangeCachedHttpDataSource { if (it == "track-stall-seek") cache else null }
            val uri1 = mockSeekUri("track-stall-seek", "mp3", 1L)
            val ds1Finished = CountDownLatch(1)
            val ds1Error = AtomicReference<Throwable?>(null)
            Thread {
                try {
                    ds1.open(DataSpec.Builder().setUri(uri1).setPosition(262_144L).build())
                    val buf = ByteArray(1024)
                    ds1.read(buf, 0, buf.size)
                } catch (t: Throwable) {
                    ds1Error.set(t)
                } finally {
                    runCatching { ds1.close() }
                    ds1Finished.countDown()
                }
            }.start()

            assertTrue("Expected stalled Seek 1 HTTP request to begin", seek1Started.await(8, TimeUnit.SECONDS))

            // Supersede Seek 1 -> must abort immediately without retrying 3x (which would take many seconds & hits)
            val cancelStart = System.currentTimeMillis()
            cache.cancelActiveRequests()
            assertTrue("Stalled ds1.read must abort immediately on cancelActiveRequests", ds1Finished.await(1500, TimeUnit.MILLISECONDS))
            val abortElapsed = System.currentTimeMillis() - cancelStart
            assertTrue("Cancel took too long: ${abortElapsed}ms", abortElapsed < 1500L)
            assertTrue(
                "Canceled request must throw IOException/InterruptedIOException rather than CancellationException (${ds1Error.get()})",
                ds1Error.get() == null || ds1Error.get() is java.io.IOException
            )

            // No retry storm on stalled Seek 1 range [200k..350k]
            val seek1Attempts = requestStarts.count { it in 200_000..350_000 }
            assertEquals("Canceled Seek 1 must NOT trigger retry backoff loop", 1, seek1Attempts)

            // Immediately start Seek 2 at 720 KB -> even before ds1's delayed close settles, ds2 succeeds cleanly!
            val ds2 = RangeCachedHttpDataSource { if (it == "track-stall-seek") cache else null }
            ds2.open(DataSpec.Builder().setUri(mockSeekUri("track-stall-seek", "mp3", 2L)).setPosition(720_000L).build())
            val buf2 = ByteArray(2048)
            val read2 = ds2.read(buf2, 0, buf2.size)
            assertEquals(2048, read2)
            assertArrayEquals(payload.copyOfRange(720_000, 722_048), buf2)
            ds2.close()
        } finally {
            seek1Release.countDown()
            server.close()
        }
    }

    @Test
    fun `GrowingFileInputStream and GrowingFileDataSource exit immediately on interrupt or range-seek activation instead of hanging 120s`() {
        val dir = newTempDir()
        val f = File(dir, "growing_abort.mp3").apply {
            writeBytes(buildValidMp3(30)) // ~18.8 KB
        }
        val session = GrowingDownloadRegistry.registerSession(
            trackId = "track-growing-abort",
            sourceUrl = "https://example.com/growing.mp3",
            title = "Growing Track",
            artist = "Artist",
            filePath = f.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 180_000L
        )

        // 1. GrowingFileInputStream waiting beyond EOF unblocks immediately on Thread.interrupt()
        val stream1 = GrowingFileInputStream(
            file = f,
            isDownloading = session.isDownloading,
            isCancelled = session.isCancelled,
            isFailed = session.isFailed,
            pollIntervalMs = 50L,
            maxWaitStallMs = 120_000L,
            session = session
        )
        stream1.seek(1_500_000L) // far beyond current 18.8 KB
        val waitingStarted1 = CountDownLatch(1)
        val exited1 = CountDownLatch(1)
        val res1 = AtomicInteger(99)
        val t1 = Thread {
            waitingStarted1.countDown()
            res1.set(stream1.read(ByteArray(512), 0, 512))
            exited1.countDown()
        }.apply { start() }

        assertTrue(waitingStarted1.await(2, TimeUnit.SECONDS))
        Thread.sleep(80) // confirm thread enters waiting state
        t1.interrupt()
        assertTrue("Interrupted GrowingFileInputStream must unblock promptly", exited1.await(800, TimeUnit.MILLISECONDS))
        assertEquals(-1, res1.get())
        stream1.close()

        // 2. GrowingFileInputStream waiting beyond EOF unblocks immediately when range seek activates
        val ds = GrowingFileDataSource(initialWaitTimeoutMs = 90_000L)
        ds.open(DataSpec.Builder().setUri(mockFileUri(f)).setPosition(2_000_000L).build())
        val exited2 = CountDownLatch(1)
        val res2 = AtomicInteger(99)
        Thread {
            res2.set(ds.read(ByteArray(512), 0, 512))
            exited2.countDown()
        }.start()
        Thread.sleep(80)
        GrowingDownloadRegistry.activateRangeSeek("track-growing-abort")
        assertTrue("activateRangeSeek must unblock GrowingFileDataSource immediately", exited2.await(800, TimeUnit.MILLISECONDS))
        assertEquals(-1, res2.get())
        ds.close()

        // 3. Initial open(pos = 0) waiting before MIN_READY_BYTES exits cleanly when thread interrupted
        val emptyFile = File(dir, "empty_stream.mp3")
        val sessionEmpty = GrowingDownloadRegistry.registerSession(
            trackId = "track-open-interrupt",
            sourceUrl = "https://example.com/empty.mp3",
            title = "Empty Track",
            artist = "Artist",
            filePath = emptyFile.absolutePath,
            isStreamPlayback = true
        )
        val dsOpen = GrowingFileDataSource(initialWaitTimeoutMs = 90_000L)
        val openErr = AtomicReference<Throwable?>(null)
        val openDone = CountDownLatch(1)
        val openThread = Thread {
            try {
                dsOpen.open(DataSpec.Builder().setUri(mockFileUri(emptyFile)).setPosition(0L).build())
            } catch (t: Throwable) {
                openErr.set(t)
            } finally {
                openDone.countDown()
            }
        }.apply { start() }
        Thread.sleep(80)
        openThread.interrupt()
        assertTrue("Interrupted GrowingFileDataSource.open must exit promptly", openDone.await(800, TimeUnit.MILLISECONDS))
        assertTrue(openErr.get() is InterruptedIOException || openErr.get() is java.io.IOException)
        dsOpen.close()
        sessionEmpty.isCancelled.set(true)
    }

    @Test
    fun `HttpRangeStreamFetcher aborts immediately on cancelToken during transient 503 backoff instead of sleeping 4s`() {
        val hits = AtomicInteger(0)
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        hits.incrementAndGet()
                        s.getOutputStream().write(
                            "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                        )
                        s.getOutputStream().flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestBackoffCancelServer").apply { isDaemon = true; start() }

        try {
            val fetcher = HttpRangeStreamFetcher(OkHttpClient(), readTimeoutSeconds = 5, maxRetriesPerChunk = 5)
            val spec = HttpRangeStreamFetcher.StreamHttpSpec(url = "http://127.0.0.1:${server.localPort}/audio.mp3")
            val cancel = AtomicBoolean(false)
            val done = CountDownLatch(1)
            val err = AtomicReference<Throwable?>(null)
            Thread {
                try {
                    fetcher.fetchRangeWindow(spec, 0L, 65_536L, cancelToken = cancel)
                } catch (t: Throwable) {
                    err.set(t)
                } finally {
                    done.countDown()
                }
            }.start()

            Thread.sleep(150)
            val cancelAt = System.currentTimeMillis()
            cancel.set(true)
            assertTrue("Cancel must interrupt backoffSleep immediately", done.await(600, TimeUnit.MILLISECONDS))
            assertTrue(System.currentTimeMillis() - cancelAt < 500L)
            assertTrue(err.get() is java.util.concurrent.CancellationException)
            assertTrue("Expected <= 2 HTTP hits before abort, got ${hits.get()}", hits.get() <= 2)
        } finally {
            server.close()
        }
    }

    @Test
    fun `PlaybackController handles seek while resolving and upgrades rapid seeks cleanly without blocking UI`() = runTest {
        val dir = newTempDir()
        val f = File(dir, "live_stream.mp3").apply { writeBytes(buildValidMp3(20)) } // ~12.5 KB (~0.4s)
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSnapshot() } returns UserSettings()
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings())
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        every { musicRepo.allTracksFlow } returns MutableStateFlow(emptyList())

        val controller = PlaybackController(
            context = mockk<Context>(relaxed = true),
            queueManager = queueManager,
            musicRepository = musicRepo,
            playlistRepository = mockk<PlaylistRepository>(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdControllers.add(it) }

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.playbackState } returns Player.STATE_BUFFERING
        every { mockMc.duration } returns 180_000L
        every { mockMc.bufferedPosition } returns 400L
        every { mockMc.currentMediaItemIndex } returns 0
        val mcField = PlaybackController::class.java.getDeclaredField("mediaController")
        mcField.isAccessible = true
        mcField.set(controller, mockMc)

        // 1. Seek while mediaItemCount == 0 (track resolving): defers cleanly and updates UI position immediately
        every { mockMc.mediaItemCount } returns 0
        val track = Track(
            id = "track-resolving-seek",
            title = "Resolving Song",
            artist = "Artist",
            album = "Online",
            durationMs = 180_000L,
            filePath = f.absolutePath,
            sourceUrl = "https://example.com/song",
            downloadStatus = DownloadStatus.STREAMING
        )
        queueManager.setTracksAndPlay(listOf(track), 0, false)
        GrowingDownloadRegistry.registerSession(
            trackId = track.id,
            sourceUrl = track.sourceUrl!!,
            title = track.title,
            artist = track.artist,
            filePath = f.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 180_000L
        )
        GrowingDownloadRegistry.notifyDataAppended(track.id, f.length())

        controller.seekTo(45_000L)
        assertEquals(45_000L, controller.playbackState.value.positionMs)
        assertTrue(controller.playbackState.value.isBuffering)

        // When track becomes active & syncMediaItemsToPlayer runs while controller had 0 items, deferred seek 45_000L is applied cleanly
        controller.playTrack(track)
        verify { mockMc.setMediaItems(any(), 0, 45_000L) }

        // 2. Rapid sequential range seeks cancel superseded requests and apply winning target cleanly
        val gatedStarted = CountDownLatch(1)
        val gatedRelease = CountDownLatch(1)
        val payload = buildValidMp3(2_500) // ~1.56 MB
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
                        // Gate first mid-track probe (~30% ~ 500 KB) so user's second rapid seek supersedes it
                        if (start in 350_000..700_000) {
                            gatedStarted.countDown()
                            gatedRelease.await(10, TimeUnit.SECONDS)
                        }
                        val rawEnd = rangeHeader?.removePrefix("bytes=")?.substringAfter('-')?.toIntOrNull() ?: (payload.size - 1)
                        val end = minOf(rawEnd, payload.size - 1)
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
        }, "TestRapidControllerSeekServer").apply { isDaemon = true; start() }

        try {
            val realItem = MediaItem.Builder().setMediaId(track.id).build()
            every { mockMc.mediaItemCount } returns 1
            every { mockMc.currentMediaItem } returns realItem
            every { mockMc.getMediaItemAt(0) } returns realItem

            GrowingDownloadRegistry.attachStreamSpec(
                track.id,
                YtDlpDownloader.ExtractedStreamSpec(
                    url = "http://127.0.0.1:${server.localPort}/rapid.mp3",
                    ext = "mp3",
                    codec = "mp3",
                    contentLength = payload.size.toLong(),
                    bitrateKbps = 192,
                    durationMs = 180_000L
                ),
                OkHttpClient()
            )

            // Seek 1 to ~60s (triggers Range probe around ~520KB which gates), then immediately Seek 2 to ~150s (~1.3MB)
            controller.seekTo(60_000L)
            assertTrue("Expected first range seek probe to start", gatedStarted.await(3, TimeUnit.SECONDS))
            controller.seekTo(150_000L)
            assertEquals(150_000L, controller.playbackState.value.positionMs)

            verify(timeout = 4_000L) { mockMc.setMediaItems(any(), 0, 150_000L) }
            verify(exactly = 0) { mockMc.setMediaItems(any(), 0, 60_000L) }
        } finally {
            gatedRelease.countDown()
            server.close()
        }

        // 3. Track switch cleanly cancels active seek generation and clears old pending targets
        val nextTrack = track.copy(id = "track-next-2", title = "Next Track")
        queueManager.setTracksAndPlay(listOf(track, nextTrack), 0, false)
        controller.jumpToQueueIndex(1)
        assertEquals("track-next-2", controller.playbackState.value.currentTrack?.id)
        assertEquals(0L, controller.playbackState.value.positionMs)
    }

    @Test
    fun `RangeCachedHttpDataSource propagates RangeNotSupportedException cleanly on 200 OK mid-seek`() {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        s.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 500000\r\nConnection: close\r\n\r\n".toByteArray()
                        )
                        s.getOutputStream().flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "Test200FallbackServer").apply { isDaemon = true; start() }

        try {
            val spec = YtDlpDownloader.ExtractedStreamSpec(
                url = "http://127.0.0.1:${server.localPort}/nonrange.mp3",
                ext = "mp3",
                codec = "mp3",
                contentLength = 500_000L,
                bitrateKbps = 192,
                durationMs = 20_000L
            )
            val cache = SessionHttpRangeCache(
                trackId = "track-no-range",
                streamSpec = spec,
                httpClient = OkHttpClient(),
                fetcherReadTimeoutSeconds = 5,
                fetcherMaxRetries = 1
            )
            val ds = RangeCachedHttpDataSource { if (it == "track-no-range") cache else null }
            ds.open(DataSpec.Builder().setUri(mockSeekUri("track-no-range", "mp3", 1L)).setPosition(150_000L).build())
            var threwRangeNotSupported = false
            try {
                ds.read(ByteArray(1024), 0, 1024)
            } catch (_: RangeNotSupportedException) {
                threwRangeNotSupported = true
            } finally {
                ds.close()
            }
            assertTrue(threwRangeNotSupported)
            assertFalse(cache.supportsRange)
        } finally {
            server.close()
        }
    }

    @Test
    fun `SpoopifySessionPlayer and PlaybackController never recursively loop when seeking to unloaded audio`() {
        val dir = newTempDir()
        val f = File(dir, "playing_stream.mp3").apply { writeBytes(buildValidMp3(40)) } // ~25 KB (~1s)
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSnapshot() } returns UserSettings()
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings())
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        every { musicRepo.allTracksFlow } returns MutableStateFlow(emptyList())

        val controller = PlaybackController(
            context = mockk<Context>(relaxed = true),
            queueManager = queueManager,
            musicRepository = musicRepo,
            playlistRepository = mockk<PlaylistRepository>(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdControllers.add(it) }

        val wrappedExoPlayer = mockk<Player>(relaxed = true)
        every { wrappedExoPlayer.applicationLooper } returns mockk<Looper>(relaxed = true)
        every { wrappedExoPlayer.currentMediaItemIndex } returns 0

        val sessionPlayer = SpoopifyPlaybackService.SpoopifySessionPlayer(
            wrapped = wrappedExoPlayer,
            playbackController = controller,
            servicePackageName = "com.spoopify.music"
        )

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.mediaItemCount } returns 1
        every { mockMc.currentMediaItemIndex } returns 0
        every { mockMc.duration } returns 210_000L
        every { mockMc.bufferedPosition } returns 1_000L
        every { mockMc.playbackState } returns Player.STATE_READY
        every { mockMc.isPlaying } returns true
        every { mockMc.playWhenReady } returns true

        // Simulate MediaController -> MediaSessionStub -> SpoopifySessionPlayer bridge if fallback IPC is used
        val exoSeekCount = AtomicInteger(0)
        every { wrappedExoPlayer.seekTo(any<Int>(), any<Long>()) } answers {
            exoSeekCount.incrementAndGet()
            Unit
        }
        every { mockMc.seekTo(any<Int>(), any<Long>()) } answers {
            val idx = firstArg<Int>()
            val pos = secondArg<Long>()
            sessionPlayer.seekTo(idx, pos)
        }

        val mcField = PlaybackController::class.java.getDeclaredField("mediaController")
        mcField.isAccessible = true
        mcField.set(controller, mockMc)

        val track = Track(
            id = "track-unloaded-loop-guard",
            title = "Playing Progressive Song",
            artist = "Artist",
            album = "Online",
            durationMs = 210_000L,
            filePath = f.absolutePath,
            sourceUrl = "https://example.com/stream",
            downloadStatus = DownloadStatus.STREAMING
        )
        queueManager.setTracksAndPlay(listOf(track), 0, false)
        GrowingDownloadRegistry.registerSession(
            trackId = track.id,
            sourceUrl = track.sourceUrl!!,
            title = track.title,
            artist = track.artist,
            filePath = f.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 210_000L
        ).apply {
            // Non-range / Stage-2 stream forces seekToInternal onto player-seek path beyond downloaded horizon
            supportsRange.set(false)
        }
        GrowingDownloadRegistry.notifyDataAppended(track.id, f.length())

        // 1. Even WITHOUT directSeekHandler, SpoopifySessionPlayer re-entrancy guard prevents Main-thread recursion
        controller.seekTo(125_000L)
        assertEquals("Re-entrant seek must reach wrapped ExoPlayer exactly once", 1, exoSeekCount.get())
        assertEquals(125_000L, controller.playbackState.value.positionMs)

        // 2. Wire production directSeekHandler (as SpoopifyPlaybackService.onCreate does) + verify direct delivery
        val directSeekCount = AtomicInteger(0)
        controller.setDirectSeekHandler { idx, pos ->
            directSeekCount.incrementAndGet()
            wrappedExoPlayer.seekTo(idx, pos)
        }
        controller.seekTo(160_000L)
        assertEquals(1, directSeekCount.get())
        assertEquals(2, exoSeekCount.get())
        assertEquals(160_000L, controller.playbackState.value.positionMs)

        // 3. External controller (Notification / Lock screen / AVRCP) entering sessionPlayer.seekTo routes cleanly once
        sessionPlayer.seekTo(0, 40_000L)
        assertEquals(2, directSeekCount.get())
        assertEquals(3, exoSeekCount.get())
        assertEquals(40_000L, controller.playbackState.value.positionMs)
    }

    @Test
    fun `subsequent unloaded seek after range mode activation dispatches cleanly without poisoning active cache generation`() {
        val dir = newTempDir()
        val f = File(dir, "range_active.mp3").apply { writeBytes(buildValidMp3(20)) }
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSnapshot() } returns UserSettings()
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings())

        val controller = PlaybackController(
            context = mockk<Context>(relaxed = true),
            queueManager = queueManager,
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdControllers.add(it) }

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.mediaItemCount } returns 1
        every { mockMc.currentMediaItemIndex } returns 0
        every { mockMc.duration } returns 180_000L
        every { mockMc.playbackState } returns Player.STATE_READY
        every { mockMc.isPlaying } returns true
        val mcField = PlaybackController::class.java.getDeclaredField("mediaController")
        mcField.isAccessible = true
        mcField.set(controller, mockMc)

        val directCalls = CopyOnWriteArrayList<Long>()
        controller.setDirectSeekHandler { _, pos -> directCalls.add(pos) }

        val track = Track(
            id = "track-range-2nd-seek",
            title = "Range Active Song",
            artist = "Artist",
            album = "Online",
            durationMs = 180_000L,
            filePath = f.absolutePath,
            sourceUrl = "https://example.com/song",
            downloadStatus = DownloadStatus.STREAMING
        )
        queueManager.setTracksAndPlay(listOf(track), 0, false)
        GrowingDownloadRegistry.registerSession(
            trackId = track.id,
            sourceUrl = track.sourceUrl!!,
            title = track.title,
            artist = track.artist,
            filePath = f.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 180_000L
        )
        val cache = SessionHttpRangeCache(
            trackId = track.id,
            streamSpec = YtDlpDownloader.ExtractedStreamSpec(
                url = "http://127.0.0.1:9/unused.mp3",
                ext = "mp3",
                codec = "mp3",
                contentLength = 2_000_000L,
                bitrateKbps = 192,
                durationMs = 180_000L
            ),
            httpClient = OkHttpClient(),
            fetcherReadTimeoutSeconds = 5,
            fetcherMaxRetries = 1
        )
        GrowingDownloadRegistry.getSessionForTrack(track.id)!!.httpRangeCache = cache
        GrowingDownloadRegistry.activateRangeSeek(track.id)
        val genBefore = cache.currentGeneration()

        // Rapid forward & backward seeks while already playing spoopify-seek:// dispatch directly without poisoning cache generation
        controller.seekTo(140_000L)
        controller.seekTo(25_000L)
        controller.seekTo(165_000L)

        assertEquals(listOf(140_000L, 25_000L, 165_000L), directCalls)
        assertEquals("Active seek cache generation must not be invalidated by same-track seek", genBefore, cache.currentGeneration())
        assertEquals(165_000L, controller.playbackState.value.positionMs)
    }

    @Test
    fun `partial truncated HTTP 206 chunk before target offset retries exact offset instead of returning premature EOF`() {
        val totalLen = 600_000L
        val payload = ByteArray(totalLen.toInt()) { idx -> ((idx * 17) and 0xFF).toByte() }
        val requests = CopyOnWriteArrayList<Long>()
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var rangeStart = 0L
                        var rangeEnd = totalLen - 1L
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                val spec = line.substringAfter("bytes=").trim()
                                rangeStart = spec.substringBefore("-").toLongOrNull() ?: 0L
                                rangeEnd = spec.substringAfter("-", "").toLongOrNull()?.coerceAtMost(totalLen - 1L)
                                    ?: (totalLen - 1L)
                            }
                        }
                        requests.add(rangeStart)
                        val fullSliceEnd = rangeEnd
                        // Simulate CDN cutting aligned fetch at 262_144 short at 16KB before requested target offset 300_000
                        val serveBytes = if (rangeStart == 262_144L) {
                            16_384
                        } else {
                            (fullSliceEnd - rangeStart + 1L).toInt().coerceAtLeast(1)
                        }
                        val slice = payload.copyOfRange(rangeStart.toInt(), rangeStart.toInt() + serveBytes)
                        val respEnd = rangeStart + slice.size - 1L
                        val hdr = "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Range: bytes $rangeStart-$respEnd/$totalLen\r\n" +
                            "Content-Length: ${slice.size}\r\n" +
                            "Content-Type: audio/mpeg\r\n" +
                            "Connection: close\r\n\r\n"
                        s.getOutputStream().write(hdr.toByteArray())
                        s.getOutputStream().write(slice)
                        s.getOutputStream().flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "TestTruncatedRangeServer").apply { isDaemon = true; start() }

        try {
            val spec = YtDlpDownloader.ExtractedStreamSpec(
                url = "http://127.0.0.1:${server.localPort}/trunc.mp3",
                ext = "mp3",
                codec = "mp3",
                contentLength = totalLen,
                bitrateKbps = 192,
                durationMs = 25_000L
            )
            val cache = SessionHttpRangeCache(
                trackId = "track-trunc-range",
                streamSpec = spec,
                httpClient = OkHttpClient(),
                fetcherReadTimeoutSeconds = 5,
                fetcherMaxRetries = 1
            )
            val ds = RangeCachedHttpDataSource { if (it == "track-trunc-range") cache else null }
            ds.open(DataSpec.Builder().setUri(mockSeekUri("track-trunc-range", "mp3", 1L)).setPosition(300_000L).build())
            val buf = ByteArray(4096)
            val n = ds.read(buf, 0, buf.size)
            ds.close()

            assertEquals("Must recover exact offset instead of returning EOF (-1) on short aligned chunk", 4096, n)
            assertArrayEquals(payload.copyOfRange(300_000, 304_096), buf)
            assertTrue("Expected retry at exact offset 300000 in $requests", requests.contains(300_000L))
        } finally {
            server.close()
        }
    }

    @Test
    fun `PlaybackController recovers instead of skipping to next song on premature STATE_ENDED during unloaded seek`() {
        val dir = newTempDir()
        val f1 = File(dir, "s1.mp3").apply { writeBytes(buildValidMp3(50)) }
        val f2 = File(dir, "s2.mp3").apply { writeBytes(buildValidMp3(50)) }
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSnapshot() } returns UserSettings()
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings())

        val controller = PlaybackController(
            context = mockk<Context>(relaxed = true),
            queueManager = queueManager,
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdControllers.add(it) }

        val t1 = Track(
            id = "track-1-streaming",
            title = "Song 1",
            artist = "Artist",
            album = "Online",
            durationMs = 200_000L,
            filePath = f1.absolutePath,
            sourceUrl = "https://example.com/1",
            downloadStatus = DownloadStatus.STREAMING
        )
        val t2 = Track(
            id = "track-2-next",
            title = "Song 2",
            artist = "Artist",
            album = "Online",
            durationMs = 200_000L,
            filePath = f2.absolutePath,
            sourceUrl = "https://example.com/2",
            downloadStatus = DownloadStatus.COMPLETED
        )
        queueManager.setTracksAndPlay(listOf(t1, t2), 0, false)
        GrowingDownloadRegistry.registerSession(
            trackId = t1.id,
            sourceUrl = t1.sourceUrl!!,
            title = t1.title,
            artist = t1.artist,
            filePath = f1.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 200_000L
        )
        GrowingDownloadRegistry.activateRangeSeek(t1.id)

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.mediaItemCount } returns 2
        every { mockMc.currentMediaItemIndex } returns 0
        every { mockMc.duration } returns 200_000L
        every { mockMc.currentPosition } returns 12_000L
        every { mockMc.playWhenReady } returns true
        every { mockMc.playbackState } returns Player.STATE_ENDED
        val mcField = PlaybackController::class.java.getDeclaredField("mediaController")
        mcField.isAccessible = true
        mcField.set(controller, mockMc)

        val handlePremature = PlaybackController::class.java.getDeclaredMethod(
            "handlePrematureStateEndedIfNeeded",
            MediaController::class.java,
            Track::class.java,
            GrowingDownloadRegistry.ActiveSession::class.java,
            Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Long::class.javaObjectType
        )
        handlePremature.isAccessible = true
        val recovered = handlePremature.invoke(
            controller,
            mockMc,
            t1,
            GrowingDownloadRegistry.getSessionForTrack(t1.id),
            200_000L,
            12_000L,
            5_000L
        ) as Boolean

        assertTrue("Premature STATE_ENDED while seeking/downloading must recover instead of advancing", recovered)
        assertEquals("Current track must remain track-1-streaming (no skip to track-2)", t1.id, queueManager.currentTrack?.id)
        verify(atLeast = 1) { mockMc.setMediaItems(any(), any(), any()) }
        verify(atLeast = 1) { mockMc.play() }
    }

    @Test
    fun `PlaybackController non-range linear unloaded seek defers seek instead of slamming past growing EOF and jumps once buffered`() {
        val dir = newTempDir()
        val f = File(dir, "linear_stream.mp3").apply { writeBytes(buildValidMp3(250)) } // ~150KB (~6s)
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSnapshot() } returns UserSettings()
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings())

        val controller = PlaybackController(
            context = mockk<Context>(relaxed = true),
            queueManager = queueManager,
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdControllers.add(it) }

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.mediaItemCount } returns 1
        every { mockMc.currentMediaItemIndex } returns 0
        every { mockMc.duration } returns 180_000L
        every { mockMc.currentPosition } returns 2_000L
        every { mockMc.bufferedPosition } returns 2_000L
        every { mockMc.playbackState } returns Player.STATE_READY
        every { mockMc.isPlaying } returns true
        every { mockMc.playWhenReady } returns true
        val mcField = PlaybackController::class.java.getDeclaredField("mediaController")
        mcField.isAccessible = true
        mcField.set(controller, mockMc)

        val directCalls = CopyOnWriteArrayList<Long>()
        controller.setDirectSeekHandler { _, pos -> directCalls.add(pos) }

        val track = Track(
            id = "track-linear-only",
            title = "Linear Song",
            artist = "Artist",
            album = "Online",
            durationMs = 180_000L,
            filePath = f.absolutePath,
            sourceUrl = "https://example.com/linear",
            downloadStatus = DownloadStatus.STREAMING
        )
        queueManager.setTracksAndPlay(listOf(track), 0, false)
        val session = GrowingDownloadRegistry.registerSession(
            trackId = track.id,
            sourceUrl = track.sourceUrl!!,
            title = track.title,
            artist = track.artist,
            filePath = f.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 180_000L
        )
        session.supportsRange.set(false)
        GrowingDownloadRegistry.notifyDataAppended(track.id, 150_000L) // ~5s playable

        // User seeks to 90s (unloaded, server doesn't support Range)
        controller.seekTo(90_000L)

        // Must NOT call seekTo(90_000) yet (would crash into IndexSeeker EOF)
        assertTrue("Direct seek calls must stay within buffered horizon, got $directCalls", directCalls.all { it < 10_000L })
        assertEquals(90_000L, controller.playbackState.value.positionMs)

        // Simulate progressive downloader writing past 90s (~2.4 MB)
        GrowingDownloadRegistry.updateProgress(
            trackId = track.id,
            state = com.spoopify.music.domain.model.PipelineState.STREAMING,
            progress = 0.6f,
            message = "Playing...",
            bytesWritten = 2_400_000L
        )
        val flush = PlaybackController::class.java.getDeclaredMethod(
            "flushPendingLinearSeekIfReady",
            MediaController::class.java,
            Track::class.java,
            Long::class.javaPrimitiveType,
            Long::class.javaObjectType
        )
        flush.isAccessible = true
        flush.invoke(controller, mockMc, track, 180_000L, 100_000L)

        assertTrue("Expected deferred seek to fire cleanly at 90000ms once buffered: $directCalls", directCalls.contains(90_000L))
    }

    @Test
    fun `applyOptimisticJamHostControl seek does not recurse infinitely into JamPlaybackBridge`() {
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSnapshot() } returns UserSettings()
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings())

        val controller = PlaybackController(
            context = mockk<Context>(relaxed = true),
            queueManager = queueManager,
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdControllers.add(it) }

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.mediaItemCount } returns 1
        every { mockMc.currentMediaItemIndex } returns 0
        every { mockMc.duration } returns 180_000L
        every { mockMc.playbackState } returns Player.STATE_READY
        PlaybackController::class.java.getDeclaredField("mediaController").apply {
            isAccessible = true
            set(controller, mockMc)
        }

        val bridgeSeekCalls = AtomicInteger(0)
        val directSeekTargets = CopyOnWriteArrayList<Long>()
        controller.setDirectSeekHandler { _, pos -> directSeekTargets.add(pos) }
        controller.setJamBridge(
            object : com.spoopify.music.jam.JamPlaybackBridge {
                override fun isJamActive(): Boolean = true
                override fun canUserControlTransport(): Boolean = true
                override fun onUserRequestedPlayPause(): Boolean = true
                override fun onUserRequestedSeek(positionMs: Long): Boolean {
                    bridgeSeekCalls.incrementAndGet()
                    controller.applyOptimisticJamHostControl(positionMs = positionMs, shouldPlay = null)
                    return true
                }
                override fun onUserRequestedNext(): Boolean = true
                override fun onUserRequestedPrevious(): Boolean = true
                override fun onJamTrackEnded(): Boolean = true
            }
        )

        val dir = newTempDir()
        val f = File(dir, "jam_track.mp3").apply { writeBytes(buildValidMp3(250)) }
        val track = Track(
            id = "jam-t1",
            title = "Jam Song",
            artist = "Artist",
            album = "Online",
            durationMs = 180_000L,
            filePath = f.absolutePath
        )
        queueManager.setTracksAndPlay(listOf(track), 0, false)

        // User-initiated seek forwards once to Jam bridge, then applies optimistically WITHOUT re-entering bridge!
        controller.seekTo(45_000L)
        assertEquals(1, bridgeSeekCalls.get())
        assertTrue(directSeekTargets.contains(45_000L))

        // Seek when controller has empty timeline must safely no-op without throwing
        every { mockMc.mediaItemCount } returns 0
        directSeekTargets.clear()
        controller.applyOptimisticJamHostControl(positionMs = 15_000L, shouldPlay = null)
        assertTrue(directSeekTargets.isEmpty())
    }
}
