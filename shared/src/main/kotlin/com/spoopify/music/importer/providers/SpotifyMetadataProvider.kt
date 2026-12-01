package com.spoopify.music.importer.providers

import java.util.Base64
import com.google.gson.JsonParser
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.importer.ExternalMetadataResolver
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class ResolvedCatalogTrack(
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val previewResult: OnlineSearchResult? = null
)

/**
 * Policy-compliant metadata resolver powering Jukebox+'s Spotify mode:
 * - Official Spotify Web API (when Client ID & Secret are provided)
 * - Spotify oEmbed (for open.spotify.com URLs without credentials)
 * - Official public iTunes Search & MusicBrainz Recording Search for text query metadata
 * Note: Spotify never provides full-song streaming URLs over REST APIs; resolved artist/title
 * drives the "<artist> - <title> Official Audio" search across permitted playback providers.
 */
class SpotifyMetadataProvider(
    private val httpClient: OkHttpClient,
    private val externalMetadataResolver: ExternalMetadataResolver
) {
    private val tokenMutex = Mutex()
    private var cachedToken: String? = null
    private var tokenExpiresAtMs: Long = 0L
    private var cachedCredKey: String? = null

    suspend fun resolveBestMetadata(
        query: String,
        credentials: ProviderCredentials
    ): ResolvedCatalogTrack? = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext null

        if (externalMetadataResolver.isSpotifyUrl(clean)) {
            return@withContext resolveSpotifyUrlMetadata(clean, credentials)
        }

        // 1. Official Spotify Web API if user configured Client ID & Secret
        if (credentials.spotifyClientId.isNotBlank() && credentials.spotifyClientSecret.isNotBlank()) {
            val fromSpotify = runCatching {
                searchSpotifyApiTrack(clean, credentials)
            }.getOrNull()
            if (fromSpotify != null) return@withContext fromSpotify
        }

        // 2. Fallback: public iTunes + MusicBrainz catalog metadata (exact artist/title/duration/art)
        coroutineScope {
            val itunesDef = async { runCatching { searchItunesCatalog(clean, 6) }.getOrDefault(emptyList()) }
            val mbDef = async { runCatching { searchMusicBrainzRecording(clean) }.getOrNull() }
            val itunesList = itunesDef.await()
            val bestItunes = selectBestCatalogEntry(clean, itunesList)
            val mbBest = mbDef.await()

            when {
                bestItunes != null -> ResolvedCatalogTrack(
                    title = bestItunes.title,
                    artist = bestItunes.artist,
                    album = bestItunes.album,
                    durationMs = bestItunes.durationMs,
                    artworkUrl = bestItunes.artworkUrl,
                    previewResult = bestItunes
                )
                mbBest != null -> mbBest
                else -> {
                    val (parsedArtist, parsedTitle) = TrackMatcher.parseArtistAndTitle(clean)
                    if (parsedArtist.isNotBlank()) {
                        ResolvedCatalogTrack(title = parsedTitle, artist = parsedArtist)
                    } else {
                        null
                    }
                }
            }
        }
    }

    suspend fun getCatalogFallbacks(query: String, limit: Int): List<OnlineSearchResult> = withContext(Dispatchers.IO) {
        runCatching { searchItunesCatalog(query, limit) }.getOrDefault(emptyList())
    }

    suspend fun resolveSpotifyUrlMetadata(
        spotifyUrl: String,
        credentials: ProviderCredentials
    ): ResolvedCatalogTrack? {
        val trackId = extractSpotifyTrackId(spotifyUrl)
        if (trackId != null && credentials.spotifyClientId.isNotBlank() && credentials.spotifyClientSecret.isNotBlank()) {
            val official = runCatching { fetchSpotifyTrackById(trackId, credentials) }.getOrNull()
            if (official != null) return official
        }

        // Exact Jukebox+ two-step Spotify metadata resolution (oEmbed + /embed/track/<id>)
        val meta = externalMetadataResolver.resolveSpotifyOEmbed(spotifyUrl).getOrNull() ?: return null
        return ResolvedCatalogTrack(
            title = meta.title,
            artist = meta.artist,
            album = "Spotify",
            durationMs = 0L,
            artworkUrl = meta.thumbnailUrl,
            previewResult = null
        )
    }

    private suspend fun getSpotifyAccessToken(credentials: ProviderCredentials): String? = tokenMutex.withLock {
        val credKey = "${credentials.spotifyClientId}:${credentials.spotifyClientSecret}"
        val now = System.currentTimeMillis()
        if (cachedCredKey == credKey && !cachedToken.isNullOrBlank() && now < tokenExpiresAtMs - 30_000L) {
            return@withLock cachedToken
        }
        val basic = Base64.getEncoder().encodeToString(credKey.toByteArray(StandardCharsets.UTF_8))
        val body = FormBody.Builder().add("grant_type", "client_credentials").build()
        val req = Request.Builder()
            .url("https://accounts.spotify.com/api/token")
            .header("Authorization", "Basic $basic")
            .post(body)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withLock null
            val json = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            val token = json.get("access_token")?.takeIf { !it.isJsonNull }?.asString ?: return@withLock null
            val expSec = json.get("expires_in")?.takeIf { !it.isJsonNull }?.asLong ?: 3600L
            cachedCredKey = credKey
            cachedToken = token
            tokenExpiresAtMs = now + (expSec * 1000L)
            token
        }
    }

    private suspend fun searchSpotifyApiTrack(query: String, credentials: ProviderCredentials): ResolvedCatalogTrack? {
        val token = getSpotifyAccessToken(credentials) ?: return null
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/search?q=$encoded&type=track&limit=3")
            .header("Authorization", "Bearer $token")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            val items = root.getAsJsonObject("tracks")?.getAsJsonArray("items") ?: return null
            val first = items.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            return parseSpotifyTrackObject(first)
        }
    }

    private suspend fun fetchSpotifyTrackById(trackId: String, credentials: ProviderCredentials): ResolvedCatalogTrack? {
        val token = getSpotifyAccessToken(credentials) ?: return null
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/tracks/$trackId")
            .header("Authorization", "Bearer $token")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val obj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            return parseSpotifyTrackObject(obj)
        }
    }

    private fun parseSpotifyTrackObject(obj: com.google.gson.JsonObject): ResolvedCatalogTrack? {
        val name = obj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim() ?: return null
        val artistsArr = obj.getAsJsonArray("artists")
        val artist = artistsArr?.firstOrNull()?.asJsonObject?.get("name")?.asString?.trim().orEmpty()
        val albumObj = obj.getAsJsonObject("album")
        val album = albumObj?.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        val art = albumObj?.getAsJsonArray("images")?.firstOrNull()?.asJsonObject?.get("url")?.asString
        val durationMs = obj.get("duration_ms")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
        return ResolvedCatalogTrack(
            title = name,
            artist = artist,
            album = album,
            durationMs = durationMs,
            artworkUrl = art
        )
    }

    private fun searchItunesCatalog(query: String, limit: Int): List<OnlineSearchResult> {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val url = "https://itunes.apple.com/search?term=$encoded&media=music&entity=song&limit=$limit"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "SpoopifyAndroid/1.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            return OnlineMusicSearchService.parseItunesSearchJson(resp.body?.string().orEmpty(), limit)
        }
    }

    private fun searchMusicBrainzRecording(query: String): ResolvedCatalogTrack? {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://musicbrainz.org/ws/2/recording/?query=$encoded&limit=3&fmt=json")
            .header("User-Agent", "SpoopifyAndroid/1.0 (https://spoopify.app)")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            val recordings = root.getAsJsonArray("recordings") ?: return null
            val first = recordings.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val title = first.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim() ?: return null
            val credit = first.getAsJsonArray("artist-credit")?.firstOrNull()?.asJsonObject
            val artist = credit?.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val lengthMs = first.get("length")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
            val album = first.getAsJsonArray("releases")?.firstOrNull()?.asJsonObject?.get("title")?.asString.orEmpty()
            return ResolvedCatalogTrack(
                title = title,
                artist = artist,
                album = album,
                durationMs = lengthMs
            )
        }
    }

    private fun selectBestCatalogEntry(query: String, entries: List<OnlineSearchResult>): OnlineSearchResult? {
        if (entries.isEmpty()) return null
        val qNorm = TrackMatcher.normalizeText(query)
        return entries.maxByOrNull { cand ->
            val tScore = if (TrackMatcher.normalizeText(cand.title) == qNorm) 0.5 else 0.0
            TrackMatcher.scoreCandidate(
                targetTitle = query,
                targetArtist = "",
                targetAlbum = "",
                targetDurationMs = 0L,
                rawQuery = query,
                candidate = cand
            ) + tScore
        }
    }

    private fun extractSpotifyTrackId(url: String): String? {
        val idx = url.indexOf("/track/")
        if (idx == -1) return null
        return url.substring(idx + 7).substringBefore('?').substringBefore('/').takeIf { it.isNotBlank() }
    }
}
