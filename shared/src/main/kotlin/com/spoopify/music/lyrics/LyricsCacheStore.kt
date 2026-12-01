package com.spoopify.music.lyrics

import com.google.gson.Gson
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Persistent offline-ready cache storing synced and plain lyrics JSON entries under a dedicated
 * directory (`filesDir/lyrics_cache`), backed by an in-memory LRU cache for instant lookups.
 */
class LyricsCacheStore(
    private val cacheRootDir: File,
    private val foundTtlMs: Long = DEFAULT_FOUND_TTL_MS,
    private val unavailableTtlMs: Long = DEFAULT_UNAVAILABLE_TTL_MS,
    private val maxDiskEntries: Int = MAX_DISK_ENTRIES,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val gson = Gson()
    private val ioLock = Any()

    private val memoryCache = object : LinkedHashMap<String, CachedLyricsEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLyricsEntry>?): Boolean {
            return size > MAX_MEMORY_ENTRIES
        }
    }

    data class CachedLyricsEntry(
        val cacheKey: String = "",
        val trackTitle: String = "",
        val trackArtist: String = "",
        val albumName: String = "",
        val durationSec: Int = 0,
        val mode: LyricsMode = LyricsMode.PLAIN,
        val syncedLines: List<LyricsLine> = emptyList(),
        val plainLines: List<String> = emptyList(),
        val sourceProvider: String = "",
        val isInstrumental: Boolean = false,
        val isUnavailable: Boolean = false,
        val lrcOffsetMs: Long = 0L,
        val userOffsetMs: Long = 0L,
        val fetchedAtMs: Long = 0L,
        val accessedAtMs: Long = 0L
    )

    sealed interface LookupResult {
        data class Found(
            val document: LyricsDocument,
            val userOffsetMs: Long,
            val needsBackgroundRefresh: Boolean
        ) : LookupResult

        data class Unavailable(
            val trackTitle: String,
            val trackArtist: String,
            val isInstrumental: Boolean
        ) : LookupResult

        data object Miss : LookupResult
    }

    fun get(cacheKey: String, isOnline: Boolean): LookupResult {
        if (cacheKey.isBlank()) return LookupResult.Miss
        val now = clockMs()

        synchronized(ioLock) {
            val memHit = memoryCache[cacheKey]
            val entry = memHit ?: readFromDisk(cacheKey)?.also { loaded ->
                memoryCache[cacheKey] = loaded
            } ?: return LookupResult.Miss

            val updatedAccess = entry.copy(accessedAtMs = now)
            memoryCache[cacheKey] = updatedAccess

            if (entry.isUnavailable) {
                val age = (now - entry.fetchedAtMs).coerceAtLeast(0L)
                if (isOnline && age > unavailableTtlMs) {
                    return LookupResult.Miss
                }
                return LookupResult.Unavailable(
                    trackTitle = entry.trackTitle,
                    trackArtist = entry.trackArtist,
                    isInstrumental = entry.isInstrumental
                )
            }

            val age = (now - entry.fetchedAtMs).coerceAtLeast(0L)
            val isExpired = age > foundTtlMs
            if (isExpired && !isOnline) {
                // Offline-first resilience: always surface saved lyrics offline even past soft TTL.
                return LookupResult.Found(entry.toDocument(), entry.userOffsetMs, needsBackgroundRefresh = false)
            }
            return LookupResult.Found(entry.toDocument(), entry.userOffsetMs, needsBackgroundRefresh = isExpired && isOnline)
        }
    }

    fun saveDocument(doc: LyricsDocument, preserveExistingUserOffset: Boolean = true) {
        val now = clockMs()
        synchronized(ioLock) {
            val existingOffset = if (preserveExistingUserOffset) {
                (memoryCache[doc.cacheKey] ?: readFromDisk(doc.cacheKey))?.userOffsetMs ?: 0L
            } else 0L

            val entry = CachedLyricsEntry(
                cacheKey = doc.cacheKey,
                trackTitle = doc.trackTitle,
                trackArtist = doc.trackArtist,
                albumName = doc.albumName,
                durationSec = doc.durationSec,
                mode = doc.mode,
                syncedLines = doc.syncedLines,
                plainLines = doc.plainLines,
                sourceProvider = doc.sourceProvider,
                isInstrumental = doc.isInstrumental,
                isUnavailable = false,
                lrcOffsetMs = doc.lrcOffsetMs,
                userOffsetMs = existingOffset,
                fetchedAtMs = now,
                accessedAtMs = now
            )
            memoryCache[doc.cacheKey] = entry
            writeToDisk(entry)
            pruneDiskIfNeeded()
        }
    }

    fun saveUnavailable(query: LyricsQuery, isInstrumental: Boolean) {
        val now = clockMs()
        synchronized(ioLock) {
            val entry = CachedLyricsEntry(
                cacheKey = query.cacheKeyIdentity,
                trackTitle = query.cleanTitle.ifBlank { query.rawTitle },
                trackArtist = query.cleanArtist.ifBlank { query.rawArtist },
                albumName = query.cleanAlbum,
                durationSec = query.durationSec,
                isInstrumental = isInstrumental,
                isUnavailable = true,
                fetchedAtMs = now,
                accessedAtMs = now
            )
            memoryCache[query.cacheKeyIdentity] = entry
            writeToDisk(entry)
            pruneDiskIfNeeded()
        }
    }

    fun updateUserOffset(cacheKey: String, userOffsetMs: Long): Long {
        val clamped = userOffsetMs.coerceIn(-10_000L, 10_000L)
        synchronized(ioLock) {
            val current = memoryCache[cacheKey] ?: readFromDisk(cacheKey) ?: return clamped
            val updated = current.copy(userOffsetMs = clamped, accessedAtMs = clockMs())
            memoryCache[cacheKey] = updated
            if (!updated.isUnavailable) {
                writeToDisk(updated)
            }
            return clamped
        }
    }

    fun invalidate(cacheKey: String) {
        synchronized(ioLock) {
            memoryCache.remove(cacheKey)
            runCatching { entryFile(cacheKey).delete() }
        }
    }

    fun clearAll(): Long {
        synchronized(ioLock) {
            memoryCache.clear()
            var freed = 0L
            cacheRootDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    freed += file.length()
                    runCatching { file.delete() }
                }
            }
            return freed
        }
    }

    private fun entryFile(cacheKey: String): File {
        val safeName = cacheKey.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            .ifBlank { "default" }
        return File(cacheRootDir, "$safeName.json")
    }

    private fun readFromDisk(cacheKey: String): CachedLyricsEntry? {
        val file = entryFile(cacheKey)
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        return runCatching {
            val raw = file.readText(StandardCharsets.UTF_8)
            gson.fromJson(raw, CachedLyricsEntry::class.java)?.takeIf {
                it.cacheKey.isNotBlank() && (it.isUnavailable || it.syncedLines.isNotEmpty() || it.plainLines.isNotEmpty())
            }
        }.getOrElse {
            runCatching { file.delete() }
            null
        }
    }

    private fun writeToDisk(entry: CachedLyricsEntry) {
        runCatching {
            if (!cacheRootDir.exists()) {
                cacheRootDir.mkdirs()
            }
            val target = entryFile(entry.cacheKey)
            val tmp = File(cacheRootDir, "${target.name}.tmp")
            tmp.writeText(gson.toJson(entry), StandardCharsets.UTF_8)
            if (target.exists()) {
                target.delete()
            }
            if (!tmp.renameTo(target)) {
                target.writeText(gson.toJson(entry), StandardCharsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun pruneDiskIfNeeded() {
        val files = cacheRootDir.listFiles { _, name -> name.endsWith(".json") } ?: return
        if (files.size <= maxDiskEntries) return
        val sortedByAge = files.sortedBy { it.lastModified() }
        val toRemove = files.size - maxDiskEntries
        for (i in 0 until toRemove) {
            runCatching { sortedByAge[i].delete() }
        }
    }

    private fun CachedLyricsEntry.toDocument(): LyricsDocument = LyricsDocument(
        cacheKey = cacheKey,
        trackTitle = trackTitle,
        trackArtist = trackArtist,
        albumName = albumName,
        durationSec = durationSec,
        mode = mode,
        syncedLines = syncedLines,
        plainLines = plainLines,
        sourceProvider = sourceProvider,
        isInstrumental = isInstrumental,
        lrcOffsetMs = lrcOffsetMs,
        fetchedAtMs = fetchedAtMs
    )

    companion object {
        const val MAX_MEMORY_ENTRIES = 64
        const val MAX_DISK_ENTRIES = 400
        const val DEFAULT_FOUND_TTL_MS = 30L * 24L * 60L * 60L * 1000L // 30 days
        const val DEFAULT_UNAVAILABLE_TTL_MS = 24L * 60L * 60L * 1000L // 24 hours
    }
}
