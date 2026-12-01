package com.spoopify.music.audio

import com.spoopify.music.data.db.dao.QueueDao
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Persistent playback queue with smart autoplay adapted from Jukebox+'s PlaybackQueue.
 * Maintains exact visible queue order (including when shuffled) so UI reordering matches playback.
 */
class QueueManager(
    private val queueDao: QueueDao,
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _sourceLabel = MutableStateFlow("Library")
    val sourceLabel: StateFlow<String> = _sourceLabel.asStateFlow()

    private val _sourcePlaylistId = MutableStateFlow<String?>(null)
    val sourcePlaylistId: StateFlow<String?> = _sourcePlaylistId.asStateFlow()

    private var unshuffledOrder: List<Track>? = null
    private val recentHistory = ArrayDeque<String>(25)

    val currentTrack: Track?
        get() {
            val list = _queue.value
            val idx = _currentIndex.value
            return if (idx in list.indices) list[idx] else null
        }

    suspend fun restoreQueue(savedIndex: Int): Boolean {
        val restored = queueDao.getQueueTracks().map { it.toDomain() }
        if (restored.isEmpty()) return false
        _queue.value = restored
        _currentIndex.value = savedIndex.coerceIn(0, restored.lastIndex)
        return true
    }

    @Synchronized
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
        unshuffledOrder = if (shuffle) tracks.toList() else null

        val finalList = if (shuffle) {
            val selected = tracks.getOrNull(startIndex)
            val rest = tracks.filterIndexed { i, _ -> i != startIndex }.shuffled()
            if (selected != null) listOf(selected) + rest else tracks.shuffled()
        } else {
            tracks.toList()
        }

        val targetIndex = if (shuffle) 0 else startIndex.coerceIn(0, finalList.lastIndex)
        _queue.value = finalList
        _currentIndex.value = targetIndex
        finalList.getOrNull(targetIndex)?.let { pushHistory(it.id) }
        persistAsync()
        return targetIndex
    }

    @Synchronized
    fun playImmediately(track: Track, sourceLabel: String? = null): Int {
        if (!sourceLabel.isNullOrBlank()) {
            _sourceLabel.value = sourceLabel
        }
        val current = _queue.value.toMutableList()
        val idx = _currentIndex.value
        val existingIdx = if (idx in current.indices && current[idx].id == track.id) {
            idx
        } else {
            current.indexOfFirst { it.id == track.id }
        }
        val newIdx = if (existingIdx >= 0) {
            current[existingIdx] = track
            existingIdx
        } else if (current.isEmpty() || idx < 0) {
            current.add(track)
            0
        } else {
            val insertAt = (idx + 1).coerceAtMost(current.size)
            current.add(insertAt, track)
            insertAt
        }
        _queue.value = current
        _currentIndex.value = newIdx
        unshuffledOrder = unshuffledOrder?.let { orig ->
            if (orig.any { it.id == track.id }) orig.map { if (it.id == track.id) track else it } else orig + track
        }
        pushHistory(track.id)
        persistAsync()
        return newIdx
    }

    @Synchronized
    fun replaceTrackInPlace(updated: Track): Boolean {
        val current = _queue.value.toMutableList()
        var changed = false
        for (i in current.indices) {
            if (current[i].id == updated.id) {
                current[i] = updated
                changed = true
            }
        }
        if (changed) {
            _queue.value = current
            unshuffledOrder = unshuffledOrder?.map { if (it.id == updated.id) updated else it }
            persistAsync()
        }
        return changed
    }

    @Synchronized
    fun peekNextIndex(repeatMode: com.spoopify.music.domain.model.RepeatMode): Int? {
        val current = _queue.value
        if (current.isEmpty()) return null
        val idx = _currentIndex.value.coerceIn(0, current.lastIndex)
        return when {
            idx < current.lastIndex -> idx + 1
            repeatMode == com.spoopify.music.domain.model.RepeatMode.ALL -> 0
            else -> null
        }
    }

    @Synchronized
    fun peekPreviousIndex(repeatMode: com.spoopify.music.domain.model.RepeatMode): Int? {
        val current = _queue.value
        if (current.isEmpty()) return null
        val idx = _currentIndex.value.coerceIn(0, current.lastIndex)
        return when {
            idx > 0 -> idx - 1
            repeatMode == com.spoopify.music.domain.model.RepeatMode.ALL -> current.lastIndex
            else -> null
        }
    }

    @Synchronized
    fun playNext(track: Track) {
        val current = _queue.value.toMutableList()
        val idx = _currentIndex.value
        if (current.isEmpty() || idx < 0) {
            current.add(track)
            _queue.value = current
            _currentIndex.value = 0
        } else {
            val insertAt = (idx + 1).coerceAtMost(current.size)
            current.add(insertAt, track)
            _queue.value = current
        }
        unshuffledOrder = unshuffledOrder?.let { it + track }
        persistAsync()
    }

    @Synchronized
    fun addToQueue(track: Track): Boolean {
        val current = _queue.value.toMutableList()
        val wasEmpty = current.isEmpty()
        current.add(track)
        _queue.value = current
        unshuffledOrder = unshuffledOrder?.let { it + track }
        if (wasEmpty) {
            _currentIndex.value = 0
            pushHistory(track.id)
        }
        persistAsync()
        return wasEmpty
    }

    @Synchronized
    fun addToQueue(tracks: List<Track>): Boolean {
        if (tracks.isEmpty()) return false
        val current = _queue.value.toMutableList()
        val wasEmpty = current.isEmpty()
        current.addAll(tracks)
        _queue.value = current
        unshuffledOrder = unshuffledOrder?.let { it + tracks }
        if (wasEmpty) {
            _currentIndex.value = 0
            pushHistory(tracks.first().id)
        }
        persistAsync()
        return wasEmpty
    }

    @Synchronized
    fun move(fromIndex: Int, toIndex: Int) {
        val current = _queue.value.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val moved = current.removeAt(fromIndex)
        current.add(toIndex, moved)

        val curIdx = _currentIndex.value
        val newCurIdx = when {
            curIdx == fromIndex -> toIndex
            fromIndex < curIdx && toIndex >= curIdx -> curIdx - 1
            fromIndex > curIdx && toIndex <= curIdx -> curIdx + 1
            else -> curIdx
        }
        _queue.value = current
        _currentIndex.value = newCurIdx
        persistAsync()
    }

    @Synchronized
    fun removeAt(index: Int): Boolean {
        val current = _queue.value.toMutableList()
        if (index !in current.indices) return false
        val removed = current.removeAt(index)
        unshuffledOrder = unshuffledOrder?.filterNot { it.id == removed.id }
        val curIdx = _currentIndex.value
        val changedCurrent = index == curIdx
        val newCurIdx = when {
            current.isEmpty() -> -1
            index < curIdx -> curIdx - 1
            index == curIdx -> curIdx.coerceAtMost(current.lastIndex)
            else -> curIdx
        }
        _queue.value = current
        _currentIndex.value = newCurIdx
        persistAsync()
        return changedCurrent
    }

    @Synchronized
    fun clear() {
        _queue.value = emptyList()
        _currentIndex.value = -1
        _sourcePlaylistId.value = null
        _sourceLabel.value = "Library"
        unshuffledOrder = null
        persistAsync()
    }

    @Synchronized
    fun updateCurrentIndex(index: Int) {
        val list = _queue.value
        if (index in list.indices) {
            _currentIndex.value = index
            pushHistory(list[index].id)
        }
    }

    @Synchronized
    fun toggleShuffle(enable: Boolean): Int {
        val list = _queue.value
        if (list.size <= 1) return _currentIndex.value
        val current = currentTrack

        if (enable) {
            if (unshuffledOrder == null) {
                unshuffledOrder = list.toList()
            }
            val remaining = if (current != null) list.filter { it.id != current.id }.shuffled() else list.shuffled()
            val newList = if (current != null) listOf(current) + remaining else remaining
            _queue.value = newList
            _currentIndex.value = if (current != null) 0 else -1
        } else {
            val orig = unshuffledOrder
            if (orig != null && orig.isNotEmpty()) {
                val restoredIdx = if (current != null) orig.indexOfFirst { it.id == current.id }.coerceAtLeast(0) else 0
                _queue.value = orig
                _currentIndex.value = restoredIdx
            }
            unshuffledOrder = null
        }
        persistAsync()
        return _currentIndex.value
    }

    @Synchronized
    fun syncTrackMetadata(updatedTracks: List<Track>) {
        val byId = updatedTracks.associateBy { it.id }
        val current = _queue.value
        if (current.isEmpty()) return
        val refreshed = current.mapNotNull { t ->
            byId[t.id] ?: run {
                val hasActiveSession = GrowingDownloadRegistry.getSessionForTrack(t.id) != null
                val keepTransient = t.filePath.isBlank() ||
                    t.filePath.startsWith("http", ignoreCase = true) ||
                    t.filePath.startsWith("content://", ignoreCase = true) ||
                    t.downloadStatus == DownloadStatus.STREAMING ||
                    t.downloadStatus == DownloadStatus.DOWNLOADING ||
                    hasActiveSession ||
                    (t.downloadStatus == DownloadStatus.NONE && t.isStreamable)
                if (keepTransient) t else null
            }
        }
        if (refreshed.size != current.size || refreshed != current) {
            _queue.value = refreshed
            if (_currentIndex.value !in refreshed.indices) {
                _currentIndex.value = if (refreshed.isEmpty()) -1 else refreshed.lastIndex
            }
        }
    }

    suspend fun selectAutoplayTrack(source: AutoplaySource): Track? {
        val playlistId = _sourcePlaylistId.value
        var candidates: List<Track> = when (source) {
            AutoplaySource.CURRENT_PLAYLIST -> {
                if (playlistId != null) playlistRepository.getPlaylistTracks(playlistId) else emptyList()
            }
            AutoplaySource.RECENT -> {
                musicRepository.getAllTracks().filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }.take(20)
            }
            AutoplaySource.LIBRARY -> {
                musicRepository.getAllTracks()
            }
        }
        if (candidates.isEmpty()) {
            candidates = musicRepository.getAllTracks()
        }
        if (candidates.isEmpty()) return null

        val queuedIds = _queue.value.map { it.id }.toSet()
        val unplayed = candidates.filter { it.id !in recentHistory && it.id !in queuedIds }
        val notRecent = candidates.filter { it.id !in recentHistory }
        val pool = when {
            unplayed.isNotEmpty() -> unplayed
            notRecent.isNotEmpty() -> notRecent
            else -> candidates
        }
        val picked = pool.random()
        synchronized(this) {
            val next = _queue.value.toMutableList()
            next.add(picked)
            _queue.value = next
            _currentIndex.value = next.lastIndex
            unshuffledOrder = unshuffledOrder?.let { it + picked }
            pushHistory(picked.id)
        }
        persistAsync()
        return picked
    }

    suspend fun saveQueueAsPlaylist(name: String): Playlist? {
        val current = _queue.value
        if (current.isEmpty()) return null
        return playlistRepository.createPlaylist(name = name, initialTracks = current)
    }

    private fun pushHistory(trackId: String) {
        recentHistory.remove(trackId)
        recentHistory.addFirst(trackId)
        while (recentHistory.size > 20) {
            recentHistory.removeLast()
        }
    }

    private fun persistAsync() {
        val snapshot = _queue.value.map { it.id }
        scope.launch {
            queueDao.replaceQueue(snapshot)
        }
    }
}
