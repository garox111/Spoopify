package com.spoopify.music

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.spoopify.music.data.supabase.JamRealtimeEvent
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.data.supabase.SupabaseRealtimeClient
import com.spoopify.music.data.supabase.SupabaseRestClient
import com.spoopify.music.data.supabase.SupabaseTimestamps
import com.spoopify.music.data.supabase.TrackPayloadJson
import com.spoopify.music.domain.model.JamParticipant
import com.spoopify.music.domain.model.JamRoom
import com.spoopify.music.domain.model.JamTrackPayload
import com.spoopify.music.domain.model.JamUiState
import com.spoopify.music.domain.model.RecentJamEntry
import com.spoopify.music.jam.JamPlaybackSyncCalculator
import io.mockk.coEvery
import io.mockk.mockk
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JamSyncAndRealtimeTest {

    @Test
    fun clockOffsetEstimationComputesSymmetricSkew() {
        val offset = JamPlaybackSyncCalculator.estimateServerOffsetMs(
            t0LocalMs = 1000L,
            serverTimeMs = 6200L,
            t1LocalMs = 1400L
        )
        // Local midpoint = 1200ms -> server - local = 5000ms
        assertEquals(5000L, offset)
    }

    @Test
    fun expectedPlaybackPositionAccountsForElapsedTimeSpeedAndPause() {
        val track = JamTrackPayload(id = "t1", title = "Song", artist = "Artist", durationMs = 120_000L)
        val playingRoom = JamRoom(
            id = "r1",
            roomCode = "ABCD1234",
            roomName = "Party",
            hostId = "u1",
            isPrivate = false,
            maxParticipants = 20,
            playbackSpeed = 1.5f,
            playbackSeq = 2L,
            currentTrack = track,
            playbackPositionMs = 10_000L,
            isPlaying = true,
            updatedAtMs = 50_000L
        )
        // 4 seconds elapsed at 1.5x = 6000ms -> 16000ms
        assertEquals(
            16_000L,
            JamPlaybackSyncCalculator.computeExpectedPositionMs(playingRoom, serverNowMs = 54_000L)
        )

        // Clamped at track duration
        assertEquals(
            120_000L,
            JamPlaybackSyncCalculator.computeExpectedPositionMs(playingRoom, serverNowMs = 300_000L)
        )

        val pausedRoom = playingRoom.copy(isPlaying = false)
        assertEquals(
            10_000L,
            JamPlaybackSyncCalculator.computeExpectedPositionMs(pausedRoom, serverNowMs = 90_000L)
        )
    }

    @Test
    fun correctiveSeekRespectsThresholdBufferingAndCooldown() {
        // Small 600ms drift ignored
        assertFalse(
            JamPlaybackSyncCalculator.shouldCorrectiveSeek(
                localPositionMs = 10_600L,
                expectedPositionMs = 10_000L,
                isBuffering = false,
                nowMs = 10_000L,
                lastSeekCorrectionAtMs = 0L
            )
        )
        // Large 2000ms drift rejected while buffering
        assertFalse(
            JamPlaybackSyncCalculator.shouldCorrectiveSeek(
                localPositionMs = 12_000L,
                expectedPositionMs = 10_000L,
                isBuffering = true,
                nowMs = 10_000L,
                lastSeekCorrectionAtMs = 0L
            )
        )
        // Large 2000ms drift rejected during cooldown
        assertFalse(
            JamPlaybackSyncCalculator.shouldCorrectiveSeek(
                localPositionMs = 12_000L,
                expectedPositionMs = 10_000L,
                isBuffering = false,
                nowMs = 10_000L,
                lastSeekCorrectionAtMs = 8_500L
            )
        )
        // Large 2000ms drift triggers seek cleanly
        assertTrue(
            JamPlaybackSyncCalculator.shouldCorrectiveSeek(
                localPositionMs = 12_000L,
                expectedPositionMs = 10_000L,
                isBuffering = false,
                nowMs = 10_000L,
                lastSeekCorrectionAtMs = 6_000L
            )
        )
    }

    @Test
    fun sequenceGuardRejectsOutOfOrderUpdates() {
        assertTrue(JamPlaybackSyncCalculator.shouldAcceptSequence(incomingSeq = 5L, lastAppliedSeq = 4L))
        assertTrue(JamPlaybackSyncCalculator.shouldAcceptSequence(incomingSeq = 5L, lastAppliedSeq = 5L))
        assertFalse(JamPlaybackSyncCalculator.shouldAcceptSequence(incomingSeq = 4L, lastAppliedSeq = 5L))
    }

    @Test
    fun roomPermissionsAndSkipThresholdsWorkAsExpected() {
        val room = JamRoom(
            id = "r1",
            roomCode = "TESTCODE",
            roomName = "Test",
            hostId = "host-1",
            isPrivate = true,
            maxParticipants = 10,
            allowGuestAddQueue = true,
            allowGuestVoteSkip = false,
            allowGuestPlaybackControl = false,
            skipVoteThreshold = 0.6f
        )

        assertTrue(room.canControlPlayback("host-1"))
        assertTrue(room.canAddToQueue("host-1"))
        assertTrue(room.canVoteSkip("host-1"))

        assertFalse(room.canControlPlayback("guest-1"))
        assertTrue(room.canAddToQueue("guest-1"))
        assertFalse(room.canVoteSkip("guest-1"))

        val parts = listOf(
            JamParticipant("1", "r1", "host-1", "Host", true, true, 0L, 0L),
            JamParticipant("2", "r1", "guest-1", "G1", false, true, 0L, 0L),
            JamParticipant("3", "r1", "guest-2", "G2", false, true, 0L, 0L)
        )
        val uiState = JamUiState(activeRoom = room, participants = parts, currentUserId = "guest-1")
        // ceil(3 * 0.6) = ceil(1.8) = 2
        assertEquals(2, uiState.requiredSkipVotes)
    }

    @Test
    fun inviteLinkAndCodeExtractorHandlesAllFormats() {
        assertEquals("A1B2C3D4", JamPlaybackSyncCalculator.extractInviteRoomCode("a1b2c3d4"))
        assertEquals("Z9Y8X7W6", JamPlaybackSyncCalculator.extractInviteRoomCode("spoopify://jam/z9y8x7w6"))
        assertEquals("QWERTY12", JamPlaybackSyncCalculator.extractInviteRoomCode("https://spoopify.pages.dev/jam/qwerty12?pass=123"))
        assertEquals("QWERTY12", JamPlaybackSyncCalculator.extractInviteRoomCode("https://spoopify.app/jam/qwerty12?pass=123"))
        assertEquals("ABCD5678", JamPlaybackSyncCalculator.extractInviteRoomCode("https://spoopify.pages.dev/open?code=abcd5678"))
        assertEquals("https://spoopify.pages.dev/jam/AB12CD34?pass=vip99", JamPlaybackSyncCalculator.buildInviteWebLink("ab12cd34", "vip99"))
        assertEquals("https://spoopify.pages.dev/jam/AB12CD34", JamPlaybackSyncCalculator.buildInviteWebLink("ab12cd34"))
        assertNull(JamPlaybackSyncCalculator.extractInviteRoomCode("   "))
        assertNull(JamPlaybackSyncCalculator.extractInviteRoomCode("not a valid code !!"))

        val withPass = JamPlaybackSyncCalculator.extractInviteDetails("spoopify://jam/ab12cd34?pass=secret%201")
        assertNotNull(withPass)
        assertEquals("AB12CD34", withPass!!.roomCode)
        assertEquals("secret 1", withPass.passcode)

        val builtDeep = JamPlaybackSyncCalculator.buildInviteDeepLink("ab12cd34", "vip99")
        assertEquals("spoopify://jam/AB12CD34?pass=vip99", builtDeep)
        val fromShareMsg = JamPlaybackSyncCalculator.extractInviteDetails(
            "Join my Spoopify Jam!\nTap to open: $builtDeep\nRoom code: AB12CD34"
        )
        assertNotNull(fromShareMsg)
        assertEquals("AB12CD34", fromShareMsg!!.roomCode)
        assertEquals("vip99", fromShareMsg.passcode)
    }

    @Test
    fun trackPayloadRoundTripAndTimestampParsing() {
        val payload = JamTrackPayload(
            id = "track-99",
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up",
            durationMs = 243_000L,
            artworkUrl = "https://example.com/art.jpg",
            streamUrl = "https://example.com/audio.mp3",
            mimeHint = "audio/mpeg",
            sourceLabel = "Audius",
            isLocalOnly = false
        )
        val json = TrackPayloadJson.toJsonObject(payload)
        val decoded = TrackPayloadJson.parse(json)
        assertNotNull(decoded)
        assertEquals(payload, decoded)
        assertTrue(decoded!!.isDirectlyStreamable)

        val ms = SupabaseTimestamps.parseEpochMs("2026-11-25T21:30:00.123456+00:00")
        assertTrue(ms > 1_700_000_000_000L)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun realtimeClientParsesPostgresChangesAndBroadcastMessages() = runTest {
        val client = SupabaseRealtimeClient(SupabaseConfig(url = "https://example.supabase.co", publishableKey = "pk"))
        val eager = UnconfinedTestDispatcher(testScheduler)

        val roomDeferred = async(eager) { client.events.first() }
        client.handleIncomingMessage(
            ws = null,
            text = """
                {
                  "topic": "realtime:public:jam_r1",
                  "event": "postgres_changes",
                  "payload": {
                    "data": {
                      "type": "UPDATE",
                      "table": "jam_rooms",
                      "record": {
                        "id": "r1",
                        "room_code": "LIVE9999",
                        "room_name": "Weekend Mix",
                        "host_id": "u1",
                        "is_private": false,
                        "max_participants": 25,
                        "playback_seq": 12,
                        "playback_position_ms": 42000,
                        "is_playing": true
                      }
                    }
                  }
                }
            """.trimIndent()
        )
        val roomEvent = roomDeferred.await() as JamRealtimeEvent.RoomUpsert
        assertEquals("LIVE9999", roomEvent.room.roomCode)
        assertEquals(12L, roomEvent.room.playbackSeq)
        assertTrue(roomEvent.room.isPlaying)

        val chatDeferred = async(eager) { client.events.first() }
        client.handleIncomingMessage(
            ws = null,
            text = """
                {
                  "topic": "jam:r1",
                  "event": "broadcast",
                  "payload": {
                    "event": "chat",
                    "payload": {
                      "id": "m1",
                      "user_id": "u2",
                      "sender_name": "Sam",
                      "text": "Great track!",
                      "ts": 1700000000000
                    }
                  }
                }
            """.trimIndent()
        )
        val chatEvent = chatDeferred.await() as JamRealtimeEvent.BroadcastMessage
        assertEquals("chat", chatEvent.event)
        assertEquals("Great track!", chatEvent.payload.get("text").asString)

        val presenceDeferred = async(eager) { client.events.first() }
        client.handleIncomingMessage(
            ws = null,
            text = """
                {
                  "topic": "jam:r1",
                  "event": "presence_diff",
                  "payload": {
                    "joins": { "u2": { "metas": [{}] } },
                    "leaves": {}
                  }
                }
            """.trimIndent()
        )
        val presEvent = presenceDeferred.await() as JamRealtimeEvent.PresenceChanged
        assertTrue(presEvent.onlineUserIds.contains("u2"))
    }

    @Test
    fun authCallbackParserHandlesFragmentAndQueryParams() {
        val authClient = SupabaseAuthClient(
            settingsRepository = null,
            config = SupabaseConfig(url = "https://example.supabase.co", publishableKey = "pk")
        )
        val fragParams = authClient.parseUrlParams(
            "spoopify://auth/callback#access_token=jwt123&refresh_token=ref456&expires_in=3600&type=signup"
        )
        assertEquals("jwt123", fragParams["access_token"])
        assertEquals("ref456", fragParams["refresh_token"])
        assertEquals("3600", fragParams["expires_in"])
        assertEquals("signup", fragParams["type"])

        val queryParams = authClient.parseUrlParams(
            "http://localhost:3000/?token_hash=hash789&type=signup#error_description=Email+link+is+invalid"
        )
        assertEquals("hash789", queryParams["token_hash"])
        assertEquals("Email link is invalid", queryParams["error_description"])
    }

    @Test
    fun `SupabaseRestClient decodes generic DTO lists via parameterized TypeToken without signature reflection`() = runTest {
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = when {
                    url.contains("list_public_jams") ->
                        """[{"id":"r1","room_code":"PARTY123","room_name":"Late Night","host_id":"u1","host_name":"Alex","max_participants":20,"participant_count":3,"has_passcode":false,"is_locked":false,"is_playing":true}]"""
                    url.contains("/jam_rooms?") ->
                        """[{"id":"r1","room_code":"PARTY123","room_name":"Late Night","host_id":"u1","is_private":false,"max_participants":20,"playback_seq":4,"playback_position_ms":15000,"is_playing":true}]"""
                    url.contains("/jam_participants?") ->
                        """[{"id":"p1","room_id":"r1","user_id":"u1","display_name":"Alex","is_host":true,"is_online":true}]"""
                    url.contains("/jam_queue?") ->
                        """[{"id":"q1","room_id":"r1","track_data":{"id":"t1","title":"Nightcall","artist":"Kavinsky","durationMs":258000},"added_by":"u1","added_by_name":"Alex","position":0,"is_played":false}]"""
                    url.contains("/jam_votes?") ->
                        """[{"id":"v1","room_id":"r1","user_id":"u2","vote":"skip"}]"""
                    else -> "[]"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(jsonMedia))
                    .build()
            }
            .build()

        val authClient = mockk<SupabaseAuthClient>(relaxed = true)
        coEvery { authClient.getValidAccessToken(any()) } returns Result.success("test-jwt-token")
        val rest = SupabaseRestClient(
            authClient = authClient,
            config = SupabaseConfig(url = "https://example.supabase.co", publishableKey = "pk"),
            httpClient = httpClient
        )

        val publicJams = rest.listPublicJams().getOrThrow()
        assertEquals(1, publicJams.size)
        assertEquals("PARTY123", publicJams.first().roomCode)

        val room = rest.getRoom("r1").getOrThrow()
        assertNotNull(room)
        assertEquals("Late Night", room?.roomName)

        val participants = rest.getParticipants("r1").getOrThrow()
        assertEquals(1, participants.size)
        assertTrue(participants.first().isHost)

        val queue = rest.getQueue("r1").getOrThrow()
        assertEquals(1, queue.size)
        assertEquals("Nightcall", queue.first().track.title)

        val votes = rest.getVotes("r1").getOrThrow()
        assertEquals(1, votes.size)
        assertEquals("skip", votes.first().vote)

        // Parameterized TypeToken round-trip for RecentJamEntry list used by SettingsRepository
        val gson = Gson()
        val recentType = TypeToken.getParameterized(List::class.java, RecentJamEntry::class.java).type
        val encoded = gson.toJson(listOf(RecentJamEntry(roomCode = "PARTY123", roomName = "Late Night", hostName = "Alex")))
        val decoded = gson.fromJson<List<RecentJamEntry>>(encoded, recentType)
        assertEquals(1, decoded.size)
        assertEquals("PARTY123", decoded.first().roomCode)
    }
}
