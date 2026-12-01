package com.spoopify.music.lyrics

import com.spoopify.music.importer.TrackMatcher
import java.util.Locale
import kotlin.math.abs

data class CleanedTrackMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val variants: Set<String>
)

data class LyricsCandidate(
    val providerName: String,
    val trackName: String,
    val artistName: String,
    val albumName: String,
    val durationSec: Int,
    val instrumental: Boolean,
    val syncedLyrics: String?,
    val plainLyrics: String?
)

/**
 * Cleans noisy song metadata and scores lyrics candidates against song title, artist,
 * album, duration, and version variants (rejecting wrong remixes/live/sped-up/instrumental matches).
 */
object LyricsMatcher {

    private val PLACEHOLDER_ARTISTS = setOf(
        "",
        "unknown",
        "unknown artist",
        "online audio",
        "spotify",
        "youtube",
        "soundcloud",
        "direct audio",
        "direct audio url",
        "imported track",
        "imported",
        "library",
        "various artists"
    )

    private val PLACEHOLDER_ALBUMS = setOf(
        "",
        "unknown",
        "unknown album",
        "online",
        "online audio",
        "library",
        "downloads",
        "music",
        "spotify",
        "youtube",
        "soundcloud",
        "jamendo",
        "archive.org",
        "audius"
    )

    private val VIDEO_NOISE_PARENS = Regex(
        """\s*[\(\[]\s*(official\s*(music\s*)?(audio|video|visualizer|lyric\s*video)|lyrics?|hd|hq|4k|8k|remaster(ed)?(\s*\d{4})?|explicit|clean(\s*version)?|album\s*version|radio\s*edit|audio\s*only|topic)\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_VIDEO_NOISE = Regex(
        """\s*[-–—|]?\s*\b(official\s*(music\s*)?(audio|video|visualizer|lyric\s*video)|audio\s*only|hd|hq|4k)\b\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_REGEX = Regex(
        """\s*[\(\[]?\s*(feat\.?|ft\.?|featuring|with)\s+[^\)\]]*[\)\]]?""",
        RegexOption.IGNORE_CASE
    )
    private val ARTIST_NOISE_SUFFIX = Regex("""(\s*-\s*Topic$|VEVO$)""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE = Regex("""\s+""")

    private val VARIANT_RULES: List<Pair<String, Regex>> = listOf(
        "karaoke" to Regex("""\b(karaoke|sing[\s-]?along)\b""", RegexOption.IGNORE_CASE),
        "instrumental" to Regex("""\b(instrumental|backing\s*track|beats?\s*only)\b""", RegexOption.IGNORE_CASE),
        "sped_up" to Regex("""\b(sped\s*up|speed\s*up|nightcore)\b""", RegexOption.IGNORE_CASE),
        "slowed" to Regex("""\b(slowed(\s*\+?\s*reverb)?|reverb\s*version|chopped\s*and\s*screwed|8d\s*audio)\b""", RegexOption.IGNORE_CASE),
        "cover" to Regex("""\b(cover|tribute|in\s+the\s+style\s+of|performed\s+by)\b""", RegexOption.IGNORE_CASE),
        "remix" to Regex("""\b(remix|bootleg|mashup|vip\s*mix|club\s*mix|dj\s+mix)\b""", RegexOption.IGNORE_CASE),
        "live" to Regex("""\b(live(\s+at|\s+from|\s+in|\s+on|\s+version|\s+session)?|concert|unplugged)\b""", RegexOption.IGNORE_CASE),
        "acoustic" to Regex("""\b(acoustic(\s+version)?|piano\s*version|stripped)\b""", RegexOption.IGNORE_CASE)
    )

    private val STRICT_REJECT_VARIANTS = setOf("karaoke", "instrumental", "sped_up", "slowed", "cover", "remix", "live", "acoustic")

    fun cleanTrackMetadata(rawTitle: String, rawArtist: String, rawAlbum: String = ""): CleanedTrackMetadata {
        val variants = extractVariantTags("$rawTitle $rawArtist $rawAlbum")

        var workingArtist = rawArtist.replace(ARTIST_NOISE_SUFFIX, "").trim()
        if (workingArtist.lowercase(Locale.US) in PLACEHOLDER_ARTISTS) {
            workingArtist = ""
        }

        var workingTitle = rawTitle.trim()
            .replace(VIDEO_NOISE_PARENS, " ")
            .replace(TRAILING_VIDEO_NOISE, " ")
            .replace(MULTI_SPACE, " ")
            .trim()

        if (workingArtist.isBlank() || workingTitle.contains(" - ") || workingTitle.contains(" – ")) {
            val (parsedArtist, parsedTitle) = TrackMatcher.parseArtistAndTitle(workingTitle, workingArtist)
            val normParsedArtist = normalizeStrict(parsedArtist)
            val normCurArtist = normalizeStrict(workingArtist)
            val compactParsed = normParsedArtist.replace(" ", "")
            val compactCur = normCurArtist.replace(" ", "")
            if (workingArtist.isBlank() && parsedArtist.isNotBlank() && parsedArtist.lowercase(Locale.US) !in PLACEHOLDER_ARTISTS) {
                workingArtist = parsedArtist.trim()
                workingTitle = parsedTitle.trim()
            } else if (normCurArtist.isNotBlank() &&
                (normParsedArtist == normCurArtist || (compactParsed.isNotBlank() && compactParsed == compactCur)) &&
                parsedTitle.isNotBlank()
            ) {
                if (parsedArtist.contains(' ') && !workingArtist.contains(' ')) {
                    workingArtist = parsedArtist.trim()
                }
                workingTitle = parsedTitle.trim()
            }
        }

        val cleanTitle = stripTitleForQuery(workingTitle, preserveVariants = variants.isNotEmpty())
        val cleanArtist = workingArtist
            .replace(FEAT_REGEX, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .takeIf { it.lowercase(Locale.US) !in PLACEHOLDER_ARTISTS }
            .orEmpty()

        val cleanAlbum = rawAlbum.trim()
            .replace(VIDEO_NOISE_PARENS, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .takeIf { it.lowercase(Locale.US) !in PLACEHOLDER_ALBUMS }
            .orEmpty()

        return CleanedTrackMetadata(
            title = cleanTitle.ifBlank { rawTitle.trim() },
            artist = cleanArtist,
            album = cleanAlbum,
            variants = variants
        )
    }

    private fun stripTitleForQuery(title: String, preserveVariants: Boolean): String {
        var result = title
            .replace(VIDEO_NOISE_PARENS, " ")
            .replace(TRAILING_VIDEO_NOISE, " ")
            .replace(FEAT_REGEX, " ")
        if (!preserveVariants) {
            result = result.replace(Regex("""\s*\(\s*\)"""), " ")
        }
        return result.replace(MULTI_SPACE, " ").trim()
    }

    fun extractVariantTags(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        return VARIANT_RULES.mapNotNull { (tag, regex) ->
            if (regex.containsMatchIn(text)) tag else null
        }.toSet()
    }

    fun normalizeStrict(input: String): String {
        return input
            .replace(VIDEO_NOISE_PARENS, " ")
            .replace(TRAILING_VIDEO_NOISE, " ")
            .replace(FEAT_REGEX, " ")
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .lowercase(Locale.US)
    }

    fun tokenize(input: String): Set<String> {
        val norm = normalizeStrict(input)
        if (norm.isBlank()) return emptySet()
        return norm.split(' ').filter { it.isNotBlank() }.toSet()
    }

    data class ScoredCandidate(
        val candidate: LyricsCandidate,
        val parsedLrc: LrcParser.ParsedLrc,
        val plainLines: List<String>,
        val score: Double
    )

    sealed interface MatchDecision {
        data class Matched(val winner: ScoredCandidate) : MatchDecision
        data class InstrumentalOnly(val candidate: LyricsCandidate) : MatchDecision
        data object NoMatch : MatchDecision
    }

    fun selectBestMatch(query: LyricsQuery, candidates: List<LyricsCandidate>): MatchDecision {
        if (candidates.isEmpty()) return MatchDecision.NoMatch

        var bestLyrical: ScoredCandidate? = null
        var bestInstrumental: Pair<LyricsCandidate, Double>? = null

        for (cand in candidates) {
            val evaluated = evaluateCandidate(query, cand) ?: continue
            if (evaluated is EvaluatedCandidate.Instrumental) {
                if (bestInstrumental == null || evaluated.score > bestInstrumental.second) {
                    bestInstrumental = cand to evaluated.score
                }
            } else if (evaluated is EvaluatedCandidate.Lyrical) {
                if (bestLyrical == null || evaluated.scored.score > bestLyrical.score) {
                    bestLyrical = evaluated.scored
                }
            }
        }

        if (bestLyrical != null && bestLyrical.score >= MIN_ACCEPTABLE_SCORE) {
            return MatchDecision.Matched(bestLyrical)
        }
        if (bestInstrumental != null && bestInstrumental.second >= MIN_ACCEPTABLE_SCORE) {
            return MatchDecision.InstrumentalOnly(bestInstrumental.first)
        }
        return MatchDecision.NoMatch
    }

    private sealed interface EvaluatedCandidate {
        data class Lyrical(val scored: ScoredCandidate) : EvaluatedCandidate
        data class Instrumental(val score: Double) : EvaluatedCandidate
    }

    private fun evaluateCandidate(query: LyricsQuery, cand: LyricsCandidate): EvaluatedCandidate? {
        val parsedLrc = LrcParser.parseLrc(cand.syncedLyrics)
        val plainLines = LrcParser.parsePlainTextLines(cand.plainLyrics)
        val hasSynced = parsedLrc.lines.size >= 2
        val hasPlain = plainLines.any { it.isNotBlank() }

        if (!hasSynced && !hasPlain && !cand.instrumental) {
            return null
        }

        // 1. Variant safety check (never match remix/live/sped-up/instrumental to standard studio song)
        val candVariants = extractVariantTags("${cand.trackName} ${cand.albumName}")
        val mismatchedStrict = (candVariants - query.requestedVariants).intersect(STRICT_REJECT_VARIANTS)
        if (mismatchedStrict.isNotEmpty()) {
            return null
        }
        if (cand.instrumental && "instrumental" !in query.requestedVariants && !hasSynced && !hasPlain) {
            // Pure instrumental record is still candidate-evaluated on title/artist/duration below
        } else if (cand.instrumental && "instrumental" !in query.requestedVariants && hasPlain) {
            return null
        }

        // 2. Title similarity
        val normQueryTitle = normalizeStrict(query.cleanTitle)
        val normCandTitle = normalizeStrict(cand.trackName)
        if (normQueryTitle.isBlank() || normCandTitle.isBlank()) return null

        val qTitleTokens = tokenize(query.cleanTitle)
        val cTitleTokens = tokenize(cand.trackName)
        val titleSim = tokenJaccard(qTitleTokens, cTitleTokens)

        var titleScore = when {
            normQueryTitle == normCandTitle -> 55.0
            titleSim >= 0.85 -> 45.0 * titleSim
            titleSim >= 0.55 -> 36.0 * titleSim
            (normCandTitle.contains(normQueryTitle) || normQueryTitle.contains(normCandTitle)) &&
                abs(qTitleTokens.size - cTitleTokens.size) <= 2 -> 30.0
            else -> return null
        }

        // 3. Strict artist verification when query artist is known
        var artistScore = 0.0
        if (query.cleanArtist.isNotBlank()) {
            val normQueryArtist = normalizeStrict(query.cleanArtist)
            val normCandArtist = normalizeStrict(cand.artistName)
            val qArtTokens = tokenize(query.cleanArtist)
            val cArtTokens = tokenize(cand.artistName)
            val artistSim = tokenJaccard(qArtTokens, cArtTokens)
            val containsArtist = normQueryArtist.isNotBlank() && normCandArtist.isNotBlank() &&
                (normCandArtist.contains(normQueryArtist) || normQueryArtist.contains(normCandArtist))
            artistScore = when {
                normQueryArtist == normCandArtist -> 40.0
                artistSim >= 0.7 || containsArtist -> 32.0
                artistSim >= 0.4 -> 18.0
                else -> return null // Different artist with same title -> hard reject
            }
        } else {
            // Artist missing from local file: require very high title + duration accuracy
            if (normQueryTitle != normCandTitle && titleSim < 0.85) return null
        }

        // 4. Duration proximity guard (synced lyrics drift noticeably if wrong edit/version)
        var durationScore = 0.0
        if (query.durationSec > 0 && cand.durationSec > 0) {
            val diff = abs(query.durationSec - cand.durationSec)
            durationScore = when {
                diff <= 2 -> 25.0
                diff <= 5 -> 20.0
                diff <= 10 -> 10.0
                diff <= 18 -> 0.0
                diff <= 30 -> -15.0
                else -> return null
            }
        }

        // 5. Album & matching variant bonuses
        var bonusScore = 0.0
        if (query.cleanAlbum.isNotBlank() && cand.albumName.isNotBlank()) {
            val normQAlb = normalizeStrict(query.cleanAlbum)
            val normCAlb = normalizeStrict(cand.albumName)
            if (normQAlb == normCAlb || tokenJaccard(tokenize(normQAlb), tokenize(normCAlb)) >= 0.65) {
                bonusScore += 10.0
            }
        }
        val sharedVariants = query.requestedVariants.intersect(candVariants)
        if (sharedVariants.isNotEmpty()) {
            bonusScore += 12.0
        } else if (query.requestedVariants.isNotEmpty() && candVariants.isEmpty()) {
            bonusScore -= 15.0
        }

        val totalBaseScore = titleScore + artistScore + durationScore + bonusScore
        if (cand.instrumental && !hasSynced && !hasPlain) {
            return EvaluatedCandidate.Instrumental(totalBaseScore)
        }

        val formatBonus = when {
            hasSynced -> 16.0
            hasPlain -> 4.0
            else -> return null
        }

        return EvaluatedCandidate.Lyrical(
            ScoredCandidate(
                candidate = cand,
                parsedLrc = parsedLrc,
                plainLines = plainLines,
                score = totalBaseScore + formatBonus
            )
        )
    }

    private fun tokenJaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        val union = (a + b).size
        return if (union == 0) 0.0 else inter.toDouble() / union.toDouble()
    }

    private const val MIN_ACCEPTABLE_SCORE = 52.0
}
