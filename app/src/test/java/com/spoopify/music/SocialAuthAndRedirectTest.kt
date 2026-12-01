package com.spoopify.music

import com.google.gson.JsonParser
import com.spoopify.music.data.supabase.DirectMessageDto
import com.spoopify.music.data.supabase.FriendRequestDto
import com.spoopify.music.data.supabase.FriendSummaryDto
import com.spoopify.music.data.supabase.JamMessageDto
import com.spoopify.music.data.supabase.JamRealtimeEvent
import com.spoopify.music.data.supabase.SignUpOutcome
import com.spoopify.music.data.supabase.SocialRealtimeClient
import com.spoopify.music.data.supabase.SocialRealtimeEvent
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.data.supabase.SupabaseRealtimeClient
import com.spoopify.music.data.supabase.SupabaseRestClient
import com.spoopify.music.domain.model.FriendRequestDirection
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.jam.JamManager
import com.spoopify.music.sharing.FriendShareTarget
import com.spoopify.music.sharing.SpoopifyDeepLink
import com.spoopify.music.sharing.SpoopifyLinkCodec
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class SocialAuthAndRedirectTest {

    private data class RecordedHttpReq(
        val method: String,
        val path: String,
        val body: String
    )

    private val openServers = mutableListOf<ServerSocket>()

    @After
    fun tearDown() {
        openServers.forEach { runCatching { it.close() } }
        openServers.clear()
    }

    private fun startScriptedHttpServer(
        responses: List<Pair<Int, String>>,
        recorded: CopyOnWriteArrayList<RecordedHttpReq>
    ): String {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        openServers.add(server)
        var idx = 0
        Thread({
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val input = s.getInputStream()
                    val headerBuf = java.io.ByteArrayOutputStream()
                    var prev3 = 0
                    var prev2 = 0
                    var prev1 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBuf.write(b)
                        if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                        prev3 = prev2
                        prev2 = prev1
                        prev1 = b
                    }
                    val hdrLines = headerBuf.toString("UTF-8").split("\r\n")
                    val reqLine = hdrLines.firstOrNull().orEmpty().split(" ")
                    val method = reqLine.getOrElse(0) { "GET" }
                    val path = reqLine.getOrElse(1) { "/" }
                    val contentLen = hdrLines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    val bodyBytes = ByteArray(contentLen)
                    var read = 0
                    while (read < contentLen) {
                        val r = input.read(bodyBytes, read, contentLen - read)
                        if (r <= 0) break
                        read += r
                    }
                    recorded.add(RecordedHttpReq(method, path, bodyBytes.decodeToString()))
                    val (code, respBody) = responses.getOrElse(idx) { 200 to "{}" }
                    idx++
                    val payloadBytes = respBody.toByteArray(Charsets.UTF_8)
                    val hdr = if (code == 204) {
                        "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                    } else {
                        "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${payloadBytes.size}\r\nConnection: close\r\n\r\n"
                    }
                    s.getOutputStream().write(hdr.toByteArray())
                    if (code != 204) s.getOutputStream().write(payloadBytes)
                    s.getOutputStream().flush()
                }
            }
        }, "TestScriptedHttp").apply { isDaemon = true; start() }
        return "http://127.0.0.1:${server.localPort}"
    }

    @Test
    fun `UsernameValidator normalizes handles and rejects invalid usernames`() {
        assertEquals("alice_99", UsernameValidator.normalize("  @Alice_99 "))
        assertTrue(UsernameValidator.isValid("@spoop_user1"))
        assertNull(UsernameValidator.validationError("bob_2026"))

        assertFalse(UsernameValidator.isValid("ab"))
        assertFalse(UsernameValidator.isValid("a".repeat(25)))
        assertFalse(UsernameValidator.isValid("bad name"))
        assertFalse(UsernameValidator.isValid("bad.name"))
        assertNotNull(UsernameValidator.validationError("ab"))
    }

    @Test
    fun `SupabaseConfig and deep-link parser use HTTPS App Link redirect and never default to localhost`() {
        val cfg = SupabaseConfig(url = "https://stbvqjxihectfrtaenyo.supabase.co", publishableKey = "sb_pub_test")
        assertTrue(cfg.authRedirectUrl.startsWith("https://spoopify.pages.dev/auth/callback"))
        assertFalse(cfg.authRedirectUrl.contains("localhost"))

        val httpsLink = "https://spoopify.pages.dev/auth/callback#access_token=abc&refresh_token=def"
        val customSchemeLink = "spoopify://auth/callback?token_hash=th_123&type=signup"
        assertTrue(SpoopifyLinkCodec.parseDeepLink(httpsLink) is SpoopifyDeepLink.AuthCallback)
        assertTrue(SpoopifyLinkCodec.parseDeepLink(customSchemeLink) is SpoopifyDeepLink.AuthCallback)
    }

    @Test
    fun `signUp sends normalized username metadata and enforces email confirmation when session absent`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                200 to """{"id":"uid-1","email":"alice@example.com","confirmation_sent_at":"2026-11-29T00:00:00Z"}"""
            ),
            recorded = requests
        )
        val cfg = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test")
        val auth = SupabaseAuthClient(settingsRepository = null, config = cfg, httpClient = OkHttpClient())
        val result = auth.signUp("alice@example.com", "secret123", "@Alice_Music")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow() is SignUpOutcome.ConfirmationRequired)
        val recorded = requests.first()
        assertTrue(recorded.path.contains("redirect_to=https%3A%2F%2Fspoopify.pages.dev%2Fauth%2Fcallback"))
        val sentBody = JsonParser.parseString(recorded.body).asJsonObject
        assertEquals("alice_music", sentBody.getAsJsonObject("data").get("username").asString)
    }

    @Test
    fun `unconfirmed auth JSON payload cannot auto sign in`() {
        val auth = SupabaseAuthClient(settingsRepository = null)
        val raw = JsonParser.parseString(
            """
            {
              "access_token": "tok",
              "refresh_token": "ref",
              "expires_in": 3600,
              "user": {
                "id": "u1",
                "email": "test@example.com",
                "email_confirmed_at": null,
                "confirmed_at": null,
                "user_metadata": { "username": "alice_1" }
              }
            }
            """.trimIndent()
        ).asJsonObject
        assertNull("Unconfirmed user must never parse into an active signed-in session", auth.parseSessionFromJson(raw))
    }

    @Test
    fun `JamManager exposes no confirmation bypass methods`() {
        val methods = JamManager::class.java.declaredMethods.map { it.name }
        assertFalse(methods.contains("completeSignInAfterConfirmation"))
        assertFalse(methods.contains("hasPendingSignUpPassword"))
    }

    @Test
    fun `REST client executes friend request, removeFriend, direct message, and jam chat RPCs cleanly`() = runTest {
        val mockAuth = mockk<SupabaseAuthClient>()
        coEvery { mockAuth.getValidAccessToken(any()) } returns Result.success("jwt-token-1")

        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                200 to """[{"request_id":"req-1","status":"pending","target_user_id":"u-bob","target_username":"bob_99"}]""",
                200 to """{"id":"dm-1","conversation_id":"conv-1","sender_id":"u-alice","sender_username":"alice_1","body":"hello bob","created_at":"2026-11-29T08:00:00Z"}""",
                200 to """{"id":"jm-1","room_id":"room-1","sender_id":"u-alice","sender_username":"alice_1","body":"banger track!","created_at":"2026-11-29T08:05:00Z"}""",
                204 to ""
            ),
            recorded = requests
        )
        val cfg = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test")
        val rest = SupabaseRestClient(mockAuth, cfg, OkHttpClient())

        val reqRes = rest.sendFriendRequest("@Bob_99").getOrThrow()
        assertEquals("bob_99", reqRes.targetUsername)
        assertEquals("pending", reqRes.status)

        val dmRes = rest.sendDirectMessage("conv-1", "hello bob").getOrThrow()
        assertEquals("alice_1", dmRes.senderUsername)
        assertEquals("hello bob", dmRes.body)

        val jmRes = rest.sendJamMessage("room-1", "banger track!").getOrThrow()
        assertEquals("@alice_1", jmRes.senderName)
        assertEquals("banger track!", jmRes.text)

        val delRes = rest.removeFriend("bbbbbbbb-0000-0000-0000-000000000001", "aaaaaaaa-0000-0000-0000-000000000001")
        assertTrue(delRes.isSuccess)
        val delReq = requests[3]
        assertEquals("DELETE", delReq.method)
        assertTrue(delReq.path.contains("user_low_id=eq.aaaaaaaa-0000-0000-0000-000000000001"))
        assertTrue(delReq.path.contains("user_high_id=eq.bbbbbbbb-0000-0000-0000-000000000001"))
    }

    @Test
    fun `DTO mappers and Realtime events decode jam_messages and direct_messages accurately`() = runTest {
        val jamDto = JamMessageDto(
            id = "m1",
            room_id = "r1",
            sender_id = "u1",
            sender_username = "dj_luna",
            body = "queue next",
            created_at = "2026-11-29T08:10:00Z"
        ).toDomain()
        assertEquals("@dj_luna", jamDto.senderName)
        assertEquals("queue next", jamDto.text)

        val dmDto = DirectMessageDto(
            id = "dm-2",
            conversation_id = "c-9",
            sender_id = "u2",
            sender_username = "max_beat",
            body = "yo",
            created_at = "2026-11-29T08:11:00Z"
        ).toDomain()
        assertEquals("max_beat", dmDto.senderUsername)
        assertEquals("yo", dmDto.body)

        val reqDto = FriendRequestDto(
            id = "fr-1",
            sender_id = "u2",
            receiver_id = "u1",
            direction = "incoming",
            counterparty_user_id = "u2",
            counterparty_username = "max_beat",
            status = "pending"
        ).toDomain()
        assertEquals(FriendRequestDirection.INCOMING, reqDto.direction)
        assertEquals("max_beat", reqDto.counterpartyUsername)

        val friendDto = FriendSummaryDto(
            friend_user_id = "u2",
            username = "max_beat",
            is_online = true,
            conversation_id = "c-9",
            unread_count = 3,
            last_message_preview = "yo"
        ).toDomain()
        assertTrue(friendDto.isOnline)
        assertEquals(3, friendDto.unreadCount)

        val jamRt = SupabaseRealtimeClient()
        val emittedEvents = mutableListOf<JamRealtimeEvent>()
        @OptIn(ExperimentalCoroutinesApi::class)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            jamRt.events.collect { emittedEvents.add(it) }
        }
        val jamFrame = """
            {
              "topic": "realtime:public:jam_r1",
              "event": "postgres_changes",
              "payload": {
                "data": {
                  "table": "jam_messages",
                  "type": "INSERT",
                  "record": {
                    "id": "m2",
                    "room_id": "r1",
                    "sender_id": "u1",
                    "sender_username": "dj_luna",
                    "body": "drop incoming",
                    "created_at": "2026-11-29T08:12:00Z"
                  }
                }
              }
            }
        """.trimIndent()
        jamRt.handleIncomingMessage(null, jamFrame)
        collectJob.cancel()
        val emitted = emittedEvents.firstOrNull()
        assertTrue(emitted is JamRealtimeEvent.JamChatUpsert)
        assertEquals("@dj_luna", (emitted as JamRealtimeEvent.JamChatUpsert).message.senderName)
    }

    @Test
    fun `SocialRealtimeClient decodes direct_messages insert event cleanly`() = runTest {
        val socialRt = SocialRealtimeClient()
        val collected = mutableListOf<SocialRealtimeEvent>()
        @OptIn(ExperimentalCoroutinesApi::class)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            socialRt.events.collect { collected.add(it) }
        }
        val frame = """
            {
              "topic": "realtime:public:social_u1",
              "event": "postgres_changes",
              "payload": {
                "data": {
                  "table": "direct_messages",
                  "type": "INSERT",
                  "record": {
                    "id": "dm-99",
                    "conversation_id": "c-1",
                    "sender_id": "u2",
                    "sender_username": "nora_v",
                    "body": "listen to this",
                    "created_at": "2026-11-29T08:15:00Z"
                  }
                }
              }
            }
        """.trimIndent()
        val handleMethod = SocialRealtimeClient::class.java.getDeclaredMethod("handleFrame", String::class.java)
        handleMethod.isAccessible = true
        handleMethod.invoke(socialRt, frame)
        collectJob.cancel()

        val ev = collected.firstOrNull()
        assertTrue(ev is SocialRealtimeEvent.DirectMessageUpsert)
        assertEquals("nora_v", (ev as SocialRealtimeEvent.DirectMessageUpsert).message.senderUsername)
        assertEquals("listen to this", ev.message.body)
    }

    @Test
    fun `buildChatShareMessage formats song and playlist chat shares without losing share URL`() {
        val songUrl = SpoopifyLinkCodec.buildSongShareUrl("songAbcd12")
        val songBase = SpoopifyLinkCodec.buildSongShareMessage("Midnight City", "M83", "songAbcd12")
        val withNote = SpoopifyLinkCodec.buildChatShareMessage(songBase, songUrl, note = "check this out")
        assertTrue(withNote.startsWith("check this out\n"))
        assertTrue(withNote.endsWith(songUrl))
        val parsedSong = SpoopifyLinkCodec.parseDeepLink(withNote)
        assertTrue(parsedSong is SpoopifyDeepLink.SharedSong)
        assertEquals("songAbcd12", (parsedSong as SpoopifyDeepLink.SharedSong).shareId)

        val plUrl = SpoopifyLinkCodec.buildPlaylistShareUrl("plWxyz98")
        val longTitle = "Very Long Playlist Name ".repeat(60)
        val plBase = SpoopifyLinkCodec.buildPlaylistShareMessage(longTitle, 14, "plWxyz98")
        val bounded = SpoopifyLinkCodec.buildChatShareMessage(plBase, plUrl, note = "my favorites")
        assertTrue(bounded.length <= 1000)
        assertTrue(bounded.endsWith(plUrl))
        val parsedPlaylist = SpoopifyLinkCodec.parseDeepLink(bounded)
        assertTrue(parsedPlaylist is SpoopifyDeepLink.SharedPlaylist)
        assertEquals("plWxyz98", (parsedPlaylist as SpoopifyDeepLink.SharedPlaylist).shareId)
    }

    @Test
    fun `FriendShareTarget formats labels for song and playlist shares`() {
        val songTarget = FriendShareTarget.SongTrack(
            Track(
                id = "t1",
                title = "Starlight",
                artist = "Muse",
                album = "Black Holes",
                filePath = ""
            )
        )
        assertFalse(songTarget.isPlaylist)
        assertEquals("Starlight", songTarget.displayTitle)
        assertEquals("Muse", songTarget.displaySubtitle)

        val playlistTarget = FriendShareTarget.LocalPlaylist(
            Playlist(id = "p1", name = "Late Night", trackCount = 12)
        )
        assertTrue(playlistTarget.isPlaylist)
        assertEquals("Late Night", playlistTarget.displayTitle)
        assertEquals("Playlist • 12 songs", playlistTarget.displaySubtitle)

        val jamTarget = FriendShareTarget.JamInvite(
            room = com.spoopify.music.domain.model.JamRoom(
                id = "r1",
                roomCode = "XYZ12345",
                roomName = "Road Trip Jam",
                hostId = "u1",
                isPrivate = false,
                maxParticipants = 20,
                hasPasscode = true
            ),
            passcode = "4242"
        )
        assertFalse(jamTarget.isPlaylist)
        assertEquals("Road Trip Jam", jamTarget.displayTitle)
        assertEquals("Jam • XYZ12345 • Passcode included", jamTarget.displaySubtitle)
    }

    @Test
    fun `DirectMessageDto parses image_url and sendDirectMessage handles image and text messages cleanly`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                200 to """{"id":"m1","conversation_id":"c1","sender_id":"u1","sender_username":"platinum1","body":"hello","image_url":null,"created_at":"2026-11-29T10:00:00Z"}""",
                200 to """{"id":"m2","conversation_id":"c1","sender_id":"u1","sender_username":"platinum1","body":"","image_url":"https://stbvqjxihectfrtaenyo.supabase.co/storage/v1/object/public/chat-images/u1/c1/a.jpg","created_at":"2026-11-29T10:01:00Z"}"""
            ),
            recorded = requests
        )
        val cfg = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test")
        val mockAuth = mockk<SupabaseAuthClient>(relaxed = true)
        coEvery { mockAuth.getValidAccessToken(any()) } returns Result.success("jwt-token")
        val rest = SupabaseRestClient(authClient = mockAuth, config = cfg, httpClient = OkHttpClient())

        val textRes = rest.sendDirectMessage("c1", "hello").getOrThrow()
        assertNull(textRes.imageUrl)
        val textBody = JsonParser.parseString(requests[0].body).asJsonObject
        assertFalse(textBody.has("p_image_url"))

        val imgUrl = "https://stbvqjxihectfrtaenyo.supabase.co/storage/v1/object/public/chat-images/u1/c1/a.jpg"
        val imgRes = rest.sendDirectMessage("c1", "", imgUrl).getOrThrow()
        assertEquals(imgUrl, imgRes.imageUrl)
        val imgBody = JsonParser.parseString(requests[1].body).asJsonObject
        assertEquals(imgUrl, imgBody.get("p_image_url").asString)
    }

    @Test
    fun `verifyEmailOtp strips spaces and dashes cleanly before verifying signup code`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                200 to """{"access_token":"at_1","refresh_token":"rt_1","expires_in":3600,"user":{"id":"u1","email":"platishere1@gmail.com","user_metadata":{"username":"platinum1"}}}"""
            ),
            recorded = requests
        )
        val cfg = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test")
        val auth = SupabaseAuthClient(settingsRepository = null, config = cfg, httpClient = OkHttpClient())
        val res = auth.verifyEmailOtp("platishere1@gmail.com", " 123-456 ")
        assertTrue(res.isSuccess)
        assertEquals("platinum1", res.getOrThrow().user.resolvedUsernameOrNull)
        val posted = JsonParser.parseString(requests.first().body).asJsonObject
        assertEquals("signup", posted.get("type").asString)
        assertEquals("123456", posted.get("token").asString)
    }

    @Test
    fun `duplicate signUp returning empty identities automatically triggers resendConfirmation`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                200 to """{"id":"u1","email":"platishere1@gmail.com","identities":[]}""",
                200 to """{}"""
            ),
            recorded = requests
        )
        val cfg = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test")
        val auth = SupabaseAuthClient(settingsRepository = null, config = cfg, httpClient = OkHttpClient())
        val res = auth.signUp("platishere1@gmail.com", "secret123", "platinum1")
        assertTrue(res.isSuccess)
        val outcome = res.getOrThrow() as com.spoopify.music.data.supabase.SignUpOutcome.ConfirmationRequired
        assertTrue(outcome.resentExisting)
        assertEquals(2, requests.size)
        assertTrue(requests[0].path.contains("/auth/v1/signup"))
        assertTrue(requests[1].path.contains("/auth/v1/resend"))
    }

    @Test
    fun `uploadChatImage retries after 520 with a fresh UUID object path and returns public URL`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                520 to """{"error":"Cloudflare 520"}""",
                200 to """{"Key":"chat-images/u1/conv-1/second.jpg"}"""
            ),
            recorded = requests
        )
        val helperAuth = SupabaseAuthClient(settingsRepository = null)
        val session = helperAuth.parseSessionFromJson(
            JsonParser.parseString(
                """
                {
                  "access_token": "jwt-1",
                  "refresh_token": "ref-1",
                  "expires_in": 3600,
                  "user": {
                    "id": "u1",
                    "email": "u1@example.com",
                    "email_confirmed_at": "2026-11-29T00:00:00Z",
                    "user_metadata": { "username": "platinum1" }
                  }
                }
                """.trimIndent()
            ).asJsonObject
        )!!
        val cfg = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test")
        val mockAuth = mockk<SupabaseAuthClient>(relaxed = true)
        every { mockAuth.currentSessionOrNull() } returns session
        coEvery { mockAuth.getValidAccessToken(any()) } returns Result.success("jwt-1")
        val rest = SupabaseRestClient(authClient = mockAuth, config = cfg, httpClient = OkHttpClient())

        val uploadedUrl = rest.uploadChatImage("conv-1", byteArrayOf(1, 2, 3, 4), "image/jpeg").getOrThrow()
        assertEquals(2, requests.size)
        assertEquals("POST", requests[0].method)
        assertEquals("POST", requests[1].method)
        assertNotEquals("Retry must allocate a fresh object UUID path", requests[0].path, requests[1].path)
        val expectedObjectSuffix = requests[1].path.removePrefix("/storage/v1/object/chat-images/")
        assertEquals("$baseUrl/storage/v1/object/public/chat-images/$expectedObjectSuffix", uploadedUrl)
    }

    @Test
    fun `listPublicJams filters out stale rooms with zero active participants`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                200 to """
                    [
                      {"id":"r-old","room_code":"OLD11111","room_name":"Past Jam","host_id":"u1","host_name":"plat","max_participants":20,"participant_count":0,"has_passcode":false,"is_locked":false,"is_playing":true,"updated_at":"2026-11-27T15:00:00Z"},
                      {"id":"r-live","room_code":"LIVE2222","room_name":"Live Jam","host_id":"u2","host_name":"dj","max_participants":20,"participant_count":2,"has_passcode":false,"is_locked":false,"is_playing":true,"updated_at":"2026-11-29T20:00:00Z"}
                    ]
                """.trimIndent()
            ),
            recorded = requests
        )
        val cfg = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test")
        val mockAuth = mockk<SupabaseAuthClient>(relaxed = true)
        coEvery { mockAuth.getValidAccessToken(any()) } returns Result.success("jwt-1")
        val rest = SupabaseRestClient(authClient = mockAuth, config = cfg, httpClient = OkHttpClient())

        val rooms = rest.listPublicJams().getOrThrow()
        assertEquals(1, rooms.size)
        assertEquals("LIVE2222", rooms.first().roomCode)
        assertEquals(2, rooms.first().participantCount)
    }
}
