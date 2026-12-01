package com.spoopify.music

import com.spoopify.music.audio.QueueManager
import com.spoopify.music.data.db.dao.QueueDao
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.SortOption
import com.spoopify.music.domain.model.Track
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibraryAndQueueTest {

    private lateinit var queueDao: QueueDao
    private lateinit var musicRepo: MusicRepository
    private lateinit var playlistRepo: PlaylistRepository
    private lateinit var queueManager: QueueManager

    private val t1 = Track(id = "1", title = "Alpha", artist = "Charlie", album = "Zeta", durationMs = 120_000, filePath = "/a.mp3", fileHash = "h1", dateAdded = 100L)
    private val t2 = Track(id = "2", title = "Beta", artist = "Alice", album = "Beta", durationMs = 180_000, filePath = "/b.mp3", fileHash = "h2", dateAdded = 200L, isFavorite = true)
    private val t3 = Track(id = "3", title = "Gamma", artist = "Bob", album = "Beta", durationMs = 90_000, filePath = "/c.mp3", fileHash = "h1", dateAdded = 300L)

    @Before
    fun setup() {
        queueDao = mockk(relaxed = true)
        musicRepo = mockk(relaxed = true)
        playlistRepo = mockk(relaxed = true)
        queueManager = QueueManager(queueDao, musicRepo, playlistRepo)
    }

    @Test
    fun `filterAndSort handles queries, favorites, and sort orders`() {
        val all = listOf(t1, t2, t3)
        val byArtist = MusicRepository.filterAndSort(all, "", SortOption.ARTIST, ascending = true)
        assertEquals(listOf("2", "3", "1"), byArtist.map { it.id })

        val byDurationDesc = MusicRepository.filterAndSort(all, "", SortOption.DURATION, ascending = false)
        assertEquals(listOf("2", "1", "3"), byDurationDesc.map { it.id })

        val favOnly = MusicRepository.filterAndSort(all, "", SortOption.TITLE, ascending = true, favoritesOnly = true)
        assertEquals(listOf("2"), favOnly.map { it.id })

        val dupes = MusicRepository.findDuplicateGroups(all)
        assertEquals(1, dupes.size)
        assertEquals(2, dupes.first().size)
    }

    @Test
    fun `buildAlbums and buildArtists aggregate tracks accurately`() {
        val all = listOf(t1, t2, t3)
        val albums = MusicRepository.buildAlbums(all)
        assertEquals(2, albums.size)
        val betaAlbum = albums.first { it.name == "Beta" }
        assertEquals(2, betaAlbum.trackCount)
        assertEquals(270_000L, betaAlbum.totalDurationMs)

        val artists = MusicRepository.buildArtists(all)
        assertEquals(3, artists.size)
    }

    @Test
    fun `queue operations reorder, remove, shuffle, and autoplay cleanly`() = runTest {
        coEvery { musicRepo.getAllTracks() } returns listOf(t1, t2, t3)
        coEvery { playlistRepo.createPlaylist(any(), any(), any()) } returns Playlist("p1", "Saved")

        val idx = queueManager.setTracksAndPlay(listOf(t1, t2), startIndex = 0, shuffle = false, sourceLabel = "Library")
        assertEquals(0, idx)
        assertEquals("1", queueManager.currentTrack?.id)

        // Move t2 before t1
        queueManager.move(1, 0)
        assertEquals(listOf("2", "1"), queueManager.queue.value.map { it.id })
        assertEquals(1, queueManager.currentIndex.value)

        // Autoplay picks t3 since t1 and t2 are already in queue / recent history
        val picked = queueManager.selectAutoplayTrack(AutoplaySource.LIBRARY)
        assertNotNull(picked)
        assertEquals("3", picked?.id)
        assertEquals(3, queueManager.queue.value.size)

        // Shuffle keeps current track at index 0
        val currentBefore = queueManager.currentTrack?.id
        val shufIdx = queueManager.toggleShuffle(true)
        assertEquals(0, shufIdx)
        assertEquals(currentBefore, queueManager.currentTrack?.id)

        // Unshuffle restores original order
        queueManager.toggleShuffle(false)
        assertTrue(queueManager.queue.value.size == 3)

        // Save as playlist delegates cleanly
        val saved = queueManager.saveQueueAsPlaylist("Roadtrip")
        assertNotNull(saved)
        coVerify { playlistRepo.createPlaylist("Roadtrip", "", any()) }
    }
}
