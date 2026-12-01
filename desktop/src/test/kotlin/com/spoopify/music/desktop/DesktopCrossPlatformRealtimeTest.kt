package com.spoopify.music.desktop

import com.spoopify.music.data.supabase.JamRealtimeEvent
import com.spoopify.music.data.supabase.SocialRealtimeClient
import com.spoopify.music.data.supabase.SocialRealtimeEvent
import com.spoopify.music.data.supabase.SupabaseRealtimeClient
import com.spoopify.music.desktop.audio.DesktopPcmEffects
import com.spoopify.music.desktop.audio.DesktopPlaybackController
import com.spoopify.music.desktop.audio.DesktopQueueManager
import com.spoopify.music.desktop.data.DesktopDatabase
import com.spoopify.music.desktop.data.DesktopMusicRepository
import com.spoopify.music.desktop.data.DesktopNetworkOptimizer
import com.spoopify.music.desktop.data.DesktopPaths
import com.spoopify.music.desktop.data.DesktopPlaylistRepository
import com.spoopify.music.desktop.data.DesktopSettingsRepository
import com.spoopify.music.desktop.importer.DesktopMediaRuntime
import com.spoopify.music.domain.model.Track
import com.spoopify.music.jam.JamPlaybackBridge
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopCrossPlatformRealtimeTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var tempDir: File
    private lateinit var paths: DesktopPaths

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("spoopify_cross_test").toFile()
        paths = DesktopPaths(tempDir)
    }

    @After
    fun cleanup() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun `desktop decodes Android-emitted Supabase Jam realtime room, participant, queue, and chat payloads`() = runTest {
        val rt = SupabaseRealtimeClient()

        // 1. Room update sent from Android host
        val roomDeferred = async(start = CoroutineStart.UNDISPATCHED) { rt.events.first { it is JamRealtimeEvent.RoomUpsert } as JamRealtimeEvent.RoomUpsert }
        val roomJson = """
            {
              "topic": "realtime:public:jam_rooms",
              "event": "postgres_changes",
              "payload": {
                "data": {
                  "table": "jam_rooms",
                  "type": "UPDATE",
                  "record": {
                    "id": "room-cross-1",
                    "room_code": "JOIN99",
                    "room_name": "Pixel + Linux Jam",
                    "host_id": "android-user-1",
                    "is_private": false,
                    "max_participants": 12,
                    "allow_guest_add_queue": true,
                    "allow_guest_vote_skip": true,
                    "allow_guest_playback_control": false,
                    "skip_vote_threshold": 0.5,
                    "playback_speed": 1.0,
                    "playback_seq": 7,
                    "is_playing": true,
                    "playback_position_ms": 42500,
                    "current_track": {
                      "id": "tr-shared-1",
                      "title": "Resonance",
                      "artist": "HOME",
                      "album": "Odyssey",
                      "durationMs": 212000,
                      "streamUrl": "https://example.com/resonance.mp3"
                    },
                    "updated_at": "2026-11-30T20:00:00Z"
                  }
                }
              }
            }
        """.trimIndent()
        rt.handleIncomingMessage(null, roomJson)
        val roomEvent = roomDeferred.await()
        assertEquals("JOIN99", roomEvent.room.roomCode)
        assertEquals("Pixel + Linux Jam", roomEvent.room.roomName)
        assertEquals("android-user-1", roomEvent.room.hostId)
        assertEquals("Resonance", roomEvent.room.currentTrack?.title)
        assertTrue(roomEvent.room.isPlaying)
        assertEquals(42500L, roomEvent.room.playbackPositionMs)

        // 2. Android participant joins alongside desktop participant
        val partDeferred = async(start = CoroutineStart.UNDISPATCHED) { rt.events.first { it is JamRealtimeEvent.ParticipantUpsert } as JamRealtimeEvent.ParticipantUpsert }
        val partJson = """
            {
              "topic": "realtime:public:jam_participants",
              "event": "postgres_changes",
              "payload": {
                "data": {
                  "table": "jam_participants",
                  "type": "INSERT",
                  "record": {
                    "id": "p-1",
                    "room_id": "room-cross-1",
                    "user_id": "android-user-1",
                    "display_name": "android_buddy",
                    "is_host": true,
                    "is_online": true,
                    "last_seen_at": "2026-11-30T20:00:01Z",
                    "joined_at": "2026-11-30T20:00:00Z"
                  }
                }
              }
            }
        """.trimIndent()
        rt.handleIncomingMessage(null, partJson)
        val part = partDeferred.await().participant
        assertEquals("@android_buddy", part.displayName)
        assertTrue(part.isHost)

        // 3. Queue item added by Android user
        val qDeferred = async(start = CoroutineStart.UNDISPATCHED) { rt.events.first { it is JamRealtimeEvent.QueueUpsert } as JamRealtimeEvent.QueueUpsert }
        val qJson = """
            {
              "topic": "realtime:public:jam_queue",
              "event": "postgres_changes",
              "payload": {
                "data": {
                  "table": "jam_queue",
                  "type": "INSERT",
                  "record": {
                    "id": "q-1",
                    "room_id": "room-cross-1",
                    "added_by": "android-user-1",
                    "added_by_name": "android_buddy",
                    "position": 1,
                    "is_played": false,
                    "created_at": "2026-11-30T20:00:02Z",
                    "track_data": {
                      "id": "tr-q-1",
                      "title": "Nightcall",
                      "artist": "Kavinsky",
                      "durationMs": 258000,
                      "streamUrl": "https://example.com/nightcall.mp3"
                    }
                  }
                }
              }
            }
        """.trimIndent()
        rt.handleIncomingMessage(null, qJson)
        val qItem = qDeferred.await().item
        assertEquals("Nightcall", qItem.track.title)
        assertEquals("@android_buddy", qItem.addedByName)
    }

    @Test
    fun `desktop decodes Android direct message with image url and friend request events`() = runTest {
        val socialRt = SocialRealtimeClient()

        val dmDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            socialRt.events.first { it is SocialRealtimeEvent.DirectMessageUpsert } as SocialRealtimeEvent.DirectMessageUpsert
        }
        val dmJson = """
            {
              "topic": "realtime:public:social_desktop-1",
              "event": "postgres_changes",
              "payload": {
                "data": {
                  "table": "direct_messages",
                  "type": "INSERT",
                  "record": {
                    "id": "dm-900",
                    "conversation_id": "conv-1",
                    "sender_id": "android-user-1",
                    "sender_username": "android_buddy",
                    "body": "Check out this Jam: https://spoopify.pages.dev/jam/JOIN99",
                    "image_url": "https://stbvqjxihectfrtaenyo.supabase.co/storage/v1/object/public/chat-images/conv-1/photo.jpg",
                    "created_at": "2026-11-30T20:05:00Z"
                  }
                }
              }
            }
        """.trimIndent()
        socialRt.handleFrame(dmJson)
        val msg = dmDeferred.await().message
        assertEquals("android_buddy", msg.senderUsername)
        assertEquals(
            "https://stbvqjxihectfrtaenyo.supabase.co/storage/v1/object/public/chat-images/conv-1/photo.jpg",
            msg.imageUrl
        )
        assertTrue(msg.body.contains("https://spoopify.pages.dev/jam/JOIN99"))

        val frDeferred = async(start = CoroutineStart.UNDISPATCHED) { socialRt.events.first { it is SocialRealtimeEvent.FriendRequestsChanged } }
        socialRt.handleFrame("""{"event":"postgres_changes","payload":{"data":{"table":"friend_requests","type":"INSERT"}}}""")
        assertEquals(SocialRealtimeEvent.FriendRequestsChanged, frDeferred.await())
    }

    @Test
    fun `desktop playback controller honors JamPlayerAdapter contract and bridge delegation`() = runTest {
        val db = DesktopDatabase(paths)
        val settingsRepo = DesktopSettingsRepository(paths)
        val musicRepo = DesktopMusicRepository(db)
        val playlistRepo = DesktopPlaylistRepository(db)
        val netOpt = DesktopNetworkOptimizer(paths)
        val runtime = DesktopMediaRuntime(paths, netOpt.sharedOkHttpClient)
        val effects = DesktopPcmEffects()
        val queueMgr = DesktopQueueManager(db, musicRepo, playlistRepo, this)
        val controller = DesktopPlaybackController(runtime, musicRepo, queueMgr, settingsRepo, effects)

        var bridgePlayToggleCount = 0
        var bridgeSeekPos = -1L
        var bridgeNextCount = 0
        controller.setJamBridge(object : JamPlaybackBridge {
            override fun isJamActive(): Boolean = true
            override fun canUserControlTransport(): Boolean = true
            override fun onUserRequestedPlayPause(): Boolean {
                bridgePlayToggleCount++; return true
            }
            override fun onUserRequestedSeek(positionMs: Long): Boolean {
                bridgeSeekPos = positionMs; return true
            }
            override fun onUserRequestedNext(): Boolean {
                bridgeNextCount++; return true
            }
            override fun onUserRequestedPrevious(): Boolean = true
            override fun onJamTrackEnded(): Boolean = true
        })

        try {
            val resolvedTrack = Track(
                id = "jam-tr-1",
                title = "Synced Desktop Song",
                artist = "Cross Client",
                album = "Cross Album",
                durationMs = 180_000L,
                filePath = "https://example.com/song.mp3"
            )
            controller.playJamResolvedTrack(
                track = resolvedTrack,
                startPosMs = 15_000L,
                autoPlay = false,
                playbackSpeed = 1.25f,
                sourceLabel = "Jam: TEST99"
            )
            assertEquals("jam-tr-1", controller.playbackState.value.currentTrack?.id)
            assertEquals("Jam: TEST99", controller.playbackState.value.sourceLabel)
            assertEquals(1.25f, controller.playbackState.value.playbackSpeed, 0.01f)

            controller.togglePlayPause()
            controller.seekTo(55_000L)
            controller.skipNext()
            assertEquals(1, bridgePlayToggleCount)
            assertEquals(55_000L, bridgeSeekPos)
            assertEquals(1, bridgeNextCount)

            controller.pauseForJamUnavailableTrack()
            assertFalse(controller.playbackState.value.isPlaying)
        } finally {
            controller.release()
            db.close()
        }
    }
}
