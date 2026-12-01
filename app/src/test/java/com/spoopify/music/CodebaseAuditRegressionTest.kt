package com.spoopify.music

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.room.Transaction
import androidx.room.Upsert
import com.spoopify.music.audio.AudioEffectsManager
import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.audio.PlaybackController
import com.spoopify.music.audio.QueueManager
import com.spoopify.music.data.db.dao.ImportJobDao
import com.spoopify.music.data.db.dao.PlaylistDao
import com.spoopify.music.data.db.dao.QueueDao
import com.spoopify.music.data.db.dao.TrackDao
import com.spoopify.music.data.db.entities.ImportJobEntity
import com.spoopify.music.data.db.entities.PlaylistEntity
import com.spoopify.music.data.db.entities.PlaylistTrackEntity
import com.spoopify.music.data.db.entities.TrackEntity
import com.spoopify.music.data.prefs.SettingsRepository
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.data.supabase.JamRealtimeEvent
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.data.supabase.SupabaseRealtimeClient
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.ImportSourceType
import com.spoopify.music.domain.model.ImportStatus
import com.spoopify.music.domain.model.JamConnectionStatus
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.SupabaseSession
import com.spoopify.music.domain.model.SupabaseUser
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.ArtworkManager
import com.spoopify.music.importer.AudioFormatSupport
import com.spoopify.music.importer.AudioTranscoder
import com.spoopify.music.importer.ImportManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class CodebaseAuditRegressionTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val tempDirs = mutableListOf<File>()
    private val createdPlaybackControllers = mutableListOf<PlaybackController>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        createdPlaybackControllers.forEach { it.release() }
        createdPlaybackControllers.clear()
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks()
        GrowingDownloadRegistry.releaseSeekCaches()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
        Dispatchers.resetMain()
    }

    private fun newTempDir(): File = File(
        System.getProperty("java.io.tmpdir"),
        "spoopify_audit_${System.nanoTime()}"
    ).apply {
        mkdirs()
        tempDirs.add(this)
    }

    @Test
    fun `TrackDao and PlaylistDao generate EntityUpsertionAdapter instead of REPLACE delete-insert`() {
        val trackImplClass = Class.forName("com.spoopify.music.data.db.dao.TrackDao_Impl")
        val trackFieldNames = trackImplClass.declaredFields.map { it.name }.toSet()
        assertTrue(
            "TrackDao_Impl must use Room EntityUpsertionAdapter so updates never trigger FK CASCADE delete",
            "__upsertionAdapterOfTrackEntity" in trackFieldNames
        )
        assertNotNull(TrackDao::class.java.declaredMethods.firstOrNull { it.name == "insertAllIgnore" })

        val playlistImplClass = Class.forName("com.spoopify.music.data.db.dao.PlaylistDao_Impl")
        val playlistFieldNames = playlistImplClass.declaredFields.map { it.name }.toSet()
        assertTrue(
            "PlaylistDao_Impl must use Room EntityUpsertionAdapter so playlist updates never trigger FK CASCADE delete",
            "__upsertionAdapterOfPlaylistEntity" in playlistFieldNames
        )
        listOf(
            "createPlaylistWithTracks",
            "addTrackToPlaylistAtomic",
            "removeTrackFromPlaylistAtomic",
            "moveTrackInPlaylistAtomic",
            "insertTracksIgnore",
            "replacePlaylistTracks"
        ).forEach { fnName ->
            assertNotNull("PlaylistDao.$fnName must exist", PlaylistDao::class.java.declaredMethods.firstOrNull { it.name == fnName })
        }
    }

    @Test
    fun `PlaylistRepository creates and mutates playlists via FK-safe atomic DAO methods`() = runTest {
        val dao = mockk<PlaylistDao>(relaxed = true)
        val repo = PlaylistRepository(dao)

        val remoteTrack = Track(
            id = "online_track_1",
            title = "Online Jam",
            artist = "Artist",
            album = "YouTube",
            durationMs = 200_000L,
            filePath = "",
            sourceUrl = "https://www.youtube.com/watch?v=abc123def45",
            downloadStatus = DownloadStatus.NONE
        )
        val created = repo.createPlaylist("Roadtrip", "Online mix", listOf(remoteTrack))
        assertEquals(1, created.trackCount)

        coVerify {
            dao.createPlaylistWithTracks(
                match<PlaylistEntity> { it.name == "Roadtrip" },
                match<List<TrackEntity>> { it.size == 1 && it.first().id == "online_track_1" },
                match<List<PlaylistTrackEntity>> { it.size == 1 && it.first().trackId == "online_track_1" }
            )
        }

        repo.addTrackToPlaylist(created.id, remoteTrack)
        coVerify {
            dao.addTrackToPlaylistAtomic(
                created.id,
                match { it.id == "online_track_1" },
                any(),
                any()
            )
        }

        repo.moveTrackInPlaylist(created.id, 0, 1)
        coVerify { dao.moveTrackInPlaylistAtomic(created.id, 0, 1, any()) }

        repo.removeTrackFromPlaylist(created.id, remoteTrack.id)
        coVerify { dao.removeTrackFromPlaylistAtomic(created.id, remoteTrack.id, any()) }
    }

    @Test
    fun `QueueManager syncTrackMetadata preserves active stream and transient online tracks while removing deleted local files`() {
        val queueDao = mockk<QueueDao>(relaxed = true)
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        val playlistRepo = mockk<PlaylistRepository>(relaxed = true)
        val qm = QueueManager(queueDao, musicRepo, playlistRepo)

        val dir = newTempDir()
        val streamFile = File(dir, "active_stream.mp3").apply { writeBytes(ByteArray(12_000) { 1 }) }

        val localKeep = Track(
            id = "lib_1",
            title = "Saved Song",
            artist = "Artist",
            album = "Al",
            filePath = File(dir, "lib1.mp3").absolutePath,
            downloadStatus = DownloadStatus.COMPLETED
        )
        val streamingUnsaved = Track(
            id = "stream_2",
            title = "Progressive Song",
            artist = "Artist",
            album = "Online",
            filePath = streamFile.absolutePath,
            sourceUrl = "https://www.youtube.com/watch?v=stream22222",
            downloadStatus = DownloadStatus.STREAMING
        )
        val remoteQueued = Track(
            id = "online_3",
            title = "Queued Online Song",
            artist = "Artist",
            album = "Online",
            filePath = "",
            sourceUrl = "https://www.youtube.com/watch?v=queued33333",
            downloadStatus = DownloadStatus.NONE
        )
        val deletedFromLibrary = Track(
            id = "deleted_4",
            title = "Deleted Song",
            artist = "Artist",
            album = "Al",
            filePath = File(dir, "deleted4.mp3").absolutePath,
            sourceUrl = "https://www.youtube.com/watch?v=deleted4444",
            downloadStatus = DownloadStatus.COMPLETED
        )

        qm.setTracksAndPlay(listOf(localKeep, streamingUnsaved, remoteQueued, deletedFromLibrary), startIndex = 1, shuffle = false)

        val editedKeep = localKeep.copy(title = "Edited Song")
        qm.syncTrackMetadata(listOf(editedKeep))

        val queueIds = qm.queue.value.map { it.id }
        assertEquals(listOf("lib_1", "stream_2", "online_3"), queueIds)
        assertEquals("Edited Song", qm.queue.value.first().title)
        assertEquals("stream_2", qm.currentTrack?.id)
    }

    @Test
    fun `PlaybackController playNext trims trailing ExoPlayer slice for unready tracks and never auto-plays cleared queue`() {
        val dir = newTempDir()
        val f1 = File(dir, "t1.mp3").apply { writeBytes(ByteArray(16_000) { 1 }) }
        val f2 = File(dir, "t2.mp3").apply { writeBytes(ByteArray(16_000) { 2 }) }
        val t1 = Track(id = "t1", title = "L1", artist = "A", album = "Al", filePath = f1.absolutePath)
        val t2 = Track(id = "t2", title = "L2", artist = "A", album = "Al", filePath = f2.absolutePath)
        val unreadyOnline = Track(
            id = "u1",
            title = "Online Next",
            artist = "B",
            album = "Online",
            filePath = "",
            sourceUrl = "https://www.youtube.com/watch?v=next1234567",
            downloadStatus = DownloadStatus.NONE
        )

        val queueManager = QueueManager(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings(repeatMode = RepeatMode.OFF))
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        every { musicRepo.allTracksFlow } returns MutableStateFlow(emptyList())

        val playback = PlaybackController(
            context = mockk(relaxed = true),
            queueManager = queueManager,
            musicRepository = musicRepo,
            playlistRepository = mockk(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdPlaybackControllers.add(it) }

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.mediaItemCount } returns 2
        val field = PlaybackController::class.java.getDeclaredField("mediaController")
        field.isAccessible = true
        field.set(playback, mockMc)

        playback.playTracks(listOf(t1, t2), shuffle = false)
        playback.playNext(unreadyOnline)

        assertEquals(listOf("t1", "u1", "t2"), queueManager.queue.value.map { it.id })
        verify { mockMc.removeMediaItems(1, 2) }

        playback.clearQueue()
        playback.onFallbackDownloadReady(t1, preservePosition = false)
        assertTrue(queueManager.queue.value.isEmpty())
    }

    @Test
    fun `PlaybackController playJamResolvedTrack routes YouTube watch URL through onNeedStreamTrack and distinguishes manual downloads`() {
        val queueManager = QueueManager(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepo.settingsFlow } returns MutableStateFlow(UserSettings())
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        every { musicRepo.allTracksFlow } returns MutableStateFlow(emptyList())

        val playback = PlaybackController(
            context = mockk(relaxed = true),
            queueManager = queueManager,
            musicRepository = musicRepo,
            playlistRepository = mockk(relaxed = true),
            settingsRepository = settingsRepo,
            audioEffectsManager = mockk<AudioEffectsManager>(relaxed = true)
        ).also { createdPlaybackControllers.add(it) }

        val mockMc = mockk<MediaController>(relaxed = true)
        every { mockMc.playbackState } returns Player.STATE_IDLE
        val field = PlaybackController::class.java.getDeclaredField("mediaController")
        field.isAccessible = true
        field.set(playback, mockMc)

        val requestedStreams = mutableListOf<Track>()
        playback.onNeedStreamTrack = { requestedStreams.add(it) }

        val jamTrack = Track(
            id = "jam_yt_1",
            title = "Jam Song",
            artist = "Artist",
            album = "Jam",
            durationMs = 210_000L,
            filePath = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            downloadStatus = DownloadStatus.NONE
        )

        playback.playJamResolvedTrack(
            track = jamTrack,
            startPosMs = 1_200L,
            autoPlay = true,
            playbackSpeed = 1.25f,
            sourceLabel = "Jam • Party"
        )

        assertEquals(listOf("jam_yt_1"), requestedStreams.map { it.id })
        verify(exactly = 0) { mockMc.setMediaItems(any(), any<Int>(), any<Long>()) }

        // Background manual download must not satisfy getActiveStreamSessionForTrack for ExoPlayer
        val manualPlaceholder = File(newTempDir(), "manual.mp3")
        GrowingDownloadRegistry.registerSession(
            trackId = "manual_1",
            sourceUrl = "https://www.youtube.com/watch?v=man12345678",
            title = "Manual Song",
            artist = "Artist",
            filePath = manualPlaceholder.absolutePath,
            isStreamPlayback = false,
            isManualDownload = true
        )
        assertNull(GrowingDownloadRegistry.getActiveStreamSessionForTrack("manual_1"))

        val manualStub = Track(
            id = "manual_1",
            title = "Manual Song",
            artist = "Artist",
            album = "Online",
            filePath = manualPlaceholder.absolutePath,
            sourceUrl = "https://www.youtube.com/watch?v=man12345678",
            downloadStatus = DownloadStatus.NONE
        )
        playback.playTrack(manualStub)
        assertTrue("Expected playTrack on manual-only download to trigger stream resolver", requestedStreams.any { it.id == "manual_1" })
    }

    @Test
    fun `ImportManager cancelJob preserves existing job metadata and never creates fake Cancelled import rows`() = runTest {
        val dir = newTempDir()
        val mockCtx = mockk<Context>(relaxed = true)
        every { mockCtx.filesDir } returns dir

        val dao = mockk<ImportJobDao>(relaxed = true)
        every { dao.observeJobs() } returns MutableStateFlow(emptyList())
        coEvery { dao.getById("stream_nonexistent") } returns null
        coEvery { dao.getById("real_job_1") } returns ImportJobEntity(
            id = "real_job_1",
            sourceType = ImportSourceType.DIRECT_URL.name,
            sourceUri = "https://example.com/song.mp3",
            title = "Real Song Title",
            status = ImportStatus.RUNNING.name,
            progress = 0.4f,
            statusMessage = "Downloading...",
            errorMessage = null,
            trackId = "track_real",
            createdAt = 123456L,
            completedAt = null
        )

        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSnapshot() } returns UserSettings()

        val manager = ImportManager(
            context = mockCtx,
            musicRepository = mockk(relaxed = true),
            artworkManager = mockk<ArtworkManager>(relaxed = true),
            importJobDao = dao,
            settingsRepository = settingsRepo
        )

        manager.cancelJob("stream_nonexistent")
        manager.cancelJob("real_job_1")
        manager.cancelTrackOperations("track_real")
        delay(250L)

        assertNull(GrowingDownloadRegistry.getSessionForTrack("track_real"))

        coVerify(exactly = 0) {
            dao.upsert(match { it.id == "stream_nonexistent" || it.title == "Cancelled import" })
        }
        coVerify {
            dao.upsert(
                match {
                    it.id == "real_job_1" &&
                        it.title == "Real Song Title" &&
                        it.sourceUri == "https://example.com/song.mp3" &&
                        it.status == ImportStatus.CANCELLED.name
                }
            )
        }
    }

    @Test
    fun `AudioFormatSupport rejects JPEG PNG and HTML headers while accepting valid MP3 and ID3 headers`() {
        val jpegJfif = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10) + ByteArray(64)
        val jpegExif = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00, 0x10) + ByteArray(64)
        val pngHeader = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64)
        val htmlError = "<!DOCTYPE html><html><body>Error</body></html>".toByteArray()

        assertFalse(AudioFormatSupport.isValidAudioHeader(jpegJfif, jpegJfif.size))
        assertFalse(AudioFormatSupport.isValidAudioHeader(jpegExif, jpegExif.size))
        assertFalse(AudioFormatSupport.isValidAudioHeader(pngHeader, pngHeader.size))
        assertFalse(AudioFormatSupport.isValidAudioHeader(htmlError, htmlError.size))

        val validMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) + ByteArray(64)
        val validId3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00) + ByteArray(64)
        assertTrue(AudioFormatSupport.isValidAudioHeader(validMp3, validMp3.size))
        assertTrue(AudioFormatSupport.isValidAudioHeader(validId3, validId3.size))
    }

    @Test
    fun `AudioTranscoder PcmByteRingBuffer handles wrap-around reads and dynamic growth accurately`() {
        val ring = AudioTranscoder.PcmByteRingBuffer(initialCapacity = 1024)
        val firstChunk = ByteArray(900) { (it and 0x7F).toByte() }
        ring.write(firstChunk)
        assertEquals(900, ring.size)

        val headRead = ByteArray(600)
        assertEquals(600, ring.read(headRead, 600))
        assertArrayEquals(firstChunk.copyOfRange(0, 600), headRead)
        assertEquals(300, ring.size)

        // Write past capacity to force wrap-around + array resize while retaining exact FIFO order
        val secondChunk = ByteArray(1500) { ((it * 3) and 0x7F).toByte() }
        ring.write(secondChunk)
        assertEquals(1800, ring.size)

        val drained = ByteArray(1800)
        assertEquals(1800, ring.read(drained, 1800))
        assertEquals(0, ring.size)
        val expected = firstChunk.copyOfRange(600, 900) + secondChunk
        assertArrayEquals(expected, drained)
    }

    @Test
    fun `SupabaseAuthClient refreshIfNeeded preserves session on 503 transient failure and clears on 401 invalid_grant`() = runTest {
        val statusCode = AtomicInteger(503)
        val responseBody = mutableListOf("""{"error":"service_unavailable"}""")
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(statusCode.get())
                    .message("Status")
                    .body(responseBody.last().toResponseBody(jsonMedia))
                    .build()
            }
            .build()

        val expiredSession = SupabaseSession(
            accessToken = "expired-jwt",
            refreshToken = "valid-refresh",
            expiresAtEpochSec = 1_000L,
            user = SupabaseUser(id = "u1", email = "u@example.com", displayName = "Alex")
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        coEvery { settingsRepo.getSupabaseSession() } returns expiredSession

        val auth = SupabaseAuthClient(
            settingsRepository = settingsRepo,
            config = SupabaseConfig(url = "https://example.supabase.co", publishableKey = "pk"),
            httpClient = httpClient
        )

        // 503 on startup initialize must preserve session rather than logging the user out
        val initResult = auth.initialize()
        assertNotNull(initResult)
        assertTrue(auth.authState.value is AuthUiState.SignedIn)

        // 401 invalid_grant must revoke & sign out
        statusCode.set(401)
        responseBody.add("""{"error":"invalid_grant","error_description":"Invalid Refresh Token"}""")
        val refreshFail = auth.refreshIfNeeded(force = true)
        assertTrue(refreshFail.isFailure)
        assertEquals(AuthUiState.SignedOut, auth.authState.value)
        assertNull(auth.currentSessionOrNull())
    }

    @Test
    fun `SupabaseRealtimeClient requires postgres topic phx_reply before marking CONNECTED and ignores JsonNull DELETE ids`() = runTest {
        val client = SupabaseRealtimeClient(SupabaseConfig(url = "https://example.supabase.co", publishableKey = "pk"))
        client.connect("room-42", "user-1", "Alex", "token-1") { "token-1" }

        // Heartbeat phx_reply must not prematurely set state to CONNECTED
        client.handleIncomingMessage(
            ws = null,
            text = """{"topic":"phoenix","event":"phx_reply","payload":{"status":"ok"}}"""
        )
        assertTrue(client.connectionState.value != JamConnectionStatus.CONNECTED)

        // JsonNull in old_record.id during postgres_changes DELETE must not throw
        val eager = UnconfinedTestDispatcher(testScheduler)
        val deletedDeferred = async(eager) { client.events.first() }
        client.handleIncomingMessage(
            ws = null,
            text = """
                {
                  "topic": "realtime:public:jam_room-42",
                  "event": "postgres_changes",
                  "payload": {
                    "data": {
                      "type": "DELETE",
                      "table": "jam_rooms",
                      "old_record": { "id": null }
                    }
                  }
                }
            """.trimIndent()
        )
        val deletedEvt = deletedDeferred.await() as JamRealtimeEvent.RoomDeleted
        assertEquals("room-42", deletedEvt.roomId)

        // Joining the actual room postgres topic transitions state to CONNECTED & emits ConnectedAndJoined
        val joinedDeferred = async(eager) { client.events.first() }
        client.handleIncomingMessage(
            ws = null,
            text = """{"topic":"realtime:public:jam_room-42","event":"phx_reply","payload":{"status":"ok"}}"""
        )
        val joinedEvt = joinedDeferred.await()
        assertEquals(JamRealtimeEvent.ConnectedAndJoined, joinedEvt)
        assertEquals(JamConnectionStatus.CONNECTED, client.connectionState.value)
        client.disconnect()
    }
}
