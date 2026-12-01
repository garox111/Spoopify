package com.spoopify.music.lyrics

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Key-less lyrics provider backed by LRCLIB (`https://lrclib.net`).
 * Fetches synchronized LRC lyrics and plain-text fallbacks using exact lookup first
 * followed by fuzzy multi-candidate search and [LyricsMatcher] accuracy scoring.
 */
class LrclibLyricsProvider(
    httpClient: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL
) : LyricsProvider {

    override val name: String = "LRCLIB"
    override val isRemote: Boolean = true

    private val client: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(query: LyricsQuery): ProviderOutcome = withContext(Dispatchers.IO) {
        if (query.cleanTitle.isBlank()) {
            return@withContext ProviderOutcome.NotFound
        }

        var instrumentalMatch: LyricsMatcher.MatchDecision.InstrumentalOnly? = null

        // 1. Try exact lookup when both title & clean artist are known
        if (query.cleanArtist.isNotBlank()) {
            val getUrl = "$baseUrl/api/get".toHttpUrlOrNull()?.newBuilder()?.apply {
                addQueryParameter("track_name", query.cleanTitle)
                addQueryParameter("artist_name", query.cleanArtist)
                if (query.cleanAlbum.isNotBlank()) {
                    addQueryParameter("album_name", query.cleanAlbum)
                }
                if (query.durationSec > 0) {
                    addQueryParameter("duration", query.durationSec.toString())
                }
            }?.build()

            if (getUrl != null) {
                when (val exactResp = executeGetJson(getUrl.toString())) {
                    is HttpJsonResult.Success -> {
                        val cand = parseCandidateObject(exactResp.element)
                        if (cand != null) {
                            when (val decision = LyricsMatcher.selectBestMatch(query, listOf(cand))) {
                                is LyricsMatcher.MatchDecision.Matched -> {
                                    return@withContext ProviderOutcome.Found(buildDocument(query, decision.winner))
                                }
                                is LyricsMatcher.MatchDecision.InstrumentalOnly -> {
                                    instrumentalMatch = decision
                                }
                                LyricsMatcher.MatchDecision.NoMatch -> Unit
                            }
                        }
                    }
                    is HttpJsonResult.NotFound -> Unit
                    is HttpJsonResult.Error -> {
                        return@withContext ProviderOutcome.NetworkError(
                            isOffline = exactResp.isOffline,
                            userMessage = exactResp.userMessage
                        )
                    }
                }
            }
        }

        // 2. Fallback to structured search (tolerates slight YouTube duration differences / extra album noise)
        val structuredCandidates = searchCandidates(
            trackName = query.cleanTitle,
            artistName = query.cleanArtist.takeIf { it.isNotBlank() },
            generalQuery = null
        )
        when (structuredCandidates) {
            is SearchResult.Candidates -> {
                when (val decision = LyricsMatcher.selectBestMatch(query, structuredCandidates.items)) {
                    is LyricsMatcher.MatchDecision.Matched -> {
                        return@withContext ProviderOutcome.Found(buildDocument(query, decision.winner))
                    }
                    is LyricsMatcher.MatchDecision.InstrumentalOnly -> {
                        instrumentalMatch = decision
                    }
                    LyricsMatcher.MatchDecision.NoMatch -> Unit
                }
            }
            is SearchResult.Error -> {
                return@withContext ProviderOutcome.NetworkError(
                    isOffline = structuredCandidates.isOffline,
                    userMessage = structuredCandidates.userMessage
                )
            }
        }

        // 3. Fallback general query (useful when punctuation, collaborations, or spacing differ)
        val combinedQ = if (query.cleanArtist.isNotBlank()) {
            "${query.cleanArtist} ${query.cleanTitle}"
        } else {
            query.cleanTitle
        }
        when (val fuzzyCandidates = searchCandidates(trackName = null, artistName = null, generalQuery = combinedQ)) {
            is SearchResult.Candidates -> {
                when (val decision = LyricsMatcher.selectBestMatch(query, fuzzyCandidates.items)) {
                    is LyricsMatcher.MatchDecision.Matched -> {
                        return@withContext ProviderOutcome.Found(buildDocument(query, decision.winner))
                    }
                    is LyricsMatcher.MatchDecision.InstrumentalOnly -> {
                        instrumentalMatch = decision
                    }
                    LyricsMatcher.MatchDecision.NoMatch -> Unit
                }
            }
            is SearchResult.Error -> {
                if (instrumentalMatch == null) {
                    return@withContext ProviderOutcome.NetworkError(
                        isOffline = fuzzyCandidates.isOffline,
                        userMessage = fuzzyCandidates.userMessage
                    )
                }
            }
        }

        val inst = instrumentalMatch
        if (inst != null) {
            return@withContext ProviderOutcome.Instrumental(
                trackTitle = inst.candidate.trackName.ifBlank { query.cleanTitle },
                trackArtist = inst.candidate.artistName.ifBlank { query.cleanArtist },
                providerName = name
            )
        }

        ProviderOutcome.NotFound
    }

    private sealed interface SearchResult {
        data class Candidates(val items: List<LyricsCandidate>) : SearchResult
        data class Error(val isOffline: Boolean, val userMessage: String) : SearchResult
    }

    private suspend fun searchCandidates(
        trackName: String?,
        artistName: String?,
        generalQuery: String?
    ): SearchResult {
        val url = "$baseUrl/api/search".toHttpUrlOrNull()?.newBuilder()?.apply {
            if (!trackName.isNullOrBlank()) addQueryParameter("track_name", trackName)
            if (!artistName.isNullOrBlank()) addQueryParameter("artist_name", artistName)
            if (!generalQuery.isNullOrBlank()) addQueryParameter("q", generalQuery)
        }?.build() ?: return SearchResult.Candidates(emptyList())

        return when (val resp = executeGetJson(url.toString())) {
            is HttpJsonResult.Success -> {
                val array = if (resp.element.isJsonArray) resp.element.asJsonArray else null
                val candidates = array?.mapNotNull { parseCandidateObject(it) } ?: emptyList()
                SearchResult.Candidates(candidates)
            }
            is HttpJsonResult.NotFound -> SearchResult.Candidates(emptyList())
            is HttpJsonResult.Error -> SearchResult.Error(resp.isOffline, resp.userMessage)
        }
    }

    private sealed interface HttpJsonResult {
        data class Success(val element: JsonElement) : HttpJsonResult
        data object NotFound : HttpJsonResult
        data class Error(val isOffline: Boolean, val userMessage: String) : HttpJsonResult
    }

    private suspend fun executeGetJson(url: String): HttpJsonResult {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val call = client.newCall(request)
        return try {
            val response = call.awaitResponse()
            response.use { resp ->
                val code = resp.code
                if (code == 404) {
                    return HttpJsonResult.NotFound
                }
                if (code == 429) {
                    return HttpJsonResult.Error(false, "Lyrics service is busy. Try again in a moment.")
                }
                if (!resp.isSuccessful) {
                    return HttpJsonResult.Error(false, "Couldn't reach lyrics service right now.")
                }
                val rawBody = resp.body?.string().orEmpty()
                if (rawBody.isBlank()) {
                    return HttpJsonResult.NotFound
                }
                val parsed = runCatching { JsonParser.parseString(rawBody) }.getOrNull()
                    ?: return HttpJsonResult.Error(false, "Received invalid lyrics data.")
                HttpJsonResult.Success(parsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            HttpJsonResult.Error(false, "Lyrics request timed out.")
        } catch (_: UnknownHostException) {
            HttpJsonResult.Error(true, "You appear to be offline.")
        } catch (_: IOException) {
            HttpJsonResult.Error(false, "Network error while loading lyrics.")
        }
    }

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                cont.resume(response)
            }

            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) {
                    cont.resumeWithException(e)
                }
            }
        })
    }

    private fun parseCandidateObject(element: JsonElement?): LyricsCandidate? {
        if (element == null || !element.isJsonObject) return null
        val obj: JsonObject = element.asJsonObject
        val trackName = (obj.str("trackName") ?: obj.str("name")).orEmpty().trim()
        if (trackName.isBlank()) return null
        val artistName = obj.str("artistName").orEmpty().trim()
        val albumName = obj.str("albumName").orEmpty().trim()
        val durationSec = obj.get("duration")?.takeIf { !it.isJsonNull }?.asDouble?.toInt() ?: 0
        val instrumental = obj.get("instrumental")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
        val synced = obj.str("syncedLyrics")?.takeIf { it.isNotBlank() }
        val plain = obj.str("plainLyrics")?.takeIf { it.isNotBlank() }

        return LyricsCandidate(
            providerName = name,
            trackName = trackName,
            artistName = artistName,
            albumName = albumName,
            durationSec = durationSec.coerceAtLeast(0),
            instrumental = instrumental,
            syncedLyrics = synced,
            plainLyrics = plain
        )
    }

    private fun buildDocument(query: LyricsQuery, winner: LyricsMatcher.ScoredCandidate): LyricsDocument {
        val hasSynced = winner.parsedLrc.isValid
        val plain = if (winner.plainLines.isNotEmpty()) {
            winner.plainLines
        } else {
            winner.parsedLrc.lines.map { it.text }
        }
        return LyricsDocument(
            cacheKey = query.cacheKeyIdentity,
            trackTitle = winner.candidate.trackName.ifBlank { query.cleanTitle },
            trackArtist = winner.candidate.artistName.ifBlank { query.cleanArtist },
            albumName = winner.candidate.albumName.ifBlank { query.cleanAlbum },
            durationSec = winner.candidate.durationSec.takeIf { it > 0 } ?: query.durationSec,
            mode = if (hasSynced) LyricsMode.SYNCED else LyricsMode.PLAIN,
            syncedLines = winner.parsedLrc.lines,
            plainLines = plain,
            sourceProvider = name,
            isInstrumental = false,
            lrcOffsetMs = winner.parsedLrc.lrcOffsetMs
        )
    }

    private fun JsonObject.str(member: String): String? {
        val el = get(member) ?: return null
        return if (el.isJsonNull) null else runCatching { el.asString }.getOrNull()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://lrclib.net"
        private const val USER_AGENT = "SpoopifyMusic/1.0 (https://spoopify.pages.dev)"
    }
}
