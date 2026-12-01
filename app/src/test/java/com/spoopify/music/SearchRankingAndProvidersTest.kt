package com.spoopify.music

import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.importer.ExternalMetadataResolver
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.TrackMatcher
import com.spoopify.music.importer.YtDlpDownloader
import com.spoopify.music.importer.providers.JamendoSearchProvider
import com.spoopify.music.importer.providers.ProviderCredentials
import com.spoopify.music.importer.providers.SoundCloudSearchProvider
import com.spoopify.music.importer.providers.YouTubeSearchProvider
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class SearchRankingAndProvidersTest {

    @Test
    fun jukeboxOfficialAudioQueryConstructionAndTitleParsingWorkCleanly() {
        assertEquals("The Weeknd - Blinding Lights Official Audio", TrackMatcher.buildOfficialAudioQuery("The Weeknd", "Blinding Lights"))
        assertEquals("Blinding Lights Official Audio", TrackMatcher.buildOfficialAudioQuery("Spotify", "Blinding Lights"))
        assertEquals("blinding lights official audio", TrackMatcher.buildSpotifyTextOfficialQuery("blinding lights"))
        assertEquals("blinding lights Official Audio", TrackMatcher.buildSpotifyTextOfficialQuery("blinding lights Official Audio"))

        val (parsedArtist, parsedTitle) = TrackMatcher.parseArtistAndTitle(
            rawTitle = "The Weeknd - Blinding Lights (Official Audio)",
            fallbackChannel = "TheWeekndVEVO"
        )
        assertEquals("The Weeknd", parsedArtist)
        assertEquals("Blinding Lights (Official Audio)", parsedTitle)
        assertEquals("blinding lights", TrackMatcher.normalizeText(parsedTitle))
    }

    @Test
    fun spotifyEmbedHtmlResolutionExtractsExactArtistAndTrack() = runTest {
        val html = """
            <html><script id="__NEXT_DATA__">{"props":{"pageProps":{"state":{"data":{"entity":{"type":"track","name":"Starboy"},"artists":[{"name":"The Weeknd"}]}}}}}</script></html>
        """.trimIndent()
        val (title, artist) = ExternalMetadataResolver.parseSpotifyEmbedHtml(html)
        assertEquals("Starboy", title)
        assertEquals("The Weeknd", artist)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (code, mime, body) = when {
                    url.contains("open.spotify.com/oembed") -> Triple(
                        200,
                        "application/json",
                        """{"title":"Starboy","provider_name":"Spotify","thumbnail_url":"https://i.scdn.co/image/starboy"}"""
                    )
                    url.contains("open.spotify.com/embed/track/") -> Triple(200, "text/html", html)
                    else -> Triple(404, "text/plain", "")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(mime.toMediaType()))
                    .build()
            }
            .build()

        val meta = ExternalMetadataResolver(client)
            .resolveSpotifyOEmbed("https://open.spotify.com/track/7MXVkk9YMctZqd1Srtv4MB")
            .getOrThrow()
        assertEquals("Starboy", meta.title)
        assertEquals("The Weeknd", meta.artist)
        assertEquals("https://i.scdn.co/image/starboy", meta.thumbnailUrl)
    }

    @Test
    fun spotifyTextSearchQueriesOfficialAudioFirstAndFallsBackToPlainQuery() = runTest {
        val seenQueries = mutableListOf<String>()
        val fakeExec = object : YtDlpDownloader.YtDlpExecutor {
            override suspend fun ensureReady(): Result<Unit> = Result.success(Unit)
            override fun ffmpegLocation(): String? = null
            override fun execute(
                target: String,
                options: List<Pair<String, String?>>,
                processId: String?,
                cancelToken: AtomicBoolean?,
                onLine: ((Float, String) -> Unit)?
            ): YtDlpDownloader.ExecutionOutput {
                seenQueries.add(target)
                return when (target) {
                    "ytsearch10:Blinding Lights official audio" -> YtDlpDownloader.ExecutionOutput(
                        0,
                        "The Weeknd - Blinding Lights (Official Audio)###TheWeekndVEVO###3:22###https://www.youtube.com/watch?v=ytOfficial1",
                        ""
                    )
                    "ytsearch10:rare song official audio" -> YtDlpDownloader.ExecutionOutput(0, "", "")
                    "ytsearch10:rare song" -> YtDlpDownloader.ExecutionOutput(
                        0,
                        "Rare Song###RareArtist###3:10###https://www.youtube.com/watch?v=ytFallback1",
                        ""
                    )
                    else -> YtDlpDownloader.ExecutionOutput(0, "", "")
                }
            }
            override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean): YtDlpDownloader.StreamProcesses {
                throw UnsupportedOperationException()
            }
        }

        val service = OnlineMusicSearchService(ytDlpDownloader = YtDlpDownloader(executor = fakeExec))

        // Case 1: Official audio query succeeds on first pass (NO API keys!)
        val hit = service.search("Blinding Lights", OnlineSearchEngine.SPOTIFY, limit = 10).getOrThrow()
        assertEquals("ytsearch10:Blinding Lights official audio", seenQueries.first())
        assertEquals(1, hit.size)
        assertEquals(OnlineSearchEngine.SPOTIFY, hit.first().sourceEngine)
        assertEquals("https://www.youtube.com/watch?v=ytOfficial1", hit.first().sourcePageUrl)

        // Case 2: Official audio returns empty -> automatically retries plain query
        seenQueries.clear()
        val fallback = service.search("rare song", OnlineSearchEngine.SPOTIFY, limit = 10).getOrThrow()
        assertEquals(listOf("ytsearch10:rare song official audio", "ytsearch10:rare song"), seenQueries)
        assertEquals(1, fallback.size)
        assertEquals("https://www.youtube.com/watch?v=ytFallback1", fallback.first().sourcePageUrl)
    }

    @Test
    fun spotifyUrlSearchBuildsArtistMinusTitleOfficialAudioQuery() = runTest {
        val seenQueries = mutableListOf<String>()
        val embedHtml = """{"entity":{"type":"track","name":"Starboy"},"artists":[{"name":"The Weeknd"}]}"""
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val full = chain.request().url.toString()
                val (mime, body) = when {
                    full.contains("open.spotify.com/oembed") ->
                        "application/json" to """{"title":"Starboy","thumbnail_url":"https://art/starboy.jpg"}"""
                    full.contains("open.spotify.com/embed/track/") ->
                        "text/html" to embedHtml
                    else -> "application/json" to "{}"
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

        val fakeExec = object : YtDlpDownloader.YtDlpExecutor {
            override suspend fun ensureReady(): Result<Unit> = Result.success(Unit)
            override fun ffmpegLocation(): String? = null
            override fun execute(
                target: String,
                options: List<Pair<String, String?>>,
                processId: String?,
                cancelToken: AtomicBoolean?,
                onLine: ((Float, String) -> Unit)?
            ): YtDlpDownloader.ExecutionOutput {
                seenQueries.add(target)
                return YtDlpDownloader.ExecutionOutput(
                    0,
                    "The Weeknd - Starboy (Official Audio)###TheWeekndVEVO###3:50###https://www.youtube.com/watch?v=ytStarboy11",
                    ""
                )
            }
            override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean): YtDlpDownloader.StreamProcesses {
                throw UnsupportedOperationException()
            }
        }

        val service = OnlineMusicSearchService(
            httpClient = client,
            ytDlpDownloader = YtDlpDownloader(httpClient = client, executor = fakeExec)
        )

        val res = service.search(
            "https://open.spotify.com/track/7MXVkk9YMctZqd1Srtv4MB",
            OnlineSearchEngine.SPOTIFY,
            limit = 10
        ).getOrThrow()

        assertEquals(listOf("ytsearch10:The Weeknd - Starboy Official Audio"), seenQueries)
        assertEquals(1, res.size)
        val matched = res.first()
        assertEquals(OnlineSearchEngine.SPOTIFY, matched.sourceEngine)
        assertEquals("https://art/starboy.jpg", matched.artworkUrl)
        assertEquals("https://www.youtube.com/watch?v=ytStarboy11", matched.sourcePageUrl)
        assertEquals(PlaybackMethod.EXOPLAYER_STREAM, matched.playbackMethod)
    }

    @Test
    fun soundCloudSearchUsesScSearchAndFallsBackToYouTubeWhilePreservingSource() = runTest {
        val seenTargets = mutableListOf<String>()
        val fakeExec = object : YtDlpDownloader.YtDlpExecutor {
            override suspend fun ensureReady(): Result<Unit> = Result.success(Unit)
            override fun ffmpegLocation(): String? = null
            override fun execute(
                target: String,
                options: List<Pair<String, String?>>,
                processId: String?,
                cancelToken: AtomicBoolean?,
                onLine: ((Float, String) -> Unit)?
            ): YtDlpDownloader.ExecutionOutput {
                seenTargets.add(target)
                return when (target) {
                    "scsearch10:synth mix" -> YtDlpDownloader.ExecutionOutput(
                        0,
                        "SC Track###SCArtist###3:20###https://soundcloud.com/artist/sc-track",
                        ""
                    )
                    "scsearch10:empty-on-sc" -> YtDlpDownloader.ExecutionOutput(0, "", "")
                    "ytsearch10:empty-on-sc" -> YtDlpDownloader.ExecutionOutput(
                        0,
                        "Empty On SC Original###Artist###2:45###https://www.youtube.com/watch?v=ytForSc0001",
                        ""
                    )
                    else -> YtDlpDownloader.ExecutionOutput(0, "", "")
                }
            }
            override fun startStreamPipeline(target: String, outputFile: File, cancelToken: AtomicBoolean): YtDlpDownloader.StreamProcesses {
                throw UnsupportedOperationException()
            }
        }

        val service = OnlineMusicSearchService(ytDlpDownloader = YtDlpDownloader(executor = fakeExec))

        val scHit = service.search("synth mix", OnlineSearchEngine.SOUNDCLOUD, limit = 10).getOrThrow()
        assertEquals(listOf("scsearch10:synth mix"), seenTargets)
        assertEquals(OnlineSearchEngine.SOUNDCLOUD, scHit.first().sourceEngine)
        assertEquals("https://soundcloud.com/artist/sc-track", scHit.first().sourcePageUrl)

        seenTargets.clear()
        val fbHit = service.search("empty-on-sc", OnlineSearchEngine.SOUNDCLOUD, limit = 10).getOrThrow()
        assertEquals(listOf("scsearch10:empty-on-sc", "ytsearch10:empty-on-sc"), seenTargets)
        assertEquals(1, fbHit.size)
        assertEquals(OnlineSearchEngine.SOUNDCLOUD, fbHit.first().sourceEngine)
        assertTrue(fbHit.first().matchedSourceLabel.contains("YouTube Fallback"))
        assertEquals("https://www.youtube.com/watch?v=ytForSc0001", fbHit.first().sourcePageUrl)
    }

    @Test
    fun jukeboxDelimitedLineParserExtractsAllFourFieldsAndSource() {
        val parsed = OnlineMusicSearchService.parseJukeboxDelimitedLine(
            line = "Blinding Lights (Official Audio)###TheWeekndVEVO###3:22###https://www.youtube.com/watch?v=fHI8X4OXluQ",
            sourceEngine = OnlineSearchEngine.SPOTIFY
        )
        assertNotNull(parsed)
        assertEquals("Blinding Lights (Official Audio)", parsed?.title)
        assertEquals("TheWeekndVEVO", parsed?.artist)
        assertEquals(202_000L, parsed?.durationMs)
        assertEquals("https://www.youtube.com/watch?v=fHI8X4OXluQ", parsed?.sourcePageUrl)
        assertEquals(OnlineSearchEngine.SPOTIFY, parsed?.sourceEngine)
        assertEquals(PlaybackMethod.YOUTUBE_IFRAME, parsed?.playbackMethod)

        val naArtist = OnlineMusicSearchService.parseJukeboxDelimitedLine(
            line = "Untitled Track###NA###NA###https://soundcloud.com/user/untitled",
            sourceEngine = OnlineSearchEngine.SOUNDCLOUD
        )
        assertEquals("SoundCloud", naArtist?.artist)
        assertEquals("--:--", naArtist?.formattedDuration)
        assertEquals(PlaybackMethod.SOUNDCLOUD_WIDGET, naArtist?.playbackMethod)
    }

    @Test
    fun rankingStrictlyFollowsOfficialAudioOverMusicVideoOverTopicOverCoversAndWrongArtist() {
        val wrongArtist = OnlineSearchResult(
            id = "wrong_artist",
            title = "Blinding Lights",
            artist = "Random Soundalike",
            durationMs = 200_000L,
            streamUrl = "https://www.youtube.com/watch?v=wrong111111",
            externalTrackId = "wrong111111",
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
            playbackMethod = PlaybackMethod.YOUTUBE_IFRAME
        )
        val cover = OnlineSearchResult(
            id = "cover",
            title = "Blinding Lights (Acoustic Cover)",
            artist = "Bedroom Singer",
            channelName = "Bedroom Singer",
            durationMs = 205_000L,
            streamUrl = "https://www.youtube.com/watch?v=cover111111",
            externalTrackId = "cover111111",
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
            playbackMethod = PlaybackMethod.YOUTUBE_IFRAME
        )
        val topic = OnlineSearchResult(
            id = "topic",
            title = "Blinding Lights",
            artist = "The Weeknd",
            channelName = "The Weeknd - Topic",
            durationMs = 200_000L,
            streamUrl = "https://www.youtube.com/watch?v=topic111111",
            externalTrackId = "topic111111",
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
            playbackMethod = PlaybackMethod.YOUTUBE_IFRAME
        )
        val officialMv = OnlineSearchResult(
            id = "official_mv",
            title = "The Weeknd - Blinding Lights (Official Music Video)",
            artist = "TheWeekndVEVO",
            channelName = "TheWeekndVEVO",
            durationMs = 200_000L,
            streamUrl = "https://www.youtube.com/watch?v=mv111111111",
            externalTrackId = "mv111111111",
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
            playbackMethod = PlaybackMethod.YOUTUBE_IFRAME
        )
        val officialAudio = OnlineSearchResult(
            id = "official_audio",
            title = "The Weeknd - Blinding Lights (Official Audio)",
            artist = "The Weeknd",
            channelName = "The Weeknd",
            durationMs = 200_000L,
            streamUrl = "https://www.youtube.com/watch?v=audio111111",
            externalTrackId = "audio111111",
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
            playbackMethod = PlaybackMethod.YOUTUBE_IFRAME
        )

        val ranked = TrackMatcher.deduplicateAndRank(
            candidates = listOf(wrongArtist, cover, topic, officialMv, officialAudio),
            targetTitle = "Blinding Lights",
            targetArtist = "The Weeknd",
            targetDurationMs = 200_000L,
            rawQuery = "The Weeknd Blinding Lights"
        )

        assertEquals(listOf("official_audio", "official_mv", "topic"), ranked.take(3).map { it.id })
        assertTrue(ranked.drop(3).map { it.id }.containsAll(listOf("cover", "wrong_artist")))
    }

    @Test
    fun explicitRemixQueryDoesNotPenalizeRequestedRemixAndDeduplicatesCleanly() {
        val orig = OnlineSearchResult(
            id = "orig",
            title = "Save Your Tears",
            artist = "The Weeknd",
            channelName = "The Weeknd - Topic",
            durationMs = 215_000L,
            streamUrl = "https://www.youtube.com/watch?v=orig1111111",
            externalTrackId = "orig1111111",
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
            playbackMethod = PlaybackMethod.YOUTUBE_IFRAME
        )
        val remix = OnlineSearchResult(
            id = "remix",
            title = "Save Your Tears (Remix)",
            artist = "The Weeknd & Ariana Grande",
            channelName = "TheWeekndVEVO",
            durationMs = 191_000L,
            streamUrl = "https://www.youtube.com/watch?v=rmx22222222",
            externalTrackId = "rmx22222222",
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
            playbackMethod = PlaybackMethod.YOUTUBE_IFRAME
        )
        val dupRemix = remix.copy(id = "remix_dup", channelName = "Random Channel")

        val ranked = TrackMatcher.deduplicateAndRank(
            candidates = listOf(orig, remix, dupRemix),
            targetTitle = "Save Your Tears (Remix)",
            targetArtist = "The Weeknd",
            targetDurationMs = 191_000L,
            rawQuery = "The Weeknd Save Your Tears Remix"
        )
        assertEquals(2, ranked.size)
        assertEquals("remix", ranked.first().id)
    }

    @Test
    fun youtubeSoundCloudAndJamendoParsersClassifyPlaybackAndCapabilities() {
        assertEquals("dQw4w9WgXcQ", YouTubeSearchProvider.extractYouTubeVideoId("https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=1"))
        assertEquals("dQw4w9WgXcQ", YouTubeSearchProvider.extractYouTubeVideoId("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(213_000L, YouTubeSearchProvider.parseIsoDurationMs("PT3M33S"))

        val videosJson = """
            {
              "items": [
                {
                  "id": "vidTopic123",
                  "snippet": {
                    "title": "Daft Punk - Instant Crush (Official Audio)",
                    "channelTitle": "Daft Punk - Topic",
                    "thumbnails": { "high": { "url": "https://i.ytimg.com/vi/vidTopic123/hqdefault.jpg" } }
                  },
                  "contentDetails": { "duration": "PT5M37S" },
                  "status": { "embeddable": true }
                },
                {
                  "id": "vidBlocked1",
                  "snippet": {
                    "title": "Blocked Studio Upload",
                    "channelTitle": "SonyVEVO"
                  },
                  "contentDetails": { "duration": "PT4M00S" },
                  "status": { "embeddable": false }
                }
              ]
            }
        """.trimIndent()

        val parsed = YouTubeSearchProvider.parseYouTubeVideosJson(videosJson)
        assertEquals(2, parsed.size)
        assertTrue(parsed[0].isFullLength)
        assertFalse(parsed[0].isFullDownloadable)
        assertEquals(PlaybackMethod.YOUTUBE_IFRAME, parsed[0].playbackMethod)
        assertFalse(parsed[1].isPlayable)
        assertEquals(StreamKind.METADATA_ONLY, parsed[1].streamKind)

        val scJson = """
            [
              {
                "id": 101,
                "title": "Full SoundCloud Mix",
                "access": "playable",
                "duration": 240000,
                "permalink_url": "https://soundcloud.com/artist/full-mix",
                "user": { "username": "ArtistOne" }
              },
              {
                "id": 102,
                "title": "Go+ Preview Track",
                "access": "preview",
                "duration": 195000,
                "permalink_url": "https://soundcloud.com/artist/preview-track",
                "user": { "username": "ArtistOne" }
              }
            ]
        """.trimIndent()
        val scResults = SoundCloudSearchProvider.parseSoundCloudTracksJson(scJson, 10)
        assertEquals(2, scResults.size)
        assertTrue(scResults[0].isFullLength)
        assertTrue(scResults[1].isPreviewOnly)

        val jmJson = """
            {
              "results": [
                {
                  "id": "9991",
                  "name": "Creative Commons Synth",
                  "artist_name": "Indie Creator",
                  "album_name": "Open Horizons",
                  "duration": 185,
                  "audio": "https://usercontent.jamendo.com/?trackid=9991&format=mp32"
                }
              ]
            }
        """.trimIndent()
        val jmResults = JamendoSearchProvider.parseJamendoJson(jmJson, 5)
        assertEquals(1, jmResults.size)
        assertTrue(jmResults.first().isFullDownloadable)
    }
}
