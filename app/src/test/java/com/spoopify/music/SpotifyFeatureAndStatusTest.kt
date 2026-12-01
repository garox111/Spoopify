package com.spoopify.music

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.spoopify.music.data.supabase.FriendSummaryDto
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.data.supabase.SupabaseRestClient
import com.spoopify.music.domain.SpotifyMixGenerator
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.Track
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class SpotifyFeatureAndStatusTest {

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
                    val statusText = when (code) {
                        200 -> "OK"
                        404 -> "Not Found"
                        else -> "Error"
                    }
                    val respHeader = "HTTP/1.1 $code $statusText\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${payloadBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    s.getOutputStream().write(respHeader.toByteArray(Charsets.UTF_8))
                    s.getOutputStream().write(payloadBytes)
                    s.getOutputStream().flush()
                }
            }
        }, "test-http-${server.localPort}").apply {
            isDaemon = true
            start()
        }
        return "http://127.0.0.1:${server.localPort}"
    }

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String = "Album",
        genre: String = "",
        playCount: Int = 0,
        lastPlayed: Long = 0L,
        isFavorite: Boolean = false
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        genre = genre,
        filePath = "/tmp/$id.mp3",
        playCount = playCount,
        lastPlayed = lastPlayed,
        isFavorite = isFavorite
    )

    @Test
    fun `FriendSummary listeningStatusText formats online listening status cleanly`() {
        val onlinePlaying = FriendSummary(
            friendUserId = "u1",
            username = "alice",
            isOnline = true,
            nowPlayingTitle = "Starboy",
            nowPlayingArtist = "The Weeknd"
        )
        assertEquals("Listening to Starboy \u2014 The Weeknd", onlinePlaying.listeningStatusText)

        val unknownArtist = onlinePlaying.copy(nowPlayingArtist = "Unknown Artist")
        assertEquals("Listening to Starboy", unknownArtist.listeningStatusText)

        val offlineFriend = onlinePlaying.copy(isOnline = false)
        assertNull(offlineFriend.listeningStatusText)

        val idleFriend = onlinePlaying.copy(nowPlayingTitle = "   ")
        assertNull(idleFriend.listeningStatusText)
    }

    @Test
    fun `FriendSummaryDto decodes now playing fields from JSON`() {
        val rawJson = """
            {
              "friend_user_id": "u2",
              "username": "bob_beats",
              "is_online": true,
              "now_playing_title": "Blinding Lights",
              "now_playing_artist": "The Weeknd",
              "now_playing_updated_at": "2026-11-29T15:30:00Z"
            }
        """.trimIndent()
        val dto = Gson().fromJson(rawJson, FriendSummaryDto::class.java)
        val domain = dto.toDomain()
        assertEquals("u2", domain.friendUserId)
        assertEquals("Blinding Lights", domain.nowPlayingTitle)
        assertEquals("The Weeknd", domain.nowPlayingArtist)
        assertTrue(domain.nowPlayingUpdatedAtMs > 0L)
        assertEquals("Listening to Blinding Lights \u2014 The Weeknd", domain.listeningStatusText)
    }

    @Test
    fun `updatePresenceHeartbeat sends 3 args and falls back to legacy 1 arg on PGRST202`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedHttpReq>()
        val baseUrl = startScriptedHttpServer(
            responses = listOf(
                404 to """{"code":"PGRST202","message":"Could not find the function public.update_presence_heartbeat"}""",
                200 to "null",
                200 to "null"
            ),
            recorded = requests
        )
        val mockAuth = mockk<SupabaseAuthClient>()
        coEvery { mockAuth.getValidAccessToken() } returns Result.success("token_abc")
        val rest = SupabaseRestClient(
            authClient = mockAuth,
            config = SupabaseConfig(url = baseUrl, publishableKey = "sb_pub_test"),
            httpClient = OkHttpClient()
        )

        val firstRes = rest.updatePresenceHeartbeat(
            isOnline = true,
            nowPlayingTitle = "Nights",
            nowPlayingArtist = "Frank Ocean"
        )
        assertTrue(firstRes.isSuccess)
        assertEquals(2, requests.size)

        val attempt1 = JsonParser.parseString(requests[0].body).asJsonObject
        assertEquals("Nights", attempt1.get("p_now_playing_title").asString)
        assertEquals("Frank Ocean", attempt1.get("p_now_playing_artist").asString)

        val fallback = JsonParser.parseString(requests[1].body).asJsonObject
        assertTrue(fallback.get("p_is_online").asBoolean)
        assertNull(fallback.get("p_now_playing_title"))

        // Subsequent heartbeat should go directly to legacy 1-arg RPC once schema mismatch detected
        val secondRes = rest.updatePresenceHeartbeat(true, "Ivy", "Frank Ocean")
        assertTrue(secondRes.isSuccess)
        assertEquals(3, requests.size)
        val attempt3 = JsonParser.parseString(requests[2].body).asJsonObject
        assertNull(attempt3.get("p_now_playing_title"))
    }

    @Test
    fun `buildDailyMixes generates On Repeat Favorites Daily Mixes and Discover deterministically`() {
        val sample = listOf(
            track("t1", "Starboy", "The Weeknd", genre = "R&B", playCount = 15, lastPlayed = 5000L, isFavorite = true),
            track("t2", "After Hours", "The Weeknd", genre = "R&B", playCount = 10, lastPlayed = 4000L, isFavorite = true),
            track("t3", "Die For You", "The Weeknd", genre = "R&B", playCount = 8, lastPlayed = 3000L),
            track("t4", "505", "Arctic Monkeys", genre = "Indie Rock", playCount = 7, isFavorite = true),
            track("t5", "Do I Wanna Know", "Arctic Monkeys", genre = "Indie Rock", playCount = 6),
            track("t6", "Instant Crush", "Daft Punk", genre = "Synthpop", playCount = 4),
            track("t7", "Something About Us", "Daft Punk", genre = "Synthpop", playCount = 0)
        )

        val mixesDayA = SpotifyMixGenerator.buildDailyMixes(
            allTracks = sample,
            favoriteTracks = sample.filter { it.isFavorite },
            nowMs = 1_796_000_000_000L
        )
        val mixesDayASecondRun = SpotifyMixGenerator.buildDailyMixes(
            allTracks = sample,
            favoriteTracks = sample.filter { it.isFavorite },
            nowMs = 1_796_000_000_000L
        )

        assertTrue(mixesDayA.any { it.title == "On Repeat" })
        assertTrue(mixesDayA.any { it.title == "Favorites Mix" })
        assertTrue(mixesDayA.any { it.title == "Daily Mix 1" })
        assertTrue(mixesDayA.any { it.title == "Discover Mix" })
        assertEquals(
            mixesDayA.map { it.id to it.tracks.map { t -> t.id } },
            mixesDayASecondRun.map { it.id to it.tracks.map { t -> t.id } }
        )
    }

    @Test
    fun `buildSongRadioQueue pins seed first and ranks same artist and genre ahead of unrelated tracks`() {
        val seed = track("seed", "Redbone", "Childish Gambino", album = "Awaken, My Love!", genre = "Funk")
        val sameArtist = track("a1", "3005", "Childish Gambino", album = "Because the Internet", genre = "Hip-Hop")
        val featuredOverlap = track("a2", "Monsters", "21 Savage, Childish Gambino", genre = "Hip-Hop")
        val sameGenre = track("g1", "Superstition", "Stevie Wonder", album = "Talking Book", genre = "Funk")
        val unrelated = track("u1", "Moonlight Sonata", "Beethoven", album = "Classical", genre = "Classical")

        val radio = SpotifyMixGenerator.buildSongRadioQueue(
            seed = seed,
            allTracks = listOf(unrelated, sameGenre, seed, featuredOverlap, sameArtist)
        )

        assertEquals("seed", radio.first().id)
        assertEquals("a1", radio[1].id)
        assertTrue(radio.indexOf(sameGenre) < radio.indexOf(unrelated))
        assertEquals(5, radio.distinctBy { it.id }.size)
    }

    @Test
    fun `assetlinks json includes current APK SHA256 and link codec parses all Spoopify link types`() {
        val assetLinksFile = java.io.File("spoopify-cloudflare-upload/.well-known/assetlinks.json")
            .takeIf { it.exists() }
            ?: java.io.File("../spoopify-cloudflare-upload/.well-known/assetlinks.json")
        assertTrue("Missing spoopify-cloudflare-upload/.well-known/assetlinks.json", assetLinksFile.exists())
        val content = assetLinksFile.readText()
        assertTrue(
            "assetlinks.json must contain active APK SHA-256 fingerprint",
            content.contains("42:48:A2:2A:55:9C:7B:11:41:03:44:4D:18:9E:8A:AC:2C:04:73:CB:26:2E:CD:21:C4:EF:8A:7F:63:FC:0E:56")
        )

        assertTrue(com.spoopify.music.sharing.SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/song/abc_12345") is com.spoopify.music.sharing.SpoopifyDeepLink.SharedSong)
        assertTrue(com.spoopify.music.sharing.SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/playlist/pl_123456") is com.spoopify.music.sharing.SpoopifyDeepLink.SharedPlaylist)
        assertTrue(com.spoopify.music.sharing.SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/jam/ABCD1234?p=99") is com.spoopify.music.sharing.SpoopifyDeepLink.JamInvite)
        assertTrue(com.spoopify.music.sharing.SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/join/ABCD1234") is com.spoopify.music.sharing.SpoopifyDeepLink.JamInvite)
        assertTrue(com.spoopify.music.sharing.SpoopifyLinkCodec.parseDeepLink("spoopify://join/WXYZ9876") is com.spoopify.music.sharing.SpoopifyDeepLink.JamInvite)
        assertTrue(com.spoopify.music.sharing.SpoopifyLinkCodec.parseDeepLink("https://spoopify.pages.dev/auth/callback?token_hash=abc") is com.spoopify.music.sharing.SpoopifyDeepLink.AuthCallback)
    }
}
