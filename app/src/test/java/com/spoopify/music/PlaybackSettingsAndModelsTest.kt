package com.spoopify.music

import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.SortOption
import com.spoopify.music.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSettingsAndModelsTest {

    @Test
    fun `formatTimeMs formats seconds, minutes, and hours cleanly`() {
        assertEquals("0:00", Track.formatTimeMs(0L))
        assertEquals("0:00", Track.formatTimeMs(-500L))
        assertEquals("0:09", Track.formatTimeMs(9_000L))
        assertEquals("3:45", Track.formatTimeMs(225_000L))
        assertEquals("1:02:03", Track.formatTimeMs(3_723_000L))
    }

    @Test
    fun `enums cycle cleanly across all options`() {
        assertEquals(RepeatMode.ALL, RepeatMode.OFF.next())
        assertEquals(RepeatMode.ONE, RepeatMode.ALL.next())
        assertEquals(RepeatMode.OFF, RepeatMode.ONE.next())

        assertEquals(AutoplaySource.CURRENT_PLAYLIST, AutoplaySource.LIBRARY.next())
        assertEquals(AutoplaySource.RECENT, AutoplaySource.CURRENT_PLAYLIST.next())
        assertEquals(AutoplaySource.LIBRARY, AutoplaySource.RECENT.next())

        var sort = SortOption.DATE_ADDED
        repeat(SortOption.entries.size) { sort = sort.next() }
        assertEquals(SortOption.DATE_ADDED, sort)
    }
}
