package com.spoopify.music.lyrics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Reads local `.lrc` sidecar files located alongside local audio tracks (e.g. `song.mp3` -> `song.lrc`)
 * so user-supplied synchronized or plain lyrics load instantaneously offline.
 */
class LocalSidecarLyricsProvider(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : LyricsProvider {
    override val name: String = "Local LRC"
    override val isRemote: Boolean = false

    override suspend fun fetch(query: LyricsQuery): ProviderOutcome = withContext(ioDispatcher) {
        val path = query.filePath ?: return@withContext ProviderOutcome.NotFound
        if (path.startsWith("http", ignoreCase = true) || path.startsWith("content://", ignoreCase = true)) {
            return@withContext ProviderOutcome.NotFound
        }
        val audioFile = File(path)
        val parent = audioFile.parentFile ?: return@withContext ProviderOutcome.NotFound
        val sidecar = File(parent, "${audioFile.nameWithoutExtension}.lrc")
        if (!sidecar.exists() || !sidecar.isFile || !sidecar.canRead() || sidecar.length() == 0L || sidecar.length() > 512_000L) {
            return@withContext ProviderOutcome.NotFound
        }

        val rawText = runCatching { sidecar.readText(StandardCharsets.UTF_8) }.getOrNull()
            ?: return@withContext ProviderOutcome.NotFound

        val parsed = LrcParser.parseLrc(rawText)
        if (parsed.isValid) {
            return@withContext ProviderOutcome.Found(
                LyricsDocument(
                    cacheKey = query.cacheKeyIdentity,
                    trackTitle = query.cleanTitle.ifBlank { query.rawTitle },
                    trackArtist = query.cleanArtist.ifBlank { query.rawArtist },
                    albumName = query.cleanAlbum,
                    durationSec = query.durationSec,
                    mode = LyricsMode.SYNCED,
                    syncedLines = parsed.lines,
                    plainLines = parsed.lines.map { it.text },
                    sourceProvider = name,
                    lrcOffsetMs = parsed.lrcOffsetMs
                )
            )
        }

        val plainLines = LrcParser.parsePlainTextLines(rawText)
        if (plainLines.any { it.isNotBlank() }) {
            return@withContext ProviderOutcome.Found(
                LyricsDocument(
                    cacheKey = query.cacheKeyIdentity,
                    trackTitle = query.cleanTitle.ifBlank { query.rawTitle },
                    trackArtist = query.cleanArtist.ifBlank { query.rawArtist },
                    albumName = query.cleanAlbum,
                    durationSec = query.durationSec,
                    mode = LyricsMode.PLAIN,
                    syncedLines = emptyList(),
                    plainLines = plainLines,
                    sourceProvider = name
                )
            )
        }

        ProviderOutcome.NotFound
    }
}
