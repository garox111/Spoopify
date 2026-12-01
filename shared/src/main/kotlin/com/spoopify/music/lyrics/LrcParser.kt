package com.spoopify.music.lyrics

/**
 * Parses standard and multi-timestamp LRC synchronized lyrics, `[offset:+/-ms]` timing tags,
 * and plain fallback text while stripping enhanced inline word tags cleanly.
 */
object LrcParser {

    data class ParsedLrc(
        val lines: List<LyricsLine>,
        val lrcOffsetMs: Long = 0L
    ) {
        val isValid: Boolean get() = lines.isNotEmpty()
    }

    private val LEADING_TAGS_REGEX = Regex("""^(?:\s*\[[^\]]+\])+\s*""")
    private val TIMESTAMP_TOKEN_REGEX = Regex(
        """\[(?:(\d{1,2}):)?(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]"""
    )
    private val OFFSET_TAG_REGEX = Regex(
        """^\s*\[offset\s*:\s*([+-]?\d+)\s*\]\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val META_TAG_REGEX = Regex(
        """^\s*\[(?:ti|ar|al|au|lr|length|by|re|tool|ve|id)\s*:[^\]]*\]\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_WORD_TIME_REGEX = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun parseLrc(rawLrc: String?): ParsedLrc {
        if (rawLrc.isNullOrBlank()) return ParsedLrc(emptyList())

        var offsetMs = 0L
        val entries = mutableListOf<LyricsLine>()

        for (rawLine in rawLrc.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val offsetMatch = OFFSET_TAG_REGEX.matchEntire(trimmed)
            if (offsetMatch != null) {
                offsetMatch.groupValues[1].toLongOrNull()?.let { offsetMs = it }
                continue
            }

            if (META_TAG_REGEX.matches(trimmed) && !TIMESTAMP_TOKEN_REGEX.containsMatchIn(trimmed)) {
                continue
            }

            val timeMatches = TIMESTAMP_TOKEN_REGEX.findAll(trimmed).toList()
            if (timeMatches.isEmpty()) continue

            val rawLyricText = trimmed.replace(LEADING_TAGS_REGEX, "")
                .replace(INLINE_WORD_TIME_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()

            if (rawLyricText.isEmpty()) continue

            for (match in timeMatches) {
                val timeMs = parseTimestampMatch(match) ?: continue
                entries.add(LyricsLine(timeMs = timeMs, text = rawLyricText))
            }
        }

        if (entries.isEmpty()) return ParsedLrc(emptyList(), offsetMs)

        val sorted = entries.sortedBy { it.timeMs }
        return ParsedLrc(lines = sorted, lrcOffsetMs = offsetMs)
    }

    fun parseTimestampMs(token: String): Long? {
        val match = TIMESTAMP_TOKEN_REGEX.matchEntire(token.trim()) ?: return null
        return parseTimestampMatch(match)
    }

    fun parsePlainTextLines(rawPlain: String?): List<String> {
        if (rawPlain.isNullOrBlank()) return emptyList()
        val lines = rawPlain
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { line ->
                line.replace(TIMESTAMP_TOKEN_REGEX, "")
                    .replace(INLINE_WORD_TIME_REGEX, "")
                    .trim()
            }

        // Collapse excessive consecutive empty lines while preserving verse spacing cleanly
        val normalized = mutableListOf<String>()
        var lastBlank = true
        for (line in lines) {
            if (line.isEmpty()) {
                if (!lastBlank) {
                    normalized.add("")
                    lastBlank = true
                }
            } else {
                normalized.add(line)
                lastBlank = false
            }
        }
        if (normalized.lastOrNull() == "") {
            normalized.removeAt(normalized.lastIndex)
        }
        return normalized
    }

    private fun parseTimestampMatch(match: MatchResult): Long? {
        val hoursGroup = match.groupValues[1]
        val hours = if (hoursGroup.isNotEmpty()) hoursGroup.toLongOrNull() ?: return null else 0L
        val mins = match.groupValues[2].toLongOrNull() ?: return null
        val secs = match.groupValues[3].toLongOrNull() ?: return null
        if (secs !in 0L..59L) return null
        val fracStr = match.groupValues[4]
        val millis = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return hours * 3_600_000L + mins * 60_000L + secs * 1_000L + millis
    }
}
