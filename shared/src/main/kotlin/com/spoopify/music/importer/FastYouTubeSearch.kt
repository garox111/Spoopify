package com.spoopify.music.importer

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.importer.providers.YouTubeSearchProvider
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Low-latency, zero-API-key direct HTTP search engine using pooled OkHttp connections
 * (~0.5–1.5s vs 10–25s spawning Python + yt-dlp subprocesses).
 *
 * Uses YouTube InnerTube `/youtubei/v1/search` and YouTube Music Songs endpoints
 * plus public oEmbed for single YouTube URLs, ranking results via [TrackMatcher].
 */
class FastYouTubeSearch(
    private val httpClient: OkHttpClient
) {

    suspend fun searchText(
        query: String,
        limit: Int,
        sourceEngine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY,
        isLowDataMode: Boolean = false
    ): List<OnlineSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()

        val (parsedArtist, parsedTitle) = TrackMatcher.parseArtistAndTitle(clean)
        val targetTitle = if (parsedArtist.isNotBlank()) parsedTitle else clean

        val merged = searchChannelsParallel(
            webQuery = TrackMatcher.buildSpotifyTextOfficialQuery(clean),
            ytmQuery = clean,
            limit = limit,
            isLowDataMode = isLowDataMode,
            sourceEngine = sourceEngine
        )

        val candidates = if (merged.isNotEmpty()) {
            merged
        } else {
            runCatching {
                searchYouTubeWeb(clean, limit, isLowDataMode, sourceEngine)
            }.getOrDefault(emptyList())
        }
        if (candidates.isEmpty()) return@withContext emptyList()

        TrackMatcher.deduplicateAndRank(
            candidates = candidates,
            targetTitle = targetTitle,
            targetArtist = parsedArtist,
            rawQuery = clean
        ).take(limit)
    }

    suspend fun searchForResolvedTrack(
        title: String,
        artist: String,
        limit: Int,
        isLowDataMode: Boolean = false,
        sourceEngine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY,
        preferredThumbnailUrl: String? = null
    ): List<OnlineSearchResult> = withContext(Dispatchers.IO) {
        val cleanArtist = artist.takeIf { !it.equals("Spotify", ignoreCase = true) }.orEmpty()
        val officialQuery = TrackMatcher.buildOfficialAudioQuery(cleanArtist, title).ifBlank { title }
        val fallbackQuery = TrackMatcher.buildSearchQuery(cleanArtist, title).ifBlank { title }

        val merged = searchChannelsParallel(
            webQuery = officialQuery,
            ytmQuery = fallbackQuery,
            limit = limit,
            isLowDataMode = isLowDataMode,
            sourceEngine = sourceEngine
        )

        val candidates = if (merged.isNotEmpty()) {
            merged
        } else if (!fallbackQuery.equals(officialQuery, ignoreCase = true)) {
            runCatching {
                searchYouTubeWeb(fallbackQuery, limit, isLowDataMode, sourceEngine)
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (candidates.isEmpty()) return@withContext emptyList()

        val ranked = TrackMatcher.deduplicateAndRank(
            candidates = candidates,
            targetTitle = title,
            targetArtist = cleanArtist,
            rawQuery = officialQuery
        ).take(limit)

        ranked.mapIndexed { idx, item ->
            item.copy(
                artworkUrl = if (idx == 0) (preferredThumbnailUrl ?: item.artworkUrl) else item.artworkUrl,
                sourceEngine = sourceEngine,
                matchedSourceLabel = if (idx == 0) {
                    "Spotify Match • Official Audio"
                } else {
                    "Spotify • YouTube Audio"
                }
            )
        }
    }

    private suspend fun searchChannelsParallel(
        webQuery: String,
        ytmQuery: String,
        limit: Int,
        isLowDataMode: Boolean,
        sourceEngine: OnlineSearchEngine
    ): List<OnlineSearchResult> = coroutineScope {
        val webDef: Deferred<List<OnlineSearchResult>> = async {
            runCatching {
                searchYouTubeWeb(webQuery, limit, isLowDataMode, sourceEngine)
            }.getOrDefault(emptyList())
        }
        val ytmDef: Deferred<List<OnlineSearchResult>>? = if (!isLowDataMode) {
            async {
                runCatching {
                    searchYouTubeMusicSongs(ytmQuery, limit, isLowDataMode, sourceEngine)
                }.getOrDefault(emptyList())
            }
        } else {
            null
        }
        ytmDef?.await().orEmpty() + webDef.await()
    }

    fun resolveYouTubeUrl(
        rawUrl: String,
        isLowDataMode: Boolean = false,
        sourceEngine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY
    ): OnlineSearchResult? {
        val videoId = YouTubeSearchProvider.extractYouTubeVideoId(rawUrl) ?: return null
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val encoded = URLEncoder.encode(watchUrl, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://www.youtube.com/oembed?url=$encoded&format=json")
            .header("User-Agent", DESKTOP_CHROME_UA)
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                parseYouTubeOEmbedJson(
                    jsonText = resp.body?.string().orEmpty(),
                    videoId = videoId,
                    watchUrl = watchUrl,
                    compactArt = isLowDataMode,
                    sourceEngine = sourceEngine
                )
            }
        }.getOrNull()
    }

    private fun searchYouTubeWeb(
        query: String,
        limit: Int,
        compactArt: Boolean,
        sourceEngine: OnlineSearchEngine
    ): List<OnlineSearchResult> {
        val payload = """
            {"context":{"client":{"clientName":"WEB","clientVersion":"2.20250925.01.00","hl":"en","gl":"US"}},"query":${jsonQuote(query)},"params":"EgIQAfABAQ=="}
        """.trimIndent()
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            .header("Origin", "https://www.youtube.com")
            .header("User-Agent", DESKTOP_CHROME_UA)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            parseYouTubeWebSearchJson(
                jsonText = resp.body?.string().orEmpty(),
                limit = limit,
                compactArt = compactArt,
                sourceEngine = sourceEngine
            )
        }
    }

    private fun searchYouTubeMusicSongs(
        query: String,
        limit: Int,
        compactArt: Boolean,
        sourceEngine: OnlineSearchEngine
    ): List<OnlineSearchResult> {
        val payload = """
            {"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20250922.03.00","hl":"en","gl":"US"}},"query":${jsonQuote(query)},"params":"EgWKAQIIAWoKEAoQAxAEEAkQBQ=="}
        """.trimIndent()
        val req = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
            .header("Origin", "https://music.youtube.com")
            .header("User-Agent", DESKTOP_CHROME_UA)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            parseYouTubeMusicSongsJson(
                jsonText = resp.body?.string().orEmpty(),
                limit = limit,
                compactArt = compactArt,
                sourceEngine = sourceEngine
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun parseYouTubeWebSearchJson(
            jsonText: String,
            limit: Int,
            compactArt: Boolean = false,
            sourceEngine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY
        ): List<OnlineSearchResult> {
            val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return emptyList()
            val sections = root
                .getAsJsonObject("contents")
                ?.getAsJsonObject("twoColumnSearchResultsRenderer")
                ?.getAsJsonObject("primaryContents")
                ?.getAsJsonObject("sectionListRenderer")
                ?.getAsJsonArray("contents")
                ?: return emptyList()

            val out = mutableListOf<OnlineSearchResult>()
            val thumbVariant = if (compactArt) "mqdefault.jpg" else "hqdefault.jpg"

            for (secEl in sections) {
                val items = secEl.asJsonObject
                    .getAsJsonObject("itemSectionRenderer")
                    ?.getAsJsonArray("contents")
                    ?: continue
                for (itemEl in items) {
                    if (out.size >= limit) break
                    val video = itemEl.asJsonObject.getAsJsonObject("videoRenderer") ?: continue
                    val videoId = video.get("videoId")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        ?.takeIf { it.length == 11 } ?: continue

                    val title = extractRunsText(video.getAsJsonObject("title")).trim()
                    if (title.isBlank()) continue

                    val owner = extractRunsText(video.getAsJsonObject("ownerText")).trim()
                        .ifBlank { extractRunsText(video.getAsJsonObject("longBylineText")).trim() }
                        .ifBlank { sourceEngine.displayName }

                    val lengthText = video.getAsJsonObject("lengthText")
                        ?.get("simpleText")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                        ?.trim()
                    // Skip live broadcasts without duration
                    val durationMs = OnlineMusicSearchService.parseArchiveDurationMs(lengthText)
                    val isTopic = owner.endsWith("- Topic", ignoreCase = true)
                    val isVevo = owner.endsWith("VEVO", ignoreCase = true)
                    val url = "https://www.youtube.com/watch?v=$videoId"
                    val artworkUrl = "https://i.ytimg.com/vi/$videoId/$thumbVariant"

                    out.add(
                        OnlineSearchResult(
                            id = "${sourceEngine.name.lowercase()}_${url.hashCode()}",
                            title = title,
                            artist = owner,
                            album = sourceEngine.displayName,
                            durationMs = durationMs,
                            streamUrl = url,
                            artworkUrl = artworkUrl,
                            sourceEngine = sourceEngine,
                            streamKind = StreamKind.FULL_OPEN_STREAM,
                            matchedSourceLabel = if (isTopic) "Spotify • Official Audio" else "${sourceEngine.displayName} • Audio",
                            sourcePageUrl = url,
                            mimeHint = "audio/mpeg",
                            playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                            externalTrackId = videoId,
                            channelName = owner,
                            isOfficialUpload = isTopic || isVevo
                        )
                    )
                }
                if (out.size >= limit) break
            }
            return out
        }

        fun parseYouTubeMusicSongsJson(
            jsonText: String,
            limit: Int,
            compactArt: Boolean = false,
            sourceEngine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY
        ): List<OnlineSearchResult> {
            val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return emptyList()
            val tabs = root
                .getAsJsonObject("contents")
                ?.getAsJsonObject("tabbedSearchResultsRenderer")
                ?.getAsJsonArray("tabs")
                ?: return emptyList()
            val sections = tabs.firstOrNull()?.asJsonObject
                ?.getAsJsonObject("tabRenderer")
                ?.getAsJsonObject("content")
                ?.getAsJsonObject("sectionListRenderer")
                ?.getAsJsonArray("contents")
                ?: return emptyList()

            val out = mutableListOf<OnlineSearchResult>()
            val thumbVariant = if (compactArt) "mqdefault.jpg" else "hqdefault.jpg"

            for (secEl in sections) {
                val shelf = secEl.asJsonObject.getAsJsonObject("musicShelfRenderer") ?: continue
                val items = shelf.getAsJsonArray("contents") ?: continue
                for (itemEl in items) {
                    if (out.size >= limit) break
                    val item = itemEl.asJsonObject.getAsJsonObject("musicResponsiveListItemRenderer") ?: continue
                    val videoId = item.getAsJsonObject("playlistItemData")
                        ?.get("videoId")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                        ?.trim()
                        ?.takeIf { it.length == 11 }
                        ?: continue

                    val cols = item.getAsJsonArray("flexColumns") ?: continue
                    val title = cols.getOrNull(0)
                        ?.asJsonObject
                        ?.getAsJsonObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.getAsJsonObject("text")
                        ?.let(::extractRunsText)
                        ?.trim()
                        .orEmpty()
                    if (title.isBlank()) continue

                    val subtitleRuns = cols.getOrNull(1)
                        ?.asJsonObject
                        ?.getAsJsonObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.getAsJsonObject("text")
                        ?.getAsJsonArray("runs")

                    var artist = ""
                    var durationMs = 0L
                    if (subtitleRuns != null) {
                        val candidateTexts = subtitleRuns.mapNotNull { el ->
                            el.asJsonObject.get("text")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        }
                        for (txt in candidateTexts) {
                            if (txt == "•" || txt == "&" || txt == "," ||
                                txt.equals("Song", ignoreCase = true) ||
                                txt.equals("Video", ignoreCase = true) ||
                                txt.equals("Single", ignoreCase = true)
                            ) continue
                            if (DURATION_REGEX.matches(txt)) {
                                durationMs = OnlineMusicSearchService.parseArchiveDurationMs(txt)
                            } else if (artist.isBlank() && !PLAYS_REGEX.matches(txt)) {
                                artist = txt
                            }
                        }
                    }
                    if (artist.isBlank()) artist = sourceEngine.displayName

                    val ytmThumb = item.getAsJsonObject("thumbnail")
                        ?.getAsJsonObject("musicThumbnailRenderer")
                        ?.getAsJsonObject("thumbnail")
                        ?.getAsJsonArray("thumbnails")
                        ?.lastOrNull()
                        ?.asJsonObject
                        ?.get("url")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                        ?.takeIf { it.startsWith("http", ignoreCase = true) }

                    val url = "https://www.youtube.com/watch?v=$videoId"
                    val artworkUrl = if (compactArt || ytmThumb.isNullOrBlank()) {
                        "https://i.ytimg.com/vi/$videoId/$thumbVariant"
                    } else {
                        ytmThumb
                    }

                    out.add(
                        OnlineSearchResult(
                            id = "${sourceEngine.name.lowercase()}_${url.hashCode()}",
                            title = title,
                            artist = artist,
                            album = sourceEngine.displayName,
                            durationMs = durationMs,
                            streamUrl = url,
                            artworkUrl = artworkUrl,
                            sourceEngine = sourceEngine,
                            streamKind = StreamKind.FULL_OPEN_STREAM,
                            matchedSourceLabel = "Spotify • Official Audio",
                            sourcePageUrl = url,
                            mimeHint = "audio/mpeg",
                            playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                            externalTrackId = videoId,
                            channelName = "$artist - Topic",
                            isOfficialUpload = true
                        )
                    )
                }
                if (out.size >= limit) break
            }
            return out
        }

        fun parseYouTubeOEmbedJson(
            jsonText: String,
            videoId: String,
            watchUrl: String = "https://www.youtube.com/watch?v=$videoId",
            compactArt: Boolean = false,
            sourceEngine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY
        ): OnlineSearchResult? {
            val obj = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return null
            val rawTitle = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            if (rawTitle.isBlank()) return null
            val author = obj.get("author_name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                .ifBlank { sourceEngine.displayName }
            val thumb = obj.get("thumbnail_url")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?: "https://i.ytimg.com/vi/$videoId/${if (compactArt) "mqdefault.jpg" else "hqdefault.jpg"}"
            val isTopic = author.endsWith("- Topic", ignoreCase = true)
            val isVevo = author.endsWith("VEVO", ignoreCase = true)

            return OnlineSearchResult(
                id = "${sourceEngine.name.lowercase()}_${watchUrl.hashCode()}",
                title = rawTitle,
                artist = author,
                album = sourceEngine.displayName,
                durationMs = 0L,
                streamUrl = watchUrl,
                artworkUrl = thumb,
                sourceEngine = sourceEngine,
                streamKind = StreamKind.FULL_OPEN_STREAM,
                matchedSourceLabel = "${sourceEngine.displayName} • Audio",
                sourcePageUrl = watchUrl,
                mimeHint = "audio/mpeg",
                playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                externalTrackId = videoId,
                channelName = author,
                isOfficialUpload = isTopic || isVevo
            )
        }

        private fun extractRunsText(container: com.google.gson.JsonObject?): String {
            val runs = container?.getAsJsonArray("runs") ?: return ""
            return buildString {
                for (el in runs) {
                    val t = el.asJsonObject.get("text")?.takeIf { !it.isJsonNull }?.asString
                    if (t != null) append(t)
                }
            }
        }

        private fun com.google.gson.JsonArray.getOrNull(index: Int): JsonElement? =
            if (index in 0 until size()) get(index) else null

        private fun jsonQuote(value: String): String = buildString(value.length + 4) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }

        private val DURATION_REGEX = Regex("""^\d{1,2}(:\d{2}){1,2}$""")
        private val PLAYS_REGEX = Regex(""".*plays?$""", RegexOption.IGNORE_CASE)
    }
}
