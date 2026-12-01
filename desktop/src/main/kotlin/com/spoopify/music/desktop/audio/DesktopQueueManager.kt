package com.spoopify.music.desktop.audio

import com.spoopify.music.desktop.data.DesktopDatabase
import com.spoopify.music.desktop.data.DesktopMusicRepository
import com.spoopify.music.desktop.data.DesktopPlaylistRepository
import com.spoopify.music.domain.SpotifyMixGenerator
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mirrors Spoopify Android's QueueManager using DesktopDatabase + DesktopRepositories.
 */
class DesktopQueueManager(
    private val db: DesktopDatabase,
    private val musicRepository: DesktopMusicRepository,
    private val playlistRepository: DesktopPlaylistRepository,
    private val scope: CoroutineScope
) {
    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _sourceLabel = MutableStateFlow("Library")
    val sourceLabel: StateFlow<String> = _sourceLabel.asStateFlow()

    private val _sourcePlaylistId = MutableStateFlow<String?>(null)
    val sourcePlaylistId: StateFlow<String?> = _sourcePlaylistId.asStateFlow()

    private val _history = MutableStateFlow<List<Track>>(emptyList())
    val history: StateFlow<List<Track>> = _history.asStateFlow()

    private var originalOrder: List<Track> = emptyList()
    private val indexHistory = ArrayDeque<Int>()

    val currentTrack: Track?
        get() = _queue.value.getOrNull(_currentIndex.value)

    fun setTracksAndPlay(
        tracks: List<Track>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        sourceLabel: String = "Library",
        sourcePlaylistId: String? = null
    ): Int {
        if (tracks.isEmpty()) return -1
        _sourceLabel.value = sourceLabel
        _sourcePlaylistId.value = sourcePlaylistId
        originalOrder = tracks.toList()
        val safeStart = startIndex.coerceIn(0, tracks.lastIndex)
        val selected = tracks[safeStart]

        val ordered = if (shuffle && tracks.size > 1) {
            val rest = tracks.toMutableList().apply { removeAt(safeStart) }.shuffled()
            listOf(selected) + rest
        } else {
            tracks.toList()
        }

        val targetIdx = if (shuffle) 0 else safeStart
        _queue.value = ordered
        _currentIndex.value = targetIdx
        indexHistory.clear()
        recordHistoryTrack(selected)
        persistQueue()
        return targetIdx
    }

    fun playImmediately(track: Track, sourceLabel: String = "Library"): Int {
        val currentList = _queue.value.toMutableList()
        val existingIdx = currentList.indexOfFirst { it.id == track.id }
        _sourceLabel.value = sourceLabel
        if (existingIdx >= 0) {
            _currentIndex.value = existingIdx
            currentList[existingIdx] = track
            _queue.value = currentList
            originalOrder = currentList
            recordHistoryTrack(track)
            persistQueue()
            return existingIdx
        }
        val insertIdx = if (_currentIndex.value in currentList.indices) _currentIndex.value + 1 else 0
        currentList.add(insertIdx, track)
        _queue.value = currentList
        originalOrder = currentList
        _currentIndex.value = insertIdx
        recordHistoryTrack(track)
        persistQueue()
        return insertIdx
    }

    fun playNext(track: Track) {
        val currentList = _queue.value.toMutableList()
        val curIdx = _currentIndex.value
        val insertAt = if (curIdx in currentList.indices) curIdx + 1 else 0
        currentList.add(insertAt, track)
        _queue.value = currentList
        if (originalOrder.isEmpty()) {
            originalOrder = currentList.toList()
        } else {
            originalOrder = originalOrder + track
        }
        if (_currentIndex.value == -1 && currentList.isNotEmpty()) {
            _currentIndex.value = 0
        }
        persistQueue()
    }

    fun addToQueue(track: Track) {
        val currentList = _queue.value.toMutableList()
        currentList.add(track)
        _queue.value = currentList
        originalOrder = originalOrder + track
        if (_currentIndex.value == -1 && currentList.isNotEmpty()) {
            _currentIndex.value = 0
        }
        persistQueue()
    }

    fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val currentList = _queue.value.toMutableList()
        currentList.addAll(tracks)
        _queue.value = currentList
        originalOrder = originalOrder + tracks
        if (_currentIndex.value == -1 && currentList.isNotEmpty()) {
            _currentIndex.value = 0
        }
        persistQueue()
    }

    fun updateCurrentIndex(newIndex: Int) {
        val list = _queue.value
        if (newIndex in list.indices) {
            val prev = _currentIndex.value
            if (prev in list.indices && prev != newIndex) {
                if (indexHistory.size > 40) indexHistory.removeFirst()
                indexHistory.addLast(prev)
            }
            _currentIndex.value = newIndex
            recordHistoryTrack(list[newIndex])
        }
    }

    fun applyShuffleState(enabled: Boolean) {
        val currentList = _queue.value
        val active = currentTrack ?: return
        if (currentList.size <= 1) return

        val reordered = if (enabled) {
            if (originalOrder.isEmpty()) originalOrder = currentList.toList()
            val rest = currentList.filter { it.id != active.id }.shuffled()
            listOf(active) + rest
        } else {
            val restored = if (originalOrder.isNotEmpty()) {
                val baseIds = originalOrder.map { it.id }.toSet()
                val extras = currentList.filter { it.id !in baseIds }
                (originalOrder.filter { orig -> currentList.any { it.id == orig.id } } + extras)
            } else currentList
            restored
        }
        _queue.value = reordered
        _currentIndex.value = reordered.indexOfFirst { it.id == active.id }.coerceAtLeast(0)
        persistQueue()
    }

    fun move(fromIndex: Int, toIndex: Int) {
        val list = _queue.value.toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return
        val activeId = currentTrack?.id
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        _queue.value = list
        if (activeId != null) {
            _currentIndex.value = list.indexOfFirst { it.id == activeId }
        }
        persistQueue()
    }

    fun removeAt(index: Int): Boolean {
        val list = _queue.value.toMutableList()
        if (index !in list.indices) return false
        val wasCurrent = index == _currentIndex.value
        list.removeAt(index)
        _queue.value = list
        if (list.isEmpty()) {
            _currentIndex.value = -1
        } else if (wasCurrent) {
            _currentIndex.value = index.coerceAtMost(list.lastIndex)
        } else if (index < _currentIndex.value) {
            _currentIndex.value = (_currentIndex.value - 1).coerceAtLeast(0)
        }
        persistQueue()
        return wasCurrent
    }

    fun clear() {
        _queue.value = emptyList()
        originalOrder = emptyList()
        _currentIndex.value = -1
        indexHistory.clear()
        persistQueue()
    }

    fun peekNextIndex(repeatMode: RepeatMode): Int? {
        val list = _queue.value
        if (list.isEmpty()) return null
        val cur = _currentIndex.value.coerceIn(0, list.lastIndex)
        return when {
            repeatMode == RepeatMode.ONE -> cur
            cur < list.lastIndex -> cur + 1
            repeatMode == RepeatMode.ALL -> 0
            else -> null
        }
    }

    fun peekPreviousIndex(repeatMode: RepeatMode): Int? {
        val list = _queue.value
        if (list.isEmpty()) return null
        val cur = _currentIndex.value.coerceIn(0, list.lastIndex)
        if (indexHistory.isNotEmpty()) {
            val lastIdx = indexHistory.removeLastOrNull()
            if (lastIdx != null && lastIdx in list.indices) return lastIdx
        }
        return when {
            cur > 0 -> cur - 1
            repeatMode == RepeatMode.ALL -> list.lastIndex
            else -> 0
        }
    }

    suspend fun selectAutoplayTrack(source: AutoplaySource): Track? = withContext(Dispatchers.IO) {
        val cur = currentTrack
        val allTracks = musicRepository.getAllTracks()
        if (allTracks.isEmpty()) return@withContext null

        val queuedIds = _queue.value.map { it.id }.toSet()
        val recentIds = _history.value.take(5).map { it.id }.toSet()
        val pool = allTracks.filter { it.id != cur?.id && it.id !in queuedIds && it.id !in recentIds }
            .ifEmpty { allTracks.filter { it.id != cur?.id } }
            .ifEmpty { allTracks }

        val candidate = when (source) {
            AutoplaySource.LIBRARY -> {
                if (cur != null) {
                    SpotifyMixGenerator.buildSongRadioQueue(cur, pool).firstOrNull { it.id != cur.id }
                        ?: pool.randomOrNull()
                } else pool.randomOrNull()
            }
            AutoplaySource.CURRENT_PLAYLIST -> {
                val pid = _sourcePlaylistId.value
                val plTracks = pid?.let { playlistRepository.getPlaylistTracks(it) }.orEmpty()
                plTracks.firstOrNull { it.id != cur?.id && it.id !in recentIds } ?: pool.randomOrNull()
            }
            AutoplaySource.RECENT -> {
                (_history.value.drop(1).filter { it.id != cur?.id } + pool).firstOrNull()
                    ?: pool.randomOrNull()
            }
        } ?: return@withContext null

        val list = _queue.value.toMutableList()
        list.add(candidate)
        _queue.value = list
        originalOrder = originalOrder + candidate
        _currentIndex.value = list.lastIndex
        recordHistoryTrack(candidate)
        persistQueue()
        candidate
    }

    suspend fun restoreQueue(savedIndex: Int): Boolean = withContext(Dispatchers.IO) {
        val restored = db.getQueueTracks()
        if (restored.isEmpty()) return@withContext false
        _queue.value = restored
        originalOrder = restored
        _currentIndex.value = savedIndex.coerceIn(0, restored.lastIndex)
        true
    }

    fun syncTrackMetadata(updatedTracks: List<Track>) {
        if (_queue.value.isEmpty() || updatedTracks.isEmpty()) return
        val byId = updatedTracks.associateBy { it.id }
        var changed = false
        val synced = _queue.value.map { existing ->
            val fresh = byId[existing.id]
            if (fresh != null && fresh != existing) {
                changed = true
                fresh
            } else existing
        }
        if (changed) {
            _queue.value = synced
        }
    }

    suspend fun saveQueueAsPlaylist(name: String) {
        val tracks = _queue.value
        if (tracks.isEmpty()) return
        playlistRepository.createPlaylist(name = name.ifBlank { "Saved Queue" }, initialTracks = tracks)
    }

    private fun recordHistoryTrack(track: Track) {
        val current = _history.value.toMutableList()
        current.removeAll { it.id == track.id }
        current.add(0, track)
        _history.value = current.take(40)
    }

    private fun persistQueue() {
        val ids = _queue.value.map { it.id }
        scope.launch(Dispatchers.IO) {
            db.replaceQueue(ids)
        }
    }
}
