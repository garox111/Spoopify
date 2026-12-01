package com.spoopify.music.importer

import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.StreamKind
import kotlin.math.abs

/**
 * Advanced track normalization, original-artist identification, variant detection,
 * deduplication, and ranking engine inspired by Jukebox+'s YtDlpDownloader matching logic.
 */
object TrackMatcher {

    private val NOISE_PARENS = Regex(
        """\s*[\(\[]\s*(official\s*(audio|video|music\s*video|lyric\s*video|visualizer)|lyrics?|hd|hq|4k|remaster(ed)?(\s*\d{4})?|explicit|clean|radio\s*edit|audio)\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_NOISE = Regex(
        """\s*\b(official\s*(music\s*)?(audio|video|visualizer|lyric\s*video)|hd|hq|4k)\b\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_PATTERN = Regex("""\s*[\(\[]?\s*(feat\.?|ft\.?|featuring)\s+[^\)\]]*[\)\]]?""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE = Regex("""\s+""")

    private val VARIANT_RULES: List<Pair<Regex, Pair<String, Double>>> = listOf(
        Regex("""\b(karaoke|sing[\s-]?along)\b""", RegexOption.IGNORE_CASE) to ("Karaoke" to -0.78),
        Regex("""\b(instrumental|backing\s*track)\b""", RegexOption.IGNORE_CASE) to ("Instrumental" to -0.65),
        Regex("""\b(cover|tribute|in\s+the\s+style\s+of|performed\s+by)\b""", RegexOption.IGNORE_CASE) to ("Cover" to -0.68),
        Regex("""\b(nightcore|sped\s*up|slowed(\s*\+?\s*reverb)?|reverb|8d\s*audio)\b""", RegexOption.IGNORE_CASE) to ("Edited Mix" to -0.65),
        Regex("""\b(remix|bootleg|mashup|edit|dj\s+mix)\b""", RegexOption.IGNORE_CASE) to ("Remix" to -0.48),
        Regex("""\b(live(\s+at|\s+from|\s+in|\s+on|\s+version|\s+session)?|concert|tour|unplugged)\b""", RegexOption.IGNORE_CASE) to ("Live" to -0.42),
        Regex("""\b(acoustic(\s+version)?|piano\s*version|guitar\s*cover|violin\s*cover)\b""", RegexOption.IGNORE_CASE) to ("Acoustic / Version" to -0.45),
        Regex("""\b(compilation|megamix|full\s*album|mixtape|playlist|1\s*hour|loop)\b""", RegexOption.IGNORE_CASE) to ("Compilation" to -0.52),
        Regex("""\b(reaction|tutorial|lesson|how\s+to\s+play|explained)\b""", RegexOption.IGNORE_CASE) to ("Non-Music" to -0.80),
        Regex("""\b(lyrics?|lyric\s*video)\b""", RegexOption.IGNORE_CASE) to ("Lyric Video" to -0.14)
    )

    private val OFFICIAL_AUDIO_REGEX = Regex(
        """\b(official\s*(studio\s*)?audio|audio\s*only|provided\s+to\s+youtube\s+by)\b""",
        RegexOption.IGNORE_CASE
    )
    private val OFFICIAL_MV_REGEX = Regex(
        """\b(official\s*music\s*video|official\s*video)\b""",
        RegexOption.IGNORE_CASE
    )
    private val OFFICIAL_TITLE_REGEX = Regex(
        """\b(official\s*(audio|music\s*video|video|studio)|audio\s*only|provided\s+to\s+youtube\s+by)\b""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeText(input: String): String {
        return input
            .replace(NOISE_PARENS, " ")
            .replace(TRAILING_NOISE, " ")
            .replace(FEAT_PATTERN, " ")
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .lowercase()
    }

    fun tokenize(input: String): Set<String> {
        val norm = normalizeText(input)
        if (norm.isBlank()) return emptySet()
        return norm.split(' ').filter { it.length >= 2 }.toSet()
    }

    fun buildSearchQuery(artist: String, title: String): String {
        val cleanArtist = artist.trim().takeIf { it.isNotBlank() && !it.equals("Spotify", ignoreCase = true) }
        val cleanTitle = title.trim()
        return if (cleanArtist != null) "$cleanArtist - $cleanTitle" else cleanTitle
    }

    /**
     * Jukebox+ YtDlpDownloader Spotify URL query pattern: "<artist> - <title> Official Audio".
     */
    fun buildOfficialAudioQuery(artist: String, title: String): String {
        val base = buildSearchQuery(artist, title)
        if (base.isBlank()) return ""
        return if (base.contains("official audio", ignoreCase = true)) base else "$base Official Audio"
    }

    /**
     * Jukebox+ YtDlpDownloader text search pattern: "<query> official audio".
     */
    fun buildSpotifyTextOfficialQuery(rawQuery: String): String {
        val clean = rawQuery.trim()
        if (clean.isEmpty()) return ""
        return if (clean.contains("official audio", ignoreCase = true)) clean else "$clean official audio"
    }

    /**
     * Parses common "Artist - Title (Official Audio)" strings into (artist, cleanTitle).
     */
    fun parseArtistAndTitle(rawTitle: String, fallbackChannel: String = ""): Pair<String, String> {
        val cleanedChannel = fallbackChannel
            .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""VEVO$""", RegexOption.IGNORE_CASE), "")
            .trim()

        val separators = listOf(" - ", " – ", " — ", ": ")
        for (sep in separators) {
            val idx = rawTitle.indexOf(sep)
            if (idx > 0 && idx < rawTitle.length - sep.length) {
                val left = rawTitle.substring(0, idx).trim()
                val right = rawTitle.substring(idx + sep.length).trim()
                if (left.isNotBlank() && right.isNotBlank() && left.length <= 50) {
                    return left to right
                }
            }
        }
        return cleanedChannel to rawTitle.trim()
    }

    fun detectVersionTag(title: String, channelOrArtist: String = ""): Pair<String?, Double> {
        val combined = "$title $channelOrArtist"
        for ((regex, tagAndPenalty) in VARIANT_RULES) {
            if (regex.containsMatchIn(combined)) {
                return tagAndPenalty
            }
        }
        return when {
            OFFICIAL_TITLE_REGEX.containsMatchIn(title) ||
                channelOrArtist.endsWith("- Topic", ignoreCase = true) -> "Official" to 0.0
            else -> null to 0.0
        }
    }

    fun isOfficialArtistUpload(targetArtist: String, candidate: OnlineSearchResult): Boolean {
        if (candidate.isOfficialUpload) return true
        val ch = candidate.channelName.orEmpty().trim()
        val art = candidate.artist.trim()
        val title = candidate.title

        val isTopic = ch.endsWith("- Topic", ignoreCase = true)
        val isVevo = ch.endsWith("VEVO", ignoreCase = true)
        val hasOfficialTag = OFFICIAL_TITLE_REGEX.containsMatchIn(title)

        val normTarget = normalizeText(targetArtist)
        if (normTarget.isBlank()) {
            return isTopic || isVevo || hasOfficialTag
        }

        val chNorm = normalizeText(ch.removeSuffix("VEVO").removeSuffix("- Topic"))
        val artNorm = normalizeText(art)
        val artistMatches = chNorm.contains(normTarget) || normTarget.contains(chNorm) && chNorm.isNotEmpty() ||
            artNorm.contains(normTarget) || normTarget.contains(artNorm) && artNorm.isNotEmpty()

        return artistMatches && (isTopic || isVevo || hasOfficialTag || candidate.sourceEngine.name.startsWith("YOUTUBE"))
    }

    fun scoreMatch(
        targetTitle: String,
        targetArtist: String,
        targetDurationMs: Long,
        candidate: OnlineSearchResult
    ): Double {
        return scoreCandidate(
            targetTitle = targetTitle,
            targetArtist = targetArtist,
            targetAlbum = "",
            targetDurationMs = targetDurationMs,
            rawQuery = "$targetArtist $targetTitle",
            candidate = candidate
        )
    }

    fun scoreCandidate(
        targetTitle: String,
        targetArtist: String,
        targetAlbum: String,
        targetDurationMs: Long,
        rawQuery: String,
        candidate: OnlineSearchResult
    ): Double {
        val cleanTargetTitle = normalizeText(targetTitle)
        val cleanCandTitleRaw = normalizeText(candidate.title)
        val (parsedCandArtist, parsedCandTitle) = parseArtistAndTitle(
            candidate.title,
            candidate.channelName ?: candidate.artist
        )
        val cleanParsedTitle = normalizeText(parsedCandTitle)

        // 1. Title Similarity (compare both full title and stripped "Artist - Title" right-hand part)
        val tTitleTokens = tokenize(targetTitle)
        val titleSimFull = tokenSimilarity(tTitleTokens, tokenize(cleanCandTitleRaw))
        val titleSimParsed = tokenSimilarity(tTitleTokens, tokenize(cleanParsedTitle))
        var titleScore = maxOf(titleSimFull, titleSimParsed)

        if (cleanTargetTitle.isNotEmpty() && (cleanCandTitleRaw == cleanTargetTitle || cleanParsedTitle == cleanTargetTitle)) {
            titleScore = 1.0
        } else if (cleanTargetTitle.isNotEmpty() && cleanCandTitleRaw.contains(cleanTargetTitle)) {
            titleScore = maxOf(titleScore, 0.86)
        }

        // 2. Strict Artist Ownership Similarity (do not let title cover uploads spoof artist!)
        val tArtistTokens = tokenize(targetArtist)
        val candArtistNorm = normalizeText(candidate.artist)
        val candChannelNorm = normalizeText(
            candidate.channelName.orEmpty()
                .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""VEVO$""", RegexOption.IGNORE_CASE), "")
        )
        val candArtistTokensDirect = tokenize(candidate.artist)
        val candChannelTokens = tokenize(candChannelNorm)
        val parsedArtistTokens = tokenize(parsedCandArtist)

        val artistScore: Double
        val hasArtistConflict: Boolean
        if (tArtistTokens.isEmpty()) {
            // Query had no separate metadata artist: check if raw query tokens align cleanly with title + artist
            val qTokens = tokenize(rawQuery)
            val allCandTokens = tokenize(candidate.title) + candArtistTokensDirect + candChannelTokens + parsedArtistTokens
            artistScore = tokenSimilarity(qTokens, allCandTokens)
            hasArtistConflict = false
        } else {
            val sim = maxOf(
                tokenSimilarity(tArtistTokens, candArtistTokensDirect),
                tokenSimilarity(tArtistTokens, candChannelTokens),
                tokenSimilarity(tArtistTokens, parsedArtistTokens)
            )
            val normTargetArt = normalizeText(targetArtist)
            val normTargetCompact = normTargetArt.replace(" ", "")
            val candArtistCompact = candArtistNorm.replace(" ", "")
            val candChannelCompact = candChannelNorm.replace(" ", "")
            val exactArtist = candArtistNorm == normTargetArt ||
                candChannelNorm == normTargetArt ||
                candArtistNorm.contains(normTargetArt) ||
                candChannelNorm.contains(normTargetArt) ||
                (normTargetCompact.isNotEmpty() && (candChannelCompact == normTargetCompact || candArtistCompact.contains(normTargetCompact)))
            artistScore = if (exactArtist) 1.0 else sim
            hasArtistConflict = sim < 0.30 && !exactArtist
        }

        var score = (titleScore * 0.45) + (artistScore * 0.40)

        // Wrong artist cannot outrank the original artist!
        if (hasArtistConflict) {
            score -= 0.55
        }

        // 3. Official Upload Priority: Official Audio > Official Music Video > Topic Channel > Legitimate Original
        val chName = candidate.channelName.orEmpty()
        if (!hasArtistConflict) {
            when {
                OFFICIAL_AUDIO_REGEX.containsMatchIn(candidate.title) -> score += 0.38
                OFFICIAL_MV_REGEX.containsMatchIn(candidate.title) || chName.endsWith("VEVO", ignoreCase = true) -> score += 0.32
                chName.endsWith("- Topic", ignoreCase = true) -> score += 0.28
                candidate.isOfficialUpload -> score += 0.24
                else -> score += 0.08
            }
        }

        // 4. Variant Detection (Cover, Remix, Karaoke, Instrumental, Live, Sped-Up)
        val (variantTag, variantPenalty) = detectVersionTag(candidate.title, candidate.artist)
        if (variantTag != null && variantPenalty < 0.0) {
            val userAskedForIt = rawQuery.contains(variantTag.substringBefore(' '), ignoreCase = true) ||
                (variantTag == "Remix" && rawQuery.contains("remix", ignoreCase = true)) ||
                (variantTag == "Live" && rawQuery.contains("live", ignoreCase = true)) ||
                (variantTag == "Cover" && rawQuery.contains("cover", ignoreCase = true)) ||
                (variantTag == "Instrumental" && rawQuery.contains("instrumental", ignoreCase = true)) ||
                (variantTag == "Karaoke" && rawQuery.contains("karaoke", ignoreCase = true))
            if (!userAskedForIt) {
                score += variantPenalty
            }
        }

        // 5. Album & Duration Accuracy
        if (targetAlbum.isNotBlank() && candidate.album.isNotBlank()) {
            val aSim = tokenSimilarity(tokenize(targetAlbum), tokenize(candidate.album))
            if (aSim >= 0.6) score += 0.06
        }

        if (targetDurationMs > 0L && candidate.durationMs > 0L) {
            val diff = abs(targetDurationMs - candidate.durationMs)
            when {
                diff <= 5_000L -> score += 0.10
                diff <= 15_000L -> score += 0.04
                diff > 60_000L -> score -= 0.28
            }
        }

        // 6. Full-Length Playback Priority (Full Stream / Full Player > 30s Preview > Metadata Only)
        score += when (candidate.streamKind) {
            StreamKind.FULL_OPEN_STREAM -> 0.28
            StreamKind.EMBEDDED_FULL_PLAYER -> 0.26
            StreamKind.PREVIEW_30S -> -0.25
            StreamKind.METADATA_ONLY -> -0.55
        }

        return score
    }

    fun deduplicateAndRank(
        candidates: List<OnlineSearchResult>,
        targetTitle: String,
        targetArtist: String,
        targetAlbum: String = "",
        targetDurationMs: Long = 0L,
        rawQuery: String = "$targetArtist $targetTitle"
    ): List<OnlineSearchResult> {
        val scored = candidates.map { item ->
            val effectiveTitle = targetTitle.ifBlank { item.title }
            val s = scoreCandidate(
                targetTitle = effectiveTitle,
                targetArtist = targetArtist,
                targetAlbum = targetAlbum,
                targetDurationMs = targetDurationMs,
                rawQuery = rawQuery,
                candidate = item
            )
            val (tag, _) = detectVersionTag(item.title, item.channelName ?: item.artist)
            item.copy(
                matchScore = s,
                isOfficialUpload = isOfficialArtistUpload(targetArtist, item),
                versionTag = item.versionTag ?: tag
            )
        }

        // Deduplicate preserving the best-scored / highest playback fidelity version per track+method
        val deduped = LinkedHashMap<String, OnlineSearchResult>()
        val sortedAll = scored.sortedWith(
            compareByDescending<OnlineSearchResult> { it.isFullLength }
                .thenByDescending { it.matchScore }
        )

        for (item in sortedAll) {
            val extKey = item.externalTrackId?.takeIf { it.isNotBlank() }
                ?.let { "${item.playbackMethod}:${it}" }
            val streamKey = item.streamUrl.takeIf { it.isNotBlank() }
                ?.let { "url:$it" }
            val textKey = "txt:${normalizeText(parseArtistAndTitle(item.title, item.artist).second)}|${normalizeText(item.artist)}|${item.playbackMethod}"

            val existing = deduped[extKey ?: streamKey ?: textKey] ?: deduped[textKey]
            if (existing == null || item.matchScore > existing.matchScore) {
                deduped[extKey ?: textKey] = item
            }
        }

        return deduped.values.sortedWith(
            compareByDescending<OnlineSearchResult> { it.matchScore }
                .thenByDescending { it.isOfficialUpload }
                .thenByDescending { it.isFullLength }
        )
    }

    fun findBestOpenStreamMatch(
        targetTitle: String,
        targetArtist: String,
        targetDurationMs: Long,
        candidates: List<OnlineSearchResult>,
        minScore: Double = 0.62
    ): OnlineSearchResult? {
        return candidates
            .asSequence()
            .filter { it.streamKind == StreamKind.FULL_OPEN_STREAM && it.streamUrl.isNotBlank() }
            .map { cand -> cand to scoreMatch(targetTitle, targetArtist, targetDurationMs, cand) }
            .filter { (_, score) -> score >= minScore }
            .maxByOrNull { (_, score) -> score }
            ?.first
    }

    private fun tokenSimilarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val overlap = a.count { it in b }.toDouble()
        return overlap / maxOf(a.size, b.size).toDouble()
    }
}
