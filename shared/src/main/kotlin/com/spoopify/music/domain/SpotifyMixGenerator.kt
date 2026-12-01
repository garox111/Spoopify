package com.spoopify.music.domain

import com.spoopify.music.domain.model.Track
import kotlin.math.abs

data class SmartMix(
    val id: String,
    val title: String,
    val subtitle: String,
    val badgeLabel: String,
    val tracks: List<Track>,
    val artworkPath: String? = tracks.firstOrNull { !it.artworkPath.isNullOrBlank() }?.artworkPath
)

/**
 * Generates Spotify-style personalized "Made for you" mixes (Daily Mixes, On Repeat,
 * Favorites Mix, Fresh Finds) and infinite-style "Song Radio" queues locally from the
 * user's listening habits and metadata.
 */
object SpotifyMixGenerator {

    fun buildDailyMixes(
        allTracks: List<Track>,
        favoriteTracks: List<Track> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): List<SmartMix> {
        if (allTracks.isEmpty()) return emptyList()
        val playable = allTracks.distinctBy { it.id }
        val mixes = mutableListOf<SmartMix>()
        val daySeed = (nowMs / 86_400_000L).toInt()

        // 1. On Repeat — songs played frequently or recently
        val onRepeatTracks = playable
            .filter { it.playCount > 0 || it.lastPlayed > 0L }
            .sortedWith(
                compareByDescending<Track> { it.playCount }
                    .thenByDescending { it.lastPlayed }
            )
            .take(20)
        if (onRepeatTracks.size >= 3) {
            mixes += SmartMix(
                id = "mix_on_repeat",
                title = "On Repeat",
                subtitle = onRepeatTracks
                    .map { it.artist }
                    .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
                    .distinct()
                    .take(3)
                    .joinToString(", ")
                    .ifBlank { "Your heavy rotation" },
                badgeLabel = "REPEAT",
                tracks = onRepeatTracks
            )
        }

        // 2. Favorites Mix — liked tracks rotated with a daily deterministic seed
        val likedPool = if (favoriteTracks.isNotEmpty()) {
            favoriteTracks.distinctBy { it.id }
        } else {
            playable.filter { it.isFavorite }
        }
        if (likedPool.size >= 2) {
            val rotatedFavorites = deterministicShuffle(likedPool, daySeed + 17).take(25)
            mixes += SmartMix(
                id = "mix_favorites",
                title = "Favorites Mix",
                subtitle = rotatedFavorites
                    .map { it.artist }
                    .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
                    .distinct()
                    .take(3)
                    .joinToString(", ")
                    .ifBlank { "${rotatedFavorites.size} liked songs" },
                badgeLabel = "LIKED",
                tracks = rotatedFavorites
            )
        }

        // 3. Daily Mix 1..3 — anchored on top artists (by playCount + track count), filled with genre/related tracks
        val artistScores = playable
            .filter { it.artist.isNotBlank() && !it.artist.equals("Unknown Artist", ignoreCase = true) }
            .groupBy { normalizeArtist(it.artist) }
            .values
            .sortedWith(
                compareByDescending<List<Track>> { group ->
                    group.sumOf { (it.playCount + 1) * if (it.isFavorite) 3 else 1 }
                }.thenByDescending { it.size }
            )

        var dailyNumber = 1
        val usedPrimaryArtists = mutableSetOf<String>()
        for (artistGroup in artistScores) {
            if (dailyNumber > 3) break
            val anchor = artistGroup.first()
            val primaryKey = normalizeArtist(anchor.artist)
            if (!usedPrimaryArtists.add(primaryKey)) continue

            val anchorGenre = anchor.genre.trim()
            val relatedByGenre = if (anchorGenre.isNotBlank()) {
                playable.filter {
                    normalizeArtist(it.artist) != primaryKey &&
                        it.genre.equals(anchorGenre, ignoreCase = true)
                }
            } else {
                emptyList()
            }

            val seedPool = (artistGroup + deterministicShuffle(relatedByGenre, daySeed + dailyNumber))
                .distinctBy { it.id }

            // If small library, blend remaining non-anchor tracks deterministically so mix stays rich
            val blended = if (seedPool.size < 8 && playable.size > seedPool.size) {
                val remainder = deterministicShuffle(
                    playable.filterNot { candidate -> seedPool.any { it.id == candidate.id } },
                    daySeed + dailyNumber * 31
                ).take(8 - seedPool.size)
                (seedPool + remainder).distinctBy { it.id }
            } else {
                seedPool
            }.take(25)

            if (blended.size >= 2) {
                val featuredArtists = blended
                    .map { it.artist }
                    .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
                    .distinct()
                    .take(3)
                    .joinToString(", ")
                mixes += SmartMix(
                    id = "daily_mix_$dailyNumber",
                    title = "Daily Mix $dailyNumber",
                    subtitle = featuredArtists.ifBlank { anchor.artist },
                    badgeLabel = "MIX $dailyNumber",
                    tracks = blended
                )
                dailyNumber++
            }
        }

        // 4. Fresh Finds — recently added tracks or unplayed gems
        val freshPool = playable
            .sortedWith(
                compareBy<Track> { it.playCount }
                    .thenByDescending { it.dateAdded }
            )
            .take(20)
        if (freshPool.size >= 3 && mixes.none { it.tracks.map { t -> t.id } == freshPool.map { t -> t.id } }) {
            mixes += SmartMix(
                id = "mix_fresh_finds",
                title = "Discover Mix",
                subtitle = "Fresh & underplayed tracks in your library",
                badgeLabel = "DISCOVER",
                tracks = deterministicShuffle(freshPool, daySeed + 99)
            )
        }

        // Fallback single "Spoopify Mix" when a user only has a handful of tracks without metadata
        if (mixes.isEmpty() && playable.isNotEmpty()) {
            val allShuffled = deterministicShuffle(playable, daySeed + 7).take(25)
            mixes += SmartMix(
                id = "daily_mix_1",
                title = "Daily Mix 1",
                subtitle = "${allShuffled.size} tracks picked for today",
                badgeLabel = "MIX 1",
                tracks = allShuffled
            )
        }

        return mixes.take(6)
    }

    /**
     * Builds a "Song Radio" queue with [seed] pinned at index 0 followed by library tracks ranked
     * by similarity (same artist, featured artist overlap, album, genre, title tokens, favorite affinity).
     */
    fun buildSongRadioQueue(
        seed: Track,
        allTracks: List<Track>,
        maxTracks: Int = 30
    ): List<Track> {
        val candidates = allTracks
            .asSequence()
            .filter { it.id != seed.id }
            .distinctBy { it.id }
            .toList()
        if (candidates.isEmpty()) return listOf(seed)

        val seedPrimaryArtist = normalizeArtist(seed.artist)
        val seedArtistTokens = artistTokens(seed.artist)
        val seedGenre = seed.genre.trim().lowercase()
        val seedAlbum = seed.album.trim().lowercase()
        val seedTitleWords = titleWords(seed.title)

        val scored = candidates.sortedWith(
            compareByDescending<Track> { candidate ->
                scoreSimilarity(
                    candidate = candidate,
                    seedPrimaryArtist = seedPrimaryArtist,
                    seedArtistTokens = seedArtistTokens,
                    seedGenre = seedGenre,
                    seedAlbum = seedAlbum,
                    seedTitleWords = seedTitleWords
                )
            }
                .thenByDescending { it.playCount }
                .thenBy { abs((it.id + seed.id).hashCode()) }
        )

        return (listOf(seed) + scored).take(maxTracks.coerceAtLeast(1))
    }

    private fun scoreSimilarity(
        candidate: Track,
        seedPrimaryArtist: String,
        seedArtistTokens: Set<String>,
        seedGenre: String,
        seedAlbum: String,
        seedTitleWords: Set<String>
    ): Int {
        var score = 0
        val candPrimaryArtist = normalizeArtist(candidate.artist)
        if (seedPrimaryArtist.isNotBlank() && candPrimaryArtist == seedPrimaryArtist) {
            score += 120
        } else {
            val overlap = artistTokens(candidate.artist).intersect(seedArtistTokens).size
            score += overlap * 60
        }
        if (seedGenre.isNotBlank() && candidate.genre.trim().equals(seedGenre, ignoreCase = true)) {
            score += 55
        }
        if (seedAlbum.isNotBlank() &&
            !seedAlbum.contains("unknown") &&
            candidate.album.trim().equals(seedAlbum, ignoreCase = true)
        ) {
            score += 35
        }
        val titleOverlap = titleWords(candidate.title).intersect(seedTitleWords).size
        score += titleOverlap * 15
        if (candidate.isFavorite) {
            score += 10
        }
        return score
    }

    private fun normalizeArtist(raw: String): String {
        return raw.lowercase()
            .replace(Regex("""\b(feat\.?|ft\.?|featuring)\b.*"""), "")
            .split(",", "&", ";", " x ", " X ")
            .firstOrNull()
            ?.trim()
            .orEmpty()
    }

    private fun artistTokens(raw: String): Set<String> {
        return raw.lowercase()
            .replace(Regex("""\b(feat\.?|ft\.?|featuring)\b"""), ",")
            .split(",", "&", ";")
            .map { it.trim() }
            .filter { it.length >= 2 && it != "unknown artist" }
            .toSet()
    }

    private fun titleWords(raw: String): Set<String> {
        return raw.lowercase()
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.length >= 4 }
            .toSet()
    }

    private fun deterministicShuffle(tracks: List<Track>, seed: Int): List<Track> {
        if (tracks.size <= 1) return tracks
        return tracks.sortedBy { track ->
            var h = track.id.hashCode() xor seed
            h = (h xor (h ushr 16)) * 0x45d9f3b
            h xor (h ushr 16)
        }
    }
}
