package com.spoopify.music.domain.model

enum class RepeatMode(val displayName: String) {
    OFF("Off"),
    ALL("Repeat All"),
    ONE("Repeat One");

    fun next(): RepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }
}

enum class AutoplaySource(val displayName: String) {
    LIBRARY("Entire Library"),
    CURRENT_PLAYLIST("Current Playlist"),
    RECENT("Recently Played");

    fun next(): AutoplaySource = when (this) {
        LIBRARY -> CURRENT_PLAYLIST
        CURRENT_PLAYLIST -> RECENT
        RECENT -> LIBRARY
    }
}

enum class SortOption(val displayName: String) {
    DATE_ADDED("Date Added"),
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    DURATION("Duration"),
    PLAY_COUNT("Most Played");

    fun next(): SortOption {
        val vals = entries
        return vals[(ordinal + 1) % vals.size]
    }
}
