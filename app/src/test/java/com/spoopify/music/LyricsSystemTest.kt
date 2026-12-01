package com.spoopify.music

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.spoopify.music.audio.AudioEffectsManager
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.PlaybackController
import com.spoopify.music.audio.QueueManager
import com.spoopify.music.data.prefs.SettingsRepository
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.Track
import com.spoopify.music.lyrics.LocalSidecarLyricsProvider
import com.spoopify.music.lyrics.LrcParser
import com.spoopify.music.lyrics.LrclibLyricsProvider
import com.spoopify.music.lyrics.LyricsCacheStore
import com.spoopify.music.lyrics.LyricsCandidate
import com.spoopify.music.lyrics.LyricsDocument
import com.spoopify.music.lyrics.LyricsMatcher
import com.spoopify.music.lyrics.LyricsMode
import com.spoopify.music.lyrics.LyricsProvider
import com.spoopify.music.lyrics.LyricsQuery
import com.spoopify.music.lyrics.LyricsRepository
import com.spoopify.music.lyrics.LyricsSynchronizer
import com.spoopify.music.lyrics.LyricsUiState
import com.spoopify.music.lyrics.ProviderOutcome
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsSystemTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val createdDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun cleanup() {
        GrowingDownloadRegistry.cancelAll()
        createdDirs.forEach { runCatching { it.deleteRecursively() } }
        createdDirs.clear()
        Dispatchers.resetMain()
    }

    private fun newTempDir(): File = createTempDirectory("spoopify_lyrics_test_").toFile().also {
        createdDirs.add(it)
    }

    // -------------------------------------------------------------------------
    // 1. LRC Parsing & Timestamp Parsing
    // -------------------------------------------------------------------------

    @Test
    fun `LrcParser parses timestamps, multi-tag lines, offsets, and enhanced word tags accurately`() {
        assertEquals(0L, LrcParser.parseTimestampMs("[00:00.00]"))
        assertEquals(12_340L, LrcParser.parseTimestampMs("[00:12.34]"))
        assertEquals(65_500L, LrcParser.parseTimestampMs("[01:05.5]"))
        assertEquals(123_456L, LrcParser.parseTimestampMs("[02:03.456]"))
        assertEquals(3_661_000L, LrcParser.parseTimestampMs("[01:01:01]"))
        assertNull(LrcParser.parseTimestampMs("[01:99.00]")) // invalid seconds >= 60

        val raw = """
            [ti:Blinding Lights]
            [ar:The Weeknd]
            [offset:+250]
            [00:10.50]<00:10.50>I've been <00:11.00>tryna call
            [00:15.00][01:10.25]Repeated chorus line
            [00:08.00]Earlier intro line
            [00:22.00]
        """.trimIndent()

        val parsed = LrcParser.parseLrc(raw)
        assertEquals(250L, parsed.lrcOffsetMs)
        assertEquals(4, parsed.lines.size)
        assertEquals(8_000L to "Earlier intro line", parsed.lines[0].timeMs to parsed.lines[0].text)
        assertEquals(10_500L to "I've been tryna call", parsed.lines[1].timeMs to parsed.lines[1].text)
        assertEquals(15_000L to "Repeated chorus line", parsed.lines[2].timeMs to parsed.lines[2].text)
        assertEquals(70_250L to "Repeated chorus line", parsed.lines[3].timeMs to parsed.lines[3].text)
    }

    @Test
    fun `LrcParser parses plain text lyrics cleanly and collapses excessive blank gaps`() {
        val plain = LrcParser.parsePlainTextLines(
            "\n\nVerse 1 line A\r\nVerse 1 line B\n\n\n\nChorus line\n\n"
        )
        assertEquals(listOf("Verse 1 line A", "Verse 1 line B", "", "Chorus line"), plain)
    }

    // -------------------------------------------------------------------------
    // 2. Metadata Cleaning & Accurate Matching (Rejecting Remixes/Live/Sped-up)
    // -------------------------------------------------------------------------

    @Test
    fun `LyricsMatcher prioritizes studio match and rejects remix live sped-up and wrong-artist candidates`() {
        val noisyTrack = Track(
            id = "t1",
            title = "The Weeknd - Blinding Lights (Official Audio)",
            artist = "TheWeekndVEVO",
            album = "Online",
            durationMs = 200_000L,
            filePath = "/tmp/bl.mp3"
        )
        val query = LyricsQuery.fromTrack(noisyTrack)
        assertEquals("Blinding Lights", query.cleanTitle)
        assertEquals("The Weeknd", query.cleanArtist)
        assertEquals("", query.cleanAlbum)

        val candidates = listOf(
            LyricsCandidate("LRCLIB", "Blinding Lights (Sped Up)", "The Weeknd", "", 160, false, "[00:05.00]Sped", "Sped"),
            LyricsCandidate("LRCLIB", "Blinding Lights (Remix)", "The Weeknd", "", 200, false, "[00:05.00]Remix", "Remix"),
            LyricsCandidate("LRCLIB", "Blinding Lights (Live at Coachella)", "The Weeknd", "", 210, false, "[00:05.00]Live", "Live"),
            LyricsCandidate("LRCLIB", "Blinding Lights", "Completely Different Artist", "", 200, false, "[00:05.00]Wrong artist", "Wrong"),
            LyricsCandidate("LRCLIB", "Blinding Lights", "The Weeknd", "After Hours", 200, false, null, "Plain studio lyrics"),
            LyricsCandidate("LRCLIB", "Blinding Lights", "The Weeknd", "After Hours", 201, false, "[00:27.00]I've been tryna call\n[00:31.00]I've been on my own for long enough", "Synced studio")
        )

        val decision = LyricsMatcher.selectBestMatch(query, candidates)
        assertTrue(decision is LyricsMatcher.MatchDecision.Matched)
        val matched = (decision as LyricsMatcher.MatchDecision.Matched).winner
        assertTrue(matched.parsedLrc.isValid)
        assertEquals(201, matched.candidate.durationSec)
    }

    @Test
    fun `LyricsMatcher rejects mismatched variants and allows matching remix when requested`() {
        val originalQuery = LyricsQuery.fromTrack(
            Track("t_orig", "Levitating", "Dua Lipa", "Future Nostalgia", durationMs = 203_000L, filePath = "/tmp/1.mp3")
        )
        val onlyRemixAndLive = listOf(
            LyricsCandidate("LRCLIB", "Levitating (Remix)", "Dua Lipa", "Club", 203, false, "[00:01.00]a\n[00:02.00]b", "a\nb"),
            LyricsCandidate("LRCLIB", "Levitating (Instrumental)", "Dua Lipa", "", 203, true, "[00:01.00]inst", "inst")
        )
        assertEquals(LyricsMatcher.MatchDecision.NoMatch, LyricsMatcher.selectBestMatch(originalQuery, onlyRemixAndLive))

        val remixQuery = LyricsQuery.fromTrack(
            Track("t_rmx", "Levitating (Remix)", "Dua Lipa", "", durationMs = 203_000L, filePath = "/tmp/2.mp3")
        )
        val remixMatch = LyricsMatcher.selectBestMatch(remixQuery, onlyRemixAndLive)
        assertTrue(remixMatch is LyricsMatcher.MatchDecision.Matched)
        assertEquals("Levitating (Remix)", (remixMatch as LyricsMatcher.MatchDecision.Matched).winner.candidate.trackName)
    }

    // -------------------------------------------------------------------------
    // 3. Synchronization, Speed/Pause/Progressive/Seek Transitions & Tapped Seeking
    // -------------------------------------------------------------------------

    @Test
    fun `LyricsSynchronizer tracks active line across intro, seeks, pause-resume, and timing offsets`() {
        val parsed = LrcParser.parseLrc(
            """
            [offset:+500]
            [00:05.00]Line 0
            [00:10.00]Line 1
            [00:18.50]Line 2
            """.trimIndent()
        )
        val lines = parsed.lines

        // Without offset: before 5000ms -> -1
        assertEquals(-1, LyricsSynchronizer.findActiveLineIndex(lines, 4_200L, offsetMs = 0L))
        // With LRC header +500ms offset: 4_500 + 500 = 5_000ms -> Line 0!
        assertEquals(0, LyricsSynchronizer.findActiveLineIndex(lines, 4_500L, offsetMs = parsed.lrcOffsetMs))
        // User offset nudge -1_000ms delays line transition
        assertEquals(0, LyricsSynchronizer.findActiveLineIndex(lines, 10_200L, offsetMs = parsed.lrcOffsetMs - 1_000L))
        // Seek forward directly to 19_000ms -> Line 2
        assertEquals(2, LyricsSynchronizer.findActiveLineIndex(lines, 19_000L))
        // Seek backward to 11_000ms -> Line 1
        assertEquals(1, LyricsSynchronizer.findActiveLineIndex(lines, 11_000L))
    }

    @Test
    fun `PlaybackController seekToAndPlay seeks to tapped lyric line and resumes playback if paused`() {
        GrowingDownloadRegistry.cancelAll()
        val mockCtx = mockk<Context>(relaxed = true)
        val queueManager = QueueManager(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepo.settingsFlow } returns flowOf(UserSettings())
        val effectsManager = mockk<AudioEffectsManager>(relaxed = true)
        val controller = PlaybackController(mockCtx, queueManager, mockk(relaxed = true), mockk(relaxed = true), settingsRepo, effectsManager)

        val progressiveFile = File(newTempDir(), "prog.mp3").apply { writeBytes(ByteArray(2048 + 200_000) { 0x11 }) }
        val track = Track(
            id = "tap-sync-1",
            title = "Progressive Song",
            artist = "Artist",
            album = "Online",
            durationMs = 180_000L,
            filePath = progressiveFile.absolutePath,
            downloadStatus = DownloadStatus.STREAMING
        )
        queueManager.setTracksAndPlay(listOf(track), startIndex = 0, shuffle = false)
        GrowingDownloadRegistry.registerSession(
            trackId = track.id,
            sourceUrl = "https://youtube.com/watch?v=tap1",
            title = track.title,
            artist = track.artist,
            filePath = progressiveFile.absolutePath,
            isStreamPlayback = true,
            bitrateKbps = 192,
            durationMs = 180_000L
        )

        val mockMedia = mockk<MediaController>(relaxed = true)
        every { mockMedia.currentMediaItemIndex } returns 0
        every { mockMedia.duration } returns 180_000L
        every { mockMedia.bufferedPosition } returns 2_000L
        every { mockMedia.isPlaying } returns false
        every { mockMedia.mediaItemCount } returns 1
        every { mockMedia.playbackState } returns Player.STATE_READY

        val field = PlaybackController::class.java.getDeclaredField("mediaController")
        field.isAccessible = true
        field.set(controller, mockMedia)

        try {
            // Tapping line within downloaded buffer seeks directly and starts playing because player was paused
            controller.seekToAndPlay(3_200L)
            verify { mockMedia.seekTo(0, 3_200L) }
            verify { mockMedia.play() }
            assertEquals(3_200L, controller.playbackState.value.positionMs)

            // Tapping a later lyric line beyond downloaded horizon during progressive playback buffers smoothly
            controller.seekToAndPlay(95_000L)
            verify { mockMedia.seekTo(0, 95_000L) }
            assertTrue(controller.playbackState.value.isBuffering)
        } finally {
            controller.release()
        }
    }

    // -------------------------------------------------------------------------
    // 4. LRCLIB HTTP Provider (Synced, Plain Fallback, Instrumental, 404, Network Error)
    // -------------------------------------------------------------------------

    @Test
    fun `LrclibLyricsProvider supports synced get, plain search fallback, instrumental, 404, and clean errors`() = runTest {
        val nextResponse = AtomicInteger(0)
        var lastUserAgent: String? = null
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    s.use { sock ->
                        val reader = sock.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                            if (h.startsWith("User-Agent:", ignoreCase = true)) {
                                lastUserAgent = h.substringAfter(':').trim()
                            }
                        }
                        val out = BufferedOutputStream(sock.getOutputStream())
                        val mode = nextResponse.get()
                        val (status, json) = when (mode) {
                            1 -> "200 OK" to """{"trackName":"Starboy","artistName":"The Weeknd","albumName":"Starboy","duration":230,"instrumental":false,"syncedLyrics":"[00:15.00]I'm tryna put you in the worst mood\n[00:20.00]P1 cleaner than your church shoes","plainLyrics":"I'm tryna put you in the worst mood"}"""
                            2 -> if (reqLine.startsWith("GET /api/get")) {
                                "404 Not Found" to """{"statusCode":404}"""
                            } else {
                                "200 OK" to """[{"trackName":"Plain Track","artistName":"Indie Artist","albumName":"EP","duration":185,"instrumental":false,"syncedLyrics":null,"plainLyrics":"Line one\nLine two"}]"""
                            }
                            3 -> if (reqLine.startsWith("GET /api/get")) {
                                "200 OK" to """{"trackName":"Orion","artistName":"Metallica","duration":507,"instrumental":true,"syncedLyrics":null,"plainLyrics":null}"""
                            } else {
                                "200 OK" to "[]"
                            }
                            4 -> if (reqLine.startsWith("GET /api/get")) "404 Not Found" to "{}" else "200 OK" to "[]"
                            else -> "503 Service Unavailable" to "oops"
                        }
                        val body = json.toByteArray()
                        out.write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(body)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            val provider = LrclibLyricsProvider(
                httpClient = OkHttpClient(),
                baseUrl = "http://127.0.0.1:${server.localPort}"
            )

            // 1. Exact Synced match
            nextResponse.set(1)
            val q1 = LyricsQuery.fromTrack(Track("1", "Starboy", "The Weeknd", "Starboy", durationMs = 230_000L, filePath = "/tmp/1.mp3"))
            val r1 = provider.fetch(q1)
            assertTrue(r1 is ProviderOutcome.Found)
            assertEquals(LyricsMode.SYNCED, (r1 as ProviderOutcome.Found).document.mode)
            assertTrue(lastUserAgent?.contains("SpoopifyMusic") == true)

            // 2. Plain fallback via /api/search
            nextResponse.set(2)
            val q2 = LyricsQuery.fromTrack(Track("2", "Plain Track", "Indie Artist", "", durationMs = 185_000L, filePath = "/tmp/2.mp3"))
            val r2 = provider.fetch(q2)
            assertTrue(r2 is ProviderOutcome.Found)
            assertEquals(LyricsMode.PLAIN, (r2 as ProviderOutcome.Found).document.mode)

            // 3. Instrumental
            nextResponse.set(3)
            val q3 = LyricsQuery.fromTrack(Track("3", "Orion", "Metallica", "", durationMs = 507_000L, filePath = "/tmp/3.mp3"))
            assertTrue(provider.fetch(q3) is ProviderOutcome.Instrumental)

            // 4. Not Found
            nextResponse.set(4)
            assertTrue(provider.fetch(q2) is ProviderOutcome.NotFound)

            // 5. Server Error -> Clean user message (no raw HTTP stacktrace)
            nextResponse.set(5)
            val err = provider.fetch(q2)
            assertTrue(err is ProviderOutcome.NetworkError)
            assertFalse((err as ProviderOutcome.NetworkError).userMessage.contains("Exception"))
        } finally {
            server.close()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Persistent Cache Identity, Expiration, Offline Availability & Error Non-Caching
    // -------------------------------------------------------------------------

    @Test
    fun `LyricsCacheStore keys by full song identity, persists across reloads, and serves stale lyrics offline`() {
        val dir = newTempDir()
        val fakeClock = AtomicLong(1_000_000L)
        val store1 = LyricsCacheStore(
            cacheRootDir = dir,
            foundTtlMs = 10_000L,
            unavailableTtlMs = 2_000L,
            clockMs = { fakeClock.get() }
        )

        val tSameTitle1 = LyricsQuery.fromTrack(Track("a", "Intro", "Artist One", "Album A", durationMs = 120_000L, filePath = "/a.mp3"))
        val tSameTitle2 = LyricsQuery.fromTrack(Track("b", "Intro", "Artist Two", "Album B", durationMs = 140_000L, filePath = "/b.mp3"))
        val untagged1 = LyricsQuery.fromTrack(Track("u1", "Track 01", "Unknown Artist", "", filePath = "/m/1.mp3", fileHash = "h1"))
        val untagged2 = LyricsQuery.fromTrack(Track("u2", "Track 01", "Unknown Artist", "", filePath = "/m/2.mp3", fileHash = "h2"))

        assertNotEquals("Same title by different artists must not share cache key", tSameTitle1.cacheKeyIdentity, tSameTitle2.cacheKeyIdentity)
        assertNotEquals("Untagged tracks with same title must be disambiguated", untagged1.cacheKeyIdentity, untagged2.cacheKeyIdentity)

        val doc = LyricsDocument(
            cacheKey = tSameTitle1.cacheKeyIdentity,
            trackTitle = "Intro",
            trackArtist = "Artist One",
            mode = LyricsMode.SYNCED,
            syncedLines = listOf(com.spoopify.music.lyrics.LyricsLine(1000L, "Hello world")),
            plainLines = listOf("Hello world"),
            sourceProvider = "LRCLIB"
        )
        store1.saveDocument(doc)
        store1.updateUserOffset(doc.cacheKey, 400L)

        // Fresh cold reload (simulates app restart offline)
        val store2 = LyricsCacheStore(cacheRootDir = dir, foundTtlMs = 10_000L, unavailableTtlMs = 2_000L, clockMs = { fakeClock.get() })
        val freshHit = store2.get(doc.cacheKey, isOnline = false)
        assertTrue(freshHit is LyricsCacheStore.LookupResult.Found)
        assertEquals(400L, (freshHit as LyricsCacheStore.LookupResult.Found).userOffsetMs)
        assertFalse(freshHit.needsBackgroundRefresh)

        // Advance past foundTtlMs (10s -> +20s): offline STILL serves cleanly; online flags refresh
        fakeClock.addAndGet(20_000L)
        val offlineExpiredHit = store2.get(doc.cacheKey, isOnline = false)
        assertTrue(offlineExpiredHit is LyricsCacheStore.LookupResult.Found)
        assertFalse((offlineExpiredHit as LyricsCacheStore.LookupResult.Found).needsBackgroundRefresh)

        val onlineExpiredHit = store2.get(doc.cacheKey, isOnline = true)
        assertTrue(onlineExpiredHit is LyricsCacheStore.LookupResult.Found)
        assertTrue((onlineExpiredHit as LyricsCacheStore.LookupResult.Found).needsBackgroundRefresh)

        // Unavailable expires after unavailableTtlMs when online so new uploads can retry
        store2.saveUnavailable(tSameTitle2, isInstrumental = false)
        assertTrue(store2.get(tSameTitle2.cacheKeyIdentity, isOnline = true) is LyricsCacheStore.LookupResult.Unavailable)
        fakeClock.addAndGet(5_000L)
        assertTrue(store2.get(tSameTitle2.cacheKeyIdentity, isOnline = true) is LyricsCacheStore.LookupResult.Miss)
    }

    // -------------------------------------------------------------------------
    // 6. LyricsRepository: Deduplication, Cancellation on Song Switch, Local Sidecar, Progressive->Completed Continuity
    // -------------------------------------------------------------------------

    @Test
    fun `LyricsRepository deduplicates concurrent requests, cancels obsolete track fetches, and loads local sidecar offline`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dir = newTempDir()
        val cache = LyricsCacheStore(File(dir, "cache"))

        val remoteCalls = AtomicInteger(0)
        val cancelledCalls = AtomicInteger(0)
        val provider = object : LyricsProvider {
            override val name = "FakeProvider"
            override val isRemote = true
            override suspend fun fetch(query: LyricsQuery): ProviderOutcome {
                val callNum = remoteCalls.incrementAndGet()
                return try {
                    if (query.trackId == "slow-song") {
                        delay(5_000L)
                    } else {
                        delay(50L)
                    }
                    if (query.trackId == "err-song") {
                        ProviderOutcome.NetworkError(false, "Temporary error")
                    } else {
                        ProviderOutcome.Found(
                            LyricsDocument(
                                cacheKey = query.cacheKeyIdentity,
                                trackTitle = query.cleanTitle,
                                trackArtist = query.cleanArtist,
                                mode = LyricsMode.SYNCED,
                                syncedLines = listOf(com.spoopify.music.lyrics.LyricsLine(1000L, "Line for ${query.trackId} (#$callNum)")),
                                plainLines = listOf("Line for ${query.trackId}"),
                                sourceProvider = name
                            )
                        )
                    }
                } catch (ce: CancellationException) {
                    cancelledCalls.incrementAndGet()
                    throw ce
                }
            }
        }

        val repo = LyricsRepository(
            cacheStore = cache,
            providers = listOf(LocalSidecarLyricsProvider(dispatcher), provider),
            isOnline = { true },
            ioDispatcher = dispatcher
        )

        try {
            // A. Duplicate concurrent requests for exact same song coalesce into 1 network call
            val t1 = Track("t1", "Song One", "Artist A", "Al", durationMs = 200_000L, filePath = "/tmp/one.mp3")
            val d1 = async { repo.loadLyrics(t1, allowRemote = true) }
            val d2 = async { repo.loadLyrics(t1, allowRemote = true) }
            advanceUntilIdle()
            val s1 = d1.await()
            val s2 = d2.await()
            assertEquals(1, remoteCalls.get())
            assertTrue(s1 is LyricsUiState.Ready && s2 is LyricsUiState.Ready)

            // Subsequent fetch uses cache cleanly (0 extra calls), even when downloadStatus upgrades STREAMING -> COMPLETED
            val streamingCopy = t1.copy(downloadStatus = DownloadStatus.STREAMING)
            val completedCopy = t1.copy(downloadStatus = DownloadStatus.COMPLETED)
            repo.setLyricsScreenVisible(true)
            repo.onActiveTrackChanged(streamingCopy)
            advanceUntilIdle()
            repo.onActiveTrackChanged(completedCopy)
            advanceUntilIdle()
            assertEquals(1, remoteCalls.get())

            // B. Rapid switch from slow song to fast song cancels obsolete request so slow song cannot clobber state
            val slowTrack = Track("slow-song", "Slow Song", "Slow Artist", "", durationMs = 180_000L, filePath = "/tmp/slow.mp3")
            val fastTrack = Track("fast-song", "Fast Song", "Fast Artist", "", durationMs = 180_000L, filePath = "/tmp/fast.mp3")
            repo.onActiveTrackChanged(slowTrack)
            testScheduler.advanceTimeBy(100L) // slow request now in-flight inside delay(5000)
            repo.onActiveTrackChanged(fastTrack)
            advanceUntilIdle()

            val activeState = repo.uiState.value
            assertTrue(activeState is LyricsUiState.Ready)
            assertEquals("Fast Song", (activeState as LyricsUiState.Ready).document.trackTitle)
            assertTrue("Expected cancelled obsolete fetch", cancelledCalls.get() >= 1)

            // C. Network error is NOT cached as unavailable -> can recover when retried later
            val errTrack = Track("err-song", "Broken Song", "Err Artist", "", durationMs = 180_000L, filePath = "/tmp/err.mp3")
            val errResult = repo.loadLyrics(errTrack, allowRemote = true)
            assertTrue(errResult is LyricsUiState.Error)
            assertTrue(cache.get(LyricsQuery.fromTrack(errTrack).cacheKeyIdentity, isOnline = true) is LyricsCacheStore.LookupResult.Miss)

            // D. Local .lrc sidecar loads offline without hitting remote provider!
            val localAudio = File(dir, "offline_track.mp3").apply { writeBytes(ByteArray(6000)) }
            File(dir, "offline_track.lrc").writeText("[00:02.00]Offline lyric line\n[00:06.00]Second offline line")
            val offlineTrack = Track("offline-local", "My Local Track", "Local Artist", "", durationMs = 120_000L, filePath = localAudio.absolutePath)
            val beforeOfflineCalls = remoteCalls.get()
            val offlineRepo = LyricsRepository(
                cacheStore = cache,
                providers = listOf(LocalSidecarLyricsProvider(dispatcher), provider),
                isOnline = { false },
                ioDispatcher = dispatcher
            )
            val localRes = offlineRepo.loadLyrics(offlineTrack, allowRemote = true)
            assertEquals(beforeOfflineCalls, remoteCalls.get())
            assertTrue(localRes is LyricsUiState.Ready)
            assertEquals("Offline lyric line", (localRes as LyricsUiState.Ready).document.syncedLines.first().text)

            // E. Uncached track when offline returns clean offline Error; timing offsets adjust & persist
            val uncached = Track("offline-miss", "Missing Song", "Missing Artist", "", durationMs = 150_000L, filePath = "/tmp/m.mp3")
            val offErr = offlineRepo.loadLyrics(uncached, allowRemote = true)
            assertTrue(offErr is LyricsUiState.Error)
            assertTrue((offErr as LyricsUiState.Error).isOffline)

            offlineRepo.setLyricsScreenVisible(true)
            offlineRepo.onActiveTrackChanged(offlineTrack)
            advanceUntilIdle()
            offlineRepo.adjustTimingOffset(500L)
            val shifted = offlineRepo.uiState.value as LyricsUiState.Ready
            assertEquals(500L, shifted.userOffsetMs)
            assertEquals(1, LyricsSynchronizer.findActiveLineIndex(shifted.document.syncedLines, 5_600L, shifted.effectiveOffsetMs))
            offlineRepo.resetTimingOffset()
            assertEquals(0L, (offlineRepo.uiState.value as LyricsUiState.Ready).userOffsetMs)

            offlineRepo.release()
        } finally {
            repo.release()
        }
    }
}
