package com.spoopify.music.lyrics

/**
 * Pure, stateless binary-search synchronizer that maps the actual player position
 * (plus any LRC/user timing offset) to the currently active lyric line index.
 */
object LyricsSynchronizer {

    /**
     * Returns the index of the active lyric line for [positionMs], or `-1` when playback
     * precedes the first timestamped line (e.g., song intro).
     *
     * Runs in O(log N) with zero allocations.
     */
    fun findActiveLineIndex(
        lines: List<LyricsLine>,
        positionMs: Long,
        offsetMs: Long = 0L
    ): Int {
        if (lines.isEmpty()) return -1
        val adjustedMs = (positionMs + offsetMs).coerceAtLeast(0L)
        if (adjustedMs < lines[0].timeMs) return -1

        var low = 0
        var high = lines.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midTime = lines[mid].timeMs
            if (midTime <= adjustedMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }
}
