package com.spoopify.music

import androidx.media3.session.MediaController
import com.google.gson.JsonParser
import com.spoopify.music.audio.AudioEffectsManager
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.GrowingFileInputStream
import com.spoopify.music.audio.PlaybackController
import com.spoopify.music.audio.QueueManager
import com.spoopify.music.data.db.dao.QueueDao
import com.spoopify.music.data.prefs.SettingsRepository
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.YtDlpDownloader
import com.spoopify.music.sharing.ShareRepository
import com.spoopify.music.sharing.SpoopifyDeepLink
import com.spoopify.music.sharing.SpoopifyLinkCodec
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
class SpoopifyImprovementsTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val tempDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        GrowingDownloadRegistry.cancelAll()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
        Dispatchers.resetMain()
    }

    private fun newTempDir(): File =
        createTempDirectory("spoopify_imp_test_").toFile().also { tempDirs.add(it) }

    // -------------------------------------------------------------------------
    // 1. Progressive Playback & Boundary Seeking
    // -------------------------------------------------------------------------

    @Test
    fun `GrowingFileInputStream supports seeking within available bytes and resumes seamlessly after temporary stall`() {
        val dir = newTempDir()
        val file = File(dir, "progressive.mp3")
        val chunk1 = ByteArray(1024) { i -> (i % 120).toByte() }
        val chunk2 = ByteArray(1024) { i -> ((i + 50) % 120).toByte() }
        file.writeBytes(chunk1)

        val isDownloading = AtomicBoolean(true)
        val stream = GrowingFileInputStream(file, isDownloading, pollIntervalMs = 15L, maxWaitStallMs = 2000L)

        // Read first 512 bytes
        val head = ByteArray(512)
        assertEquals(512, stream.read(head, 0, 512))

        // Seek back to byte 128 inside already-downloaded region
        stream.seek(128L)
        val rewound = ByteArray(64)
        assertEquals(64, stream.read(rewound, 0, 64))
        assertTrue(rewound.contentEquals(chunk1.copyOfRange(128, 192)))

        // Drain remainder of chunk1 up to current write frontier
        stream.seek(1024L)

        // Simulate temporary network pause (140ms) then resume writing chunk2 before completion
        val writer = Thread {
            Thread.sleep(140L)
            FileOutputStream(file, true).use { fos ->
                fos.write(chunk2)
                fos.flush()
            }
            Thread.sleep(50L)
            isDownloading.set(false)
        }
        writer.start()

        val next = ByteArray(1024)
        var got = 0
        while (got < 1024) {
            val n = stream.read(next, got, 1024 - got)
            assertTrue("Expected wait & read after pause, got $n", n > 0)
            got += n
        }
        assertTrue(next.contentEquals(chunk2))
        assertEquals(-1, stream.read(ByteArray(32), 0, 32))
        stream.close()
        writer.join(2000L)
    }

    @Test
    fun `GrowingFileInputStream throws IOException on dead stall instead of faking end of song`() {
        val dir = newTempDir()
        val file = File(dir, "stalled.mp3").apply { writeBytes(ByteArray(256) { 1 }) }

        val isDownloading = AtomicBoolean(true)
        val stream = GrowingFileInputStream(file, isDownloading, pollIntervalMs = 15L, maxWaitStallMs = 90L)

        val buf = ByteArray(256)
        assertEquals(256, stream.read(buf, 0, 256))

        var threwIo = false
        try {
            stream.read(buf, 0, 256)
        } catch (_: IOException) {
            threwIo = true
        }
        stream.close()
        assertTrue("Stall must throw IOException rather than returning EOF (-1)", threwIo)
    }

    @Test
    fun `GrowingDownloadRegistry computes playable seek horizon while downloading and clears on completion`() {
        val dir = newTempDir()
        val file = File(dir, "horizon.mp3")
        // Write 2 KB header + ~10 seconds of 192 kbps MP3 (~240,000 bytes)
        file.writeBytes(ByteArray(2048 + 240_000) { 0x55 })

        GrowingDownloadRegistry.registerSession(
            trackId = "t-horizon",
            sourceUrl = "https://www.youtube.com/watch?v=abc12345678",
            title = "Horizon",
            artist = "Artist",
            filePath = file.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 180_000L
        )

        val horizon = GrowingDownloadRegistry.getPlayableHorizonMs(
            trackId = "t-horizon",
            filePath = file.absolutePath,
            bufferedPosMs = 2_000L,
            totalDurationMs = 180_000L
        )
        assertNotNull(horizon)
        assertTrue("Horizon should be ~9.2s (${horizon}ms)", horizon!! in 8_000L..10_500L)
        assertTrue("Horizon must remain well below total duration while downloading", horizon < 179_000L)

        GrowingDownloadRegistry.markCompleted("t-horizon", file.absolutePath)
        assertNull(
            GrowingDownloadRegistry.getPlayableHorizonMs(
                trackId = "t-horizon",
                filePath = file.absolutePath,
                bufferedPosMs = 10_000L,
                totalDurationMs = 180_000L
            )
        )
    }

    @Test
    fun `YtDlpDownloader streamAndDownload passes track durationMs into startStreamPipeline`() = runTest {
        val dir = newTempDir()
        val outFile = File(dir, "tlen_stream.mp3")
        val seenDuration = AtomicInteger(-1)
        val latch = CountDownLatch(1)

        val exec = object : YtDlpDownloader.YtDlpExecutor {
            override suspend fun ensureReady(): Result<Unit> = Result.success(Unit)
            override fun ffmpegLocation(): String? = "/system/libffmpeg.so"
            override fun execute(
                target: String,
                options: List<Pair<String, String?>>,
                processId: String?,
                cancelToken: AtomicBoolean?,
                onLine: ((Float, String) -> Unit)?
            ): YtDlpDownloader.ExecutionOutput {
                val outPattern = options.first { it.first == "-o" }.second!!
                val f = File(outPattern.replace("%(ext)s", "mp3"))
                f.writeBytes(ByteArray(12_000) { 7 })
                return YtDlpDownloader.ExecutionOutput(0, "", "")
            }

            override fun startStreamPipeline(
                target: String,
                outputFile: File,
                cancelToken: AtomicBoolean
            ): YtDlpDownloader.StreamProcesses {
                throw UnsupportedOperationException("Fallback test")
            }

            override fun startStreamPipeline(
                target: String,
                outputFile: File,
                cancelToken: AtomicBoolean,
                durationMs: Long
            ): YtDlpDownloader.StreamProcesses {
                seenDuration.set(durationMs.toInt())
                throw UnsupportedOperationException("Trigger fallback")
            }
        }

        val dl = YtDlpDownloader(executor = exec)
        val resultRef = AtomicReference<YtDlpDownloader.DownloadResult?>(null)
        dl.streamAndDownload(
            urlOrQuery = "https://www.youtube.com/watch?v=4NRXx6U8ABQ",
            outputFile = outFile,
            knownTitle = "Blinding Lights",
            knownArtist = "The Weeknd",
            knownDurationMs = 200_000L,
            onComplete = {
                resultRef.set(it)
                latch.countDown()
            },
            onError = { latch.countDown() }
        )

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(200_000, seenDuration.get())
        assertTrue(resultRef.get()?.replacedByFallback == true)
    }

    // -------------------------------------------------------------------------
    // 2. Notification Next / Previous / Unified Queue Advancement
    // -------------------------------------------------------------------------

    @Test
    fun `QueueManager peekNextIndex and peekPreviousIndex handle OFF, ONE, and ALL cleanly`() {
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val t1 = Track("1", "One", "A", "Al", durationMs = 100_000, filePath = "/1.mp3")
        val t2 = Track("2", "Two", "A", "Al", durationMs = 100_000, filePath = "/2.mp3")
        val t3 = Track("3", "Three", "A", "Al", durationMs = 100_000, filePath = "/3.mp3")

        queueManager.setTracksAndPlay(listOf(t1, t2, t3), startIndex = 1, shuffle = false)
        assertEquals(2, queueManager.peekNextIndex(RepeatMode.OFF))
        assertEquals(2, queueManager.peekNextIndex(RepeatMode.ONE))
        assertEquals(0, queueManager.peekPreviousIndex(RepeatMode.OFF))

        queueManager.updateCurrentIndex(2)
        assertNull(queueManager.peekNextIndex(RepeatMode.OFF))
        assertEquals(0, queueManager.peekNextIndex(RepeatMode.ALL))

        queueManager.updateCurrentIndex(0)
        assertNull(queueManager.peekPreviousIndex(RepeatMode.OFF))
        assertEquals(2, queueManager.peekPreviousIndex(RepeatMode.ALL))
    }

    @Test
    fun `PlaybackController skipNext advances exactly once even in Repeat ONE and clamps seeks to downloaded boundary`() {
        val queueManager = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepo.settingsFlow } returns MutableStateFlow(
            UserSettings(repeatMode = RepeatMode.ONE, autoplayEnabled = false)
        )
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        every { musicRepo.allTracksFlow } returns MutableStateFlow(emptyList())

        val playback = PlaybackController(
            context = mockk(relaxed = true),
            queueManager = queueManager,
            musicRepository = musicRepo,
            playlistRepository = mockk(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        )

        val dir = newTempDir()
        val f1 = File(dir, "s1.mp3").apply { writeBytes(ByteArray(2048 + 120_000) { 1 }) }
        val track1 = Track(
            id = "s1",
            title = "Song 1",
            artist = "Artist 1",
            album = "Al",
            durationMs = 180_000L,
            filePath = f1.absolutePath,
            sourceUrl = "https://www.youtube.com/watch?v=11111111111",
            downloadStatus = DownloadStatus.STREAMING
        )
        val track2 = Track(
            id = "s2",
            title = "Song 2",
            artist = "Artist 2",
            album = "Al",
            durationMs = 180_000L,
            filePath = "",
            sourceUrl = "https://www.youtube.com/watch?v=22222222222",
            downloadStatus = DownloadStatus.NONE
        )
        val track3 = Track(
            id = "s3",
            title = "Song 3",
            artist = "Artist 3",
            album = "Al",
            durationMs = 180_000L,
            filePath = "",
            sourceUrl = "https://www.youtube.com/watch?v=33333333333",
            downloadStatus = DownloadStatus.NONE
        )

        queueManager.setTracksAndPlay(listOf(track1, track2, track3), startIndex = 0, shuffle = false)

        val session1 = GrowingDownloadRegistry.registerSession(
            trackId = track1.id,
            sourceUrl = track1.sourceUrl!!,
            title = track1.title,
            artist = track1.artist,
            filePath = f1.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 180_000L
        )

        val mockMediaController = mockk<MediaController>(relaxed = true)
        every { mockMediaController.currentMediaItemIndex } returns 0
        every { mockMediaController.duration } returns 180_000L
        every { mockMediaController.bufferedPosition } returns 1_000L

        // Inject mock MediaController for JVM controller unit verification
        val field = PlaybackController::class.java.getDeclaredField("mediaController")
        field.isAccessible = true
        field.set(playback, mockMediaController)

        val requestedStreams = mutableListOf<String>()
        playback.onNeedStreamTrack = { t -> requestedStreams.add(t.id) }

        try {
            // 1. Seek inside downloaded horizon (~4.2s) succeeds without entering beyond-buffer state;
            //    seeking past horizon passes full requested timestamp to ExoPlayer and marks buffering cleanly.
            playback.seekTo(2_500L)
            verify { mockMediaController.seekTo(0, 2_500L) }
            assertFalse(playback.playbackState.value.isBuffering)

            playback.seekTo(120_000L)
            verify { mockMediaController.seekTo(0, 120_000L) }
            assertTrue(playback.playbackState.value.isBuffering)
            assertTrue(playback.playbackState.value.playableLimitMs in 3_000L..5_500L)
            assertTrue(playback.playbackState.value.streamStatusMessage?.contains("Buffering") == true)

            // 2. Manual skipNext (e.g. from Notification ForwardingPlayer) must advance s1 -> s2 even in Repeat ONE,
            //    cancel s1's stream download, and trigger streaming for s2 without skipping over s2!
            playback.skipNext()
            assertEquals(1, queueManager.currentIndex.value)
            assertEquals("s2", playback.playbackState.value.currentTrack?.id)
            assertTrue(session1.isCancelled.get())
            assertEquals(listOf("s2"), requestedStreams)

            // 3. Second skipNext steps cleanly from s2 -> s3 (no duplicate skipping)
            playback.skipNext()
            assertEquals(2, queueManager.currentIndex.value)
            assertEquals("s3", playback.playbackState.value.currentTrack?.id)
            assertEquals(listOf("s2", "s3"), requestedStreams)
        } finally {
            playback.release()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Native Spoopify Sharing Links (`https://open.spoopify/...`)
    // -------------------------------------------------------------------------

    @Test
    fun `SpoopifyLinkCodec builds canonical open_spoopify URLs and parses all deep link forms`() {
        val songUrl = SpoopifyLinkCodec.buildSongShareUrl("AbC123xyZ")
        val plUrl = SpoopifyLinkCodec.buildPlaylistShareUrl("Pl987654")
        assertEquals("https://spoopify.pages.dev/song/AbC123xyZ", songUrl)
        assertEquals("https://spoopify.pages.dev/playlist/Pl987654", plUrl)

        val songMsg = SpoopifyLinkCodec.buildSongShareMessage("Blinding Lights", "The Weeknd", "AbC123xyZ")
        assertTrue(songMsg.contains("https://spoopify.pages.dev/song/AbC123xyZ"))
        assertFalse(songMsg.contains("youtube.com"))
        assertFalse(songMsg.contains("spotify.com"))

        assertEquals(
            SpoopifyDeepLink.SharedSong("AbC123xyZ"),
            SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/song/AbC123xyZ?si=123")
        )
        assertEquals(
            SpoopifyDeepLink.SharedSong("AbC123xyZ"),
            SpoopifyLinkCodec.parseDeepLink("https://stbvqjxihectfrtaenyo.supabase.co/functions/v1/open-spoopify/song/AbC123xyZ?si=123")
        )
        assertEquals(
            SpoopifyDeepLink.SharedSong("AbC123xyZ"),
            SpoopifyLinkCodec.parseDeepLink("https://open.spoopify/song/AbC123xyZ?si=123")
        )
        assertEquals(
            SpoopifyDeepLink.SharedSong("AbC123xyZ"),
            SpoopifyLinkCodec.parseDeepLink("spoopify://song/AbC123xyZ")
        )
        assertEquals(
            SpoopifyDeepLink.SharedPlaylist("Pl987654"),
            SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/playlist/Pl987654/")
        )
        assertEquals(
            SpoopifyDeepLink.SharedPlaylist("Pl987654"),
            SpoopifyLinkCodec.parseDeepLink("https://stbvqjxihectfrtaenyo.supabase.co/functions/v1/open-spoopify/playlist/Pl987654/")
        )
        assertEquals(
            SpoopifyDeepLink.SharedPlaylist("Pl987654"),
            SpoopifyLinkCodec.parseDeepLink("https://open.spoopify/playlist/Pl987654/")
        )
        assertEquals(
            SpoopifyDeepLink.SharedPlaylist("Pl987654"),
            SpoopifyLinkCodec.parseDeepLink("spoopify://playlist/Pl987654")
        )
        assertEquals(
            SpoopifyDeepLink.JamInvite("ABCD1234", "9999"),
            SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/jam/abcd1234?pass=9999")
        )
        assertEquals(
            SpoopifyDeepLink.JamInvite("ABCD1234", "9999"),
            SpoopifyLinkCodec.parseDeepLink("https://open.spoopify/jam/abcd1234?pass=9999")
        )
        assertNull(SpoopifyLinkCodec.parseDeepLink("https://example.com/other"))

        // Private phone filesystem paths must never leak into shared artwork URLs
        assertNull(SpoopifyLinkCodec.resolvePublicArtworkUrl("/data/user/0/com.spoopify.music/cache/art.jpg", null))
        assertEquals(
            "https://i.ytimg.com/vi/4NRXx6U8ABQ/hqdefault.jpg",
            SpoopifyLinkCodec.resolvePublicArtworkUrl(
                "/data/user/0/com.spoopify.music/cache/art.jpg",
                "https://www.youtube.com/watch?v=4NRXx6U8ABQ"
            )
        )
    }

    @Test
    fun `ShareRepository publishes ordered playlist snapshot without local paths and resolves cross-device JSON`() = runTest {
        val dir = newTempDir()
        val mockPrefs = mockk<android.content.SharedPreferences>(relaxed = true)
        val mockEditor = mockk<android.content.SharedPreferences.Editor>(relaxed = true)
        val storedMap = mutableMapOf<String, String?>()
        every { mockPrefs.getString(any(), any()) } answers {
            storedMap[firstArg()] ?: secondArg()
        }
        every { mockPrefs.edit() } returns mockEditor
        every { mockEditor.putString(any(), any()) } answers {
            storedMap[firstArg()] = secondArg()
            mockEditor
        }

        val mockContext = mockk<android.content.Context>(relaxed = true)
        every { mockContext.applicationContext } returns mockContext
        every { mockContext.getSharedPreferences(any(), any()) } returns mockPrefs

        val capturedRequests = mutableListOf<Triple<String, String, String?>>()
        val remotePlaylistJson = AtomicReference("")
        val remoteSongJson = AtomicReference("")
        var simulatedSongMismatchOnce = true

        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val bodyText = req.body?.let { rb ->
                    val b = Buffer()
                    rb.writeTo(b)
                    b.readUtf8()
                }.orEmpty()
                val authHeader = req.header("Authorization")
                assertFalse(
                    "sb_publishable_ key must never be sent in Authorization header",
                    authHeader?.contains("sb_publishable_") == true
                )
                assertEquals("sb_publishable_test_key", req.header("apikey"))
                capturedRequests.add(Triple(req.url.encodedPath, bodyText, authHeader))

                val (code, respBody) = when {
                    req.url.encodedPath.endsWith("/rest/v1/rpc/publish_shared_playlist") -> {
                        val obj = JsonParser.parseString(bodyText).asJsonObject
                        val row = com.google.gson.JsonObject().apply {
                            add("share_id", obj.get("p_share_id"))
                            add("name", obj.get("p_name"))
                            add("description", obj.get("p_description"))
                            add("artwork_url", obj.get("p_artwork_url"))
                            add("tracks", obj.get("p_tracks"))
                            addProperty("track_count", obj.getAsJsonArray("p_tracks").size())
                            add("total_duration_ms", obj.get("p_total_duration_ms"))
                        }
                        remotePlaylistJson.set("[${row}]")
                        200 to row.toString()
                    }
                    req.url.encodedPath.endsWith("/rest/v1/rpc/get_shared_playlist") -> {
                        val obj = JsonParser.parseString(bodyText).asJsonObject
                        val id = obj.get("p_share_id").asString
                        if (id == "missing999") 200 to "[]" else 200 to remotePlaylistJson.get()
                    }
                    req.url.encodedPath.endsWith("/rest/v1/rpc/publish_shared_song") -> {
                        if (simulatedSongMismatchOnce) {
                            simulatedSongMismatchOnce = false
                            400 to """{"code":"P0001","message":"Share link ownership mismatch"}"""
                        } else {
                            val obj = JsonParser.parseString(bodyText).asJsonObject
                            val row = com.google.gson.JsonObject().apply {
                                add("share_id", obj.get("p_share_id"))
                                add("title", obj.get("p_title"))
                                add("artist", obj.get("p_artist"))
                                add("album", obj.get("p_album"))
                                add("duration_ms", obj.get("p_duration_ms"))
                                add("artwork_url", obj.get("p_artwork_url"))
                                add("resolve_query", obj.get("p_resolve_query"))
                                add("source_url", obj.get("p_source_url"))
                                add("mime_hint", obj.get("p_mime_hint"))
                            }
                            remoteSongJson.set("[${row}]")
                            200 to row.toString()
                        }
                    }
                    req.url.encodedPath.endsWith("/rest/v1/rpc/get_shared_song") -> {
                        val obj = JsonParser.parseString(bodyText).asJsonObject
                        val id = obj.get("p_share_id").asString
                        if (id == "missing999") 200 to "[]" else 200 to remoteSongJson.get()
                    }
                    else -> 404 to """{"code":"PGRST205","message":"Direct table access disabled"}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(respBody.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val authClient = mockk<SupabaseAuthClient>(relaxed = true)
        every { authClient.currentSessionOrNull() } returns null

        val repo = ShareRepository(
            context = mockContext,
            authClient = authClient,
            config = SupabaseConfig(url = "https://example.supabase.co", publishableKey = "sb_publishable_test_key"),
            httpClient = httpClient
        )

        val pl = Playlist(id = "local-pl-1", name = "Roadtrip", description = "Night drive", artworkPath = "/data/local/art.jpg")
        val tracks = listOf(
            Track("lt1", "First Song", "Artist One", "Al", durationMs = 150_000L, filePath = File(dir, "a.mp3").absolutePath, artworkPath = "/data/local/a.jpg"),
            Track("lt2", "Second Song", "Artist Two", "Al", durationMs = 210_000L, filePath = File(dir, "b.mp3").absolutePath, sourceUrl = "https://www.youtube.com/watch?v=4NRXx6U8ABQ")
        )

        val published = repo.publishPlaylistShare(pl, tracks)
        assertTrue(published.syncedRemotely)
        assertTrue(published.shareUrl.startsWith("https://spoopify.pages.dev/playlist/"))
        assertNotEquals("local-pl-1", published.shareId)
        assertEquals("/rest/v1/rpc/publish_shared_playlist", capturedRequests.first().first)

        // Ensure no local phone filesystem paths leaked into the published RPC body
        val rpcBody = capturedRequests.first().second
        assertFalse(rpcBody.contains("/data/local/"))

        // Resolving from a second device uses /rest/v1/rpc/get_shared_playlist and preserves track order
        val fetched = repo.fetchSharedPlaylist(published.shareId)
        assertTrue(fetched.isSuccess)
        assertTrue(capturedRequests.any { it.first == "/rest/v1/rpc/get_shared_playlist" })
        val payload = fetched.getOrThrow()
        assertEquals("Roadtrip", payload.name)
        assertEquals(2, payload.tracks.size)
        assertEquals("First Song", payload.tracks[0].title)
        assertEquals(0, payload.tracks[0].position)
        assertEquals("Second Song", payload.tracks[1].title)
        assertEquals(1, payload.tracks[1].position)
        assertEquals("https://i.ytimg.com/vi/4NRXx6U8ABQ/hqdefault.jpg", payload.tracks[1].artworkUrl)

        // Song publishing retries with fresh binding on ownership mismatch, then resolves via /rest/v1/rpc/get_shared_song
        val song = tracks[1]
        val publishedSong = repo.publishSongShare(song)
        assertTrue(publishedSong.syncedRemotely)
        assertTrue(publishedSong.shareUrl.startsWith("https://spoopify.pages.dev/song/"))
        val fetchedSong = repo.fetchSharedSong(publishedSong.shareId)
        assertTrue(fetchedSong.isSuccess)
        assertTrue(capturedRequests.any { it.first == "/rest/v1/rpc/get_shared_song" })
        assertEquals("Second Song", fetchedSong.getOrThrow().title)

        // Missing or short invalid links return explicit failures cleanly
        val missingPl = repo.fetchSharedPlaylist("missing999")
        assertTrue(missingPl.isFailure)
        val missingSong = repo.fetchSharedSong("missing999")
        assertTrue(missingSong.isFailure)
        val shortInvalid = repo.fetchSharedSong("bad")
        assertTrue(shortInvalid.isFailure)
    }

    @Test
    fun `shared song matching, error retry state, and search action queueing operate on exact selected tracks`() {
        val localTrack = Track(
            id = "lib-1",
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up, We're Dreaming",
            durationMs = 243_000L,
            filePath = "/storage/emulated/0/Music/midnight.mp3",
            sourceUrl = "https://www.youtube.com/watch?v=dX3k_QDnzHE",
            isFavorite = true
        )
        val matchedByUrl = SpoopifyLinkCodec.findMatchingLibraryTrack(
            tracks = listOf(localTrack),
            title = "Different Title",
            artist = "Different Artist",
            sourceUrl = "HTTPS://www.youtube.com/watch?v=dX3k_QDnzHE"
        )
        assertEquals("lib-1", matchedByUrl?.id)
        assertTrue(matchedByUrl?.isFavorite == true)

        val matchedByMeta = SpoopifyLinkCodec.findMatchingLibraryTrack(
            tracks = listOf(localTrack),
            title = "midnight city",
            artist = "m83",
            sourceUrl = null
        )
        assertEquals("lib-1", matchedByMeta?.id)
        assertNull(SpoopifyLinkCodec.findMatchingLibraryTrack(listOf(localTrack), "Unknown", "Artist", null))

        // Error state retains shareId for one-tap retry
        val errState = com.spoopify.music.sharing.SharedContentUiState.Error(
            kind = "song",
            message = "Network timeout",
            shareId = "AbC123xyZ"
        )
        assertEquals("AbC123xyZ", errState.shareId)
        assertEquals("song", errState.kind)

        // QueueManager.playNext vs addToQueue from search / shared song overflow menus targets exact song
        val qm = QueueManager(
            queueDao = mockk<QueueDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            playlistRepository = mockk<PlaylistRepository>(relaxed = true)
        )
        val t1 = Track("id1", "Current", "Artist A", "Album", durationMs = 180_000L, filePath = "/tmp/1.mp3")
        val t2 = Track("id2", "Existing Next", "Artist B", "Album", durationMs = 190_000L, filePath = "/tmp/2.mp3")
        val searchChosen = Track(
            id = "search-picked",
            title = "Search Result Pick",
            artist = "Provider Artist",
            album = "Spotify",
            durationMs = 200_000L,
            filePath = "",
            sourceUrl = "https://www.youtube.com/watch?v=4NRXx6U8ABQ",
            downloadStatus = DownloadStatus.NONE
        )
        val queueEnd = Track(
            id = "search-end",
            title = "Queued Last",
            artist = "Provider Artist",
            album = "SoundCloud",
            durationMs = 210_000L,
            filePath = "",
            sourceUrl = "https://soundcloud.com/example/track",
            downloadStatus = DownloadStatus.NONE
        )

        qm.setTracksAndPlay(listOf(t1, t2), startIndex = 0, shuffle = false, sourceLabel = "Library")
        qm.playNext(searchChosen)
        qm.addToQueue(queueEnd)

        val q = qm.queue.value
        assertEquals(listOf("id1", "search-picked", "id2", "search-end"), q.map { it.id })
        assertTrue(searchChosen.isStreamable)
        assertFalse(searchChosen.isLocalAudioReady(false))
    }
}
