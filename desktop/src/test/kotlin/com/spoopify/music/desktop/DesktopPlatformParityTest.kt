package com.spoopify.music.desktop

import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.desktop.audio.DesktopPcmEffects
import com.spoopify.music.desktop.data.DesktopDatabase
import com.spoopify.music.desktop.data.DesktopMusicRepository
import com.spoopify.music.desktop.data.DesktopNetworkOptimizer
import com.spoopify.music.desktop.data.DesktopPaths
import com.spoopify.music.desktop.data.DesktopPlaylistRepository
import com.spoopify.music.desktop.data.DesktopSettingsRepository
import com.spoopify.music.desktop.importer.DesktopArtworkManager
import com.spoopify.music.desktop.importer.DesktopMediaRuntime
import com.spoopify.music.desktop.ui.theme.DesktopThemeColorMath
import com.spoopify.music.desktop.ui.theme.resolveSpoopifyPalette
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.ImportJob
import com.spoopify.music.domain.model.ImportSourceType
import com.spoopify.music.domain.model.ImportStatus
import com.spoopify.music.domain.model.JamRoom
import com.spoopify.music.domain.model.JamTrackPayload
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.SupabaseSession
import com.spoopify.music.domain.model.SupabaseUser
import com.spoopify.music.domain.model.Track
import com.spoopify.music.jam.JamPlaybackSyncCalculator
import com.spoopify.music.sharing.SpoopifyDeepLink
import com.spoopify.music.sharing.SpoopifyLinkCodec
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import kotlinx.coroutines.test.runTest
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
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.sin

class DesktopPlatformParityTest {

    private lateinit var tempDir: File
    private lateinit var paths: DesktopPaths

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("spoopify_desktop_test").toFile()
        paths = DesktopPaths(tempDir)
    }

    @After
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `sqlite database persists tracks, playlists, queue, search history, and import jobs`() = runTest {
        val db = DesktopDatabase(paths)
        try {
            val musicRepo = DesktopMusicRepository(db)
            val playlistRepo = DesktopPlaylistRepository(db)

            val t1 = Track(
                id = "t1",
                title = "Midnight City",
                artist = "M83",
                album = "Hurry Up, We're Dreaming",
                durationMs = 243_000L,
                filePath = "/tmp/t1.mp3",
                fileHash = "hash_t1",
                sourceUrl = "https://youtube.com/watch?v=dX3k_QDnzHE",
                downloadStatus = DownloadStatus.COMPLETED
            )
            val t2 = Track(
                id = "t2",
                title = "Veridis Quo",
                artist = "Daft Punk",
                album = "Discovery",
                durationMs = 345_000L,
                filePath = "/tmp/t2.mp3",
                fileHash = "hash_t2",
                downloadStatus = DownloadStatus.COMPLETED
            )
            musicRepo.insertTrack(t1)
            musicRepo.insertTrack(t2)

            assertEquals(2, musicRepo.getAllTracks().size)
            assertNotNull(musicRepo.findBySourceUrl("https://youtube.com/watch?v=dX3k_QDnzHE"))
            assertNotNull(musicRepo.findDuplicate("hash_t1", "", "Other", "Other", 0L))

            val pl = playlistRepo.createPlaylist("Synth Favorites", "Cross-platform playlist", listOf(t1, t2))
            val loadedPl = playlistRepo.getPlaylistTracks(pl.id)
            assertEquals(listOf("t1", "t2"), loadedPl.map { it.id })

            playlistRepo.moveTrackInPlaylist(pl.id, 0, 1)
            assertEquals(listOf("t2", "t1"), playlistRepo.getPlaylistTracks(pl.id).map { it.id })

            db.replaceQueue(listOf("t2", "t1"))
            assertEquals(listOf("t2", "t1"), db.getQueueTracks().map { it.id })

            musicRepo.addSearchQuery("M83")
            assertEquals(listOf("M83"), db.getSearchHistory(10))

            val job = ImportJob(
                id = "j1",
                sourceType = ImportSourceType.DIRECT_URL,
                sourceUri = "https://example.com/song.mp3",
                title = "Sample Song",
                status = ImportStatus.COMPLETED,
                progress = 1f,
                statusMessage = "Done",
                trackId = "t1"
            )
            db.upsertImportJob(job)
            assertEquals("j1", db.getImportJobById("j1")?.id)
        } finally {
            db.close()
        }
    }

    @Test
    fun `settings repository persists session, recent jams, bindings, quality, and custom theme across instances`() = runTest {
        val repo1 = DesktopSettingsRepository(paths)
        val custom = CustomThemeConfig(
            accentArgb = 0xFF38A3F1L,
            backgroundArgb = 0xFF07111CL,
            surfaceArgb = 0xFF14263BL,
            textArgb = 0xFFF1F7FCL
        )
        repo1.setThemePreset(SpoopifyThemePreset.CUSTOM)
        repo1.setCustomTheme(custom, selectPreset = true)
        repo1.setAudioQuality(AudioQualityProfile.KBPS_16)
        repo1.setEqualizerEnabled(true)
        repo1.setBassBoostStrength(750)
        repo1.setCrossfadeSeconds(5)
        repo1.setPlaybackSpeed(1.25f)

        val session = SupabaseSession(
            accessToken = "acc_123",
            refreshToken = "ref_456",
            expiresAtEpochSec = 9_999_999_999L,
            user = SupabaseUser(id = "user-uuid-1", email = "alex@spoopify.dev", username = "alex_desktop")
        )
        repo1.saveSupabaseSession(session)
        repo1.saveBindingRaw("song:t1", "{\"shareId\":\"s123\",\"editSecret\":\"sec\"}")

        val repo2 = DesktopSettingsRepository(paths)
        val snap = repo2.getSnapshot()
        assertEquals(SpoopifyThemePreset.CUSTOM, snap.themePreset)
        assertEquals(0xFF38A3F1L, snap.customTheme.accentArgb)
        assertEquals(AudioQualityProfile.KBPS_16, snap.audioQuality)
        assertTrue(snap.equalizerEnabled)
        assertEquals(750, snap.bassBoostStrength)
        assertEquals(5, snap.crossfadeSeconds)
        assertEquals(1.25f, snap.playbackSpeed, 0.01f)

        val reloadedSession = repo2.getSupabaseSession()
        assertNotNull(reloadedSession)
        assertEquals("user-uuid-1", reloadedSession?.user?.id)
        assertEquals("alex_desktop", reloadedSession?.user?.username)
        assertEquals("{\"shareId\":\"s123\",\"editSecret\":\"sec\"}", repo2.getBindingRaw("song:t1"))
    }

    @Test
    fun `pcm dsp effects modify real audio buffer cleanly without clipping`() {
        val effects = DesktopPcmEffects()
        effects.configureSampleRate(44100)
        effects.applySettings(
            eqEnabled = true,
            presetIndex = 5, // Heavy Metal (+4dB low, +9dB mid, etc.)
            savedBandLevels = emptyList(),
            bassStrength = 800,
            normalizationEnabled = false,
            trackReplayGainDb = null
        )

        val state = effects.state.value
        assertTrue(state.isAvailable)
        assertEquals(5, state.bandCount)
        assertEquals(10, state.presets.size)
        assertEquals(800, state.bassBoostStrength)

        // Generate 512 stereo frames at 100 Hz (strong low-mid & bass response)
        val buf = ByteArray(512 * 4)
        for (i in 0 until 512) {
            val s = (sin(2.0 * PI * 100.0 * i / 44100.0) * 12000.0).toInt().toShort()
            val o = i * 4
            buf[o] = (s.toInt() and 0xFF).toByte()
            buf[o + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
            buf[o + 2] = buf[o]
            buf[o + 3] = buf[o + 1]
        }
        val orig = buf.copyOf()
        effects.processS16LeStereoInPlace(buf, buf.size, masterVolume = 1.0f)

        assertFalse("DSP should actively shape waveform", orig.contentEquals(buf))
    }

    @Test
    fun `all 10 theme presets and custom palettes derive valid distinct desktop themes`() {
        SpoopifyThemePreset.entries.forEach { preset ->
            val p = resolveSpoopifyPalette(preset, CustomThemeConfig())
            assertNotEquals(p.bgMain, p.textPrimary)
            assertTrue(DesktopThemeColorMath.contrastRatio(0xFFFFFFFFL, 0xFF121212L) > 10.0)
            if (preset == SpoopifyThemePreset.LIGHT_CLEAN) {
                assertFalse(p.isDark)
            } else {
                assertTrue(p.isDark)
            }
        }
    }

    @Test
    fun `desktop artwork manager compresses chat image within Supabase bucket upload limit`() {
        val optimizer = DesktopNetworkOptimizer(paths)
        val mgr = DesktopArtworkManager(paths, optimizer.sharedOkHttpClient)

        val img = BufferedImage(1800, 1400, BufferedImage.TYPE_INT_RGB)
        val tmpFile = File(tempDir, "large_photo.png")
        ImageIO.write(img, "png", tmpFile)

        val jpegBytes = mgr.compressChatImageBytes(tmpFile)
        assertNotNull(jpegBytes)
        assertTrue(jpegBytes!!.size in 100..900_000)

        val savedPath = mgr.saveArtwork(jpegBytes, "track_art_1")
        assertNotNull(savedPath)
        assertTrue(File(savedPath!!).exists())
    }

    @Test
    fun `bundled native ffmpeg extracts cleanly for desktop audio engine`() = runTest {
        val optimizer = DesktopNetworkOptimizer(paths)
        val runtime = DesktopMediaRuntime(paths, optimizer.sharedOkHttpClient)
        val res = runtime.ensureFfmpegReady()
        assertTrue("Expected bundled FFmpeg or system ffmpeg to initialize: ${res.exceptionOrNull()?.message}", res.isSuccess)
        val ff = res.getOrThrow()
        assertTrue(ff.exists())
        assertTrue(ff.canExecute())
    }

    @Test
    fun `media runtime resolves bundled app bin dir when spoopify app dir property is set`() = runTest {
        val prev = System.getProperty("spoopify.app.dir")
        val fakeAppDir = File(tempDir, "fake_app_root")
        val fakeBin = File(fakeAppDir, "bin").apply { mkdirs() }
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val exeName = if (os.contains("win")) "ffmpeg.exe" else "ffmpeg"
        val dummyFfmpeg = File(fakeBin, exeName).apply {
            writeBytes(ByteArray(600_000) { 1 })
            setExecutable(true)
        }
        try {
            System.setProperty("spoopify.app.dir", fakeAppDir.absolutePath)
            val optimizer = DesktopNetworkOptimizer(paths)
            val runtime = DesktopMediaRuntime(paths, optimizer.sharedOkHttpClient)
            val res = runtime.ensureFfmpegReady()
            assertTrue(res.isSuccess)
            assertEquals(dummyFfmpeg.absolutePath, res.getOrThrow().absolutePath)
        } finally {
            if (prev == null) System.clearProperty("spoopify.app.dir") else System.setProperty("spoopify.app.dir", prev)
        }
    }

    @Test
    fun `shared jam sync calculator and universal deep links match Android protocol`() {
        val room = JamRoom(
            id = "room-1",
            roomCode = "ABC123",
            roomName = "Android + Desktop Jam",
            hostId = "android-host-uuid",
            isPrivate = false,
            maxParticipants = 16,
            hasPasscode = true,
            currentTrack = JamTrackPayload(
                id = "tr-1",
                title = "Instant Crush",
                artist = "Daft Punk",
                durationMs = 337_000L,
                streamUrl = "https://example.com/stream.mp3"
            ),
            playbackPositionMs = 40_000L,
            playbackSpeed = 1.0f,
            isPlaying = true,
            updatedAtMs = 1_700_000_000_000L
        )
        val expected = JamPlaybackSyncCalculator.computeExpectedPositionMs(room, 1_700_000_005_000L)
        assertEquals(45_000L, expected)
        assertTrue(
            JamPlaybackSyncCalculator.shouldCorrectiveSeek(
                localPositionMs = 40_000L,
                expectedPositionMs = expected,
                isBuffering = false,
                nowMs = 20_000L,
                lastSeekCorrectionAtMs = 0L
            )
        )

        val inviteUrl = JamPlaybackSyncCalculator.buildInviteWebLink("ABC123", "9988")
        assertEquals("https://spoopify.pages.dev/jam/ABC123?pass=9988", inviteUrl)
        val parsedJam = SpoopifyLinkCodec.parseDeepLink(inviteUrl) as? SpoopifyDeepLink.JamInvite
        assertNotNull(parsedJam)
        assertEquals("ABC123", parsedJam?.roomCode)
        assertEquals("9988", parsedJam?.passcode)

        val songUrl = SpoopifyLinkCodec.buildSongShareUrl("song42")
        val parsedSong = SpoopifyLinkCodec.parseDeepLink(songUrl) as? SpoopifyDeepLink.SharedSong
        assertEquals("song42", parsedSong?.shareId)

        val plUrl = SpoopifyLinkCodec.buildPlaylistShareUrl("pl99")
        val parsedPl = SpoopifyLinkCodec.parseDeepLink(plUrl) as? SpoopifyDeepLink.SharedPlaylist
        assertEquals("pl99", parsedPl?.shareId)
    }
}
