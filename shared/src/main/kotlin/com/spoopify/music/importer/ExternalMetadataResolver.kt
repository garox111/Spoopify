package com.spoopify.music.importer

import com.google.gson.JsonParser
import com.spoopify.music.domain.model.SpotifyLinkMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Policy-compliant external metadata lookup faithfully reproducing
 * Jukebox+'s YtDlpDownloader.resolveSpotifyMetadata(spotifyUrl):
 * Step 1: Query Spotify oEmbed (fast public metadata: title & thumbnail).
 * Step 2: Query Spotify public embed page (/embed/track/<id>) to extract
 *         the exact original artist name and track title when omitted by oEmbed.
 */
class ExternalMetadataResolver(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    fun isSpotifyUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("https://open.spotify.com/") ||
            lower.startsWith("http://open.spotify.com/") ||
            lower.startsWith("open.spotify.com/")
    }

    suspend fun resolveSpotifyOEmbed(spotifyUrl: String): Result<SpotifyLinkMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = spotifyUrl.trim()
            require(isSpotifyUrl(trimmed)) { "Not a valid open.spotify.com link." }
            val clean = if (trimmed.startsWith("http", ignoreCase = true)) trimmed else "https://$trimmed"

            var title: String? = null
            var artist: String? = null
            var thumb: String? = null

            // Step 1: Query Spotify oEmbed (fast, no auth required)
            val encoded = URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
            val oembedReq = Request.Builder()
                .url("https://open.spotify.com/oembed?url=$encoded")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) SpoopifyAndroid/1.0")
                .build()

            runCatching {
                httpClient.newCall(oembedReq).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string().orEmpty()
                        val json = JsonParser.parseString(body).asJsonObject
                        title = json.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        thumb = json.get("thumbnail_url")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    }
                }
            }

            // Step 2: Fetch embed page for exact artist name (matching YtDlpDownloader.resolveSpotifyMetadata)
            val embedUrl = buildSpotifyEmbedUrl(clean)
            val embedReq = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) SpoopifyAndroid/1.0")
                .build()

            runCatching {
                httpClient.newCall(embedReq).execute().use { response ->
                    if (response.isSuccessful) {
                        val html = response.body?.string().orEmpty()
                        val (embedTitle, embedArtist) = parseSpotifyEmbedHtml(html)
                        if (!embedArtist.isNullOrBlank()) {
                            artist = embedArtist
                        }
                        if (title.isNullOrBlank() && !embedTitle.isNullOrBlank()) {
                            title = embedTitle
                        }
                    }
                }
            }

            val resolvedTitle = title?.takeIf { it.isNotBlank() }
                ?: error("No public metadata returned for this Spotify link.")
            val resolvedArtist = artist?.takeIf { it.isNotBlank() } ?: "Spotify"

            val type = when {
                clean.contains("/track/") -> "Track"
                clean.contains("/album/") -> "Album"
                clean.contains("/playlist/") -> "Playlist"
                clean.contains("/artist/") -> "Artist"
                else -> "Link"
            }

            SpotifyLinkMetadata(
                url = clean,
                title = resolvedTitle,
                artist = resolvedArtist,
                thumbnailUrl = thumb,
                contentType = type
            )
        }
    }

    companion object {
        fun buildSpotifyEmbedUrl(spotifyUrl: String): String {
            if (spotifyUrl.contains("open.spotify.com/track/")) {
                var trackId = spotifyUrl.substring(spotifyUrl.indexOf("/track/") + 7)
                if (trackId.contains("?")) trackId = trackId.substring(0, trackId.indexOf("?"))
                if (trackId.contains("/")) trackId = trackId.substring(0, trackId.indexOf("/"))
                if (trackId.isNotBlank()) {
                    return "https://open.spotify.com/embed/track/$trackId"
                }
            }
            return spotifyUrl
        }

        /**
         * Mirrors YtDlpDownloader.java lines 112-130 parsing `"artists":[{"name":"..."}]`
         * and `"entity":{"type":"track","name":"..."}` from Spotify's embed HTML payload.
         */
        fun parseSpotifyEmbedHtml(html: String): Pair<String?, String?> {
            var artist: String? = null
            var title: String? = null

            val artistMarker = "\"artists\":[{\"name\":\""
            val artistIdx = html.indexOf(artistMarker)
            if (artistIdx != -1) {
                val start = artistIdx + artistMarker.length
                val end = findUnescapedQuote(html, start)
                if (end != -1) {
                    artist = decodeJsonEscapes(html.substring(start, end)).trim()
                }
            }

            val titleMarker = "\"entity\":{\"type\":\"track\",\"name\":\""
            val titleIdx = html.indexOf(titleMarker)
            if (titleIdx != -1) {
                val start = titleIdx + titleMarker.length
                val end = findUnescapedQuote(html, start)
                if (end != -1) {
                    title = decodeJsonEscapes(html.substring(start, end)).trim()
                }
            }

            return title to artist
        }

        private fun findUnescapedQuote(text: String, start: Int): Int {
            var i = start
            while (i < text.length) {
                val c = text[i]
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') return i
                i++
            }
            return -1
        }

        private fun decodeJsonEscapes(raw: String): String {
            return raw
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\u0026", "&")
                .replace("\\u0027", "'")
        }
    }
}
