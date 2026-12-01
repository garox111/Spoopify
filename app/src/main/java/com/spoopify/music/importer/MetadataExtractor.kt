package com.spoopify.music.importer

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class ExtractedAudioMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String,
    val trackNumber: Int,
    val durationMs: Long,
    val mimeType: String,
    val artworkBytes: ByteArray?,
    val replayGainDb: Float?
)

/**
 * Hybrid audio metadata extractor combining Android's MediaMetadataRetriever
 * with binary fallback parsing (ID3v2 / Vorbis comments / filename heuristics)
 * adapted from Jukebox+'s AudioMetadataParser.
 */
object MetadataExtractor {

    fun extractFromFile(file: File, originalFileName: String = file.name): ExtractedAudioMetadata {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var genre: String? = null
        var trackNumber = 0
        var durationMs = 0L
        var mimeType = ""
        var artworkBytes: ByteArray? = null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            albumArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
            mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            trackNumber = parseTrackNumber(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            )
            artworkBytes = retriever.embeddedPicture
        } catch (_: Exception) {
            // Fallback below
        } finally {
            runCatching { retriever.release() }
        }

        // Binary fallback for ID3v2 / OGG / FLAC when MediaMetadataRetriever misses tags
        val binary = parseBinaryFallback(file)
        if (title.isNullOrBlank()) title = binary.title
        if (artist.isNullOrBlank()) artist = binary.artist
        if (album.isNullOrBlank()) album = binary.album
        if (artworkBytes == null) artworkBytes = binary.artworkBytes
        if (durationMs <= 0L) durationMs = binary.durationMs

        // Filename fallback heuristic ("Artist - Title.mp3") from Jukebox+
        val resolved = applyFilenameFallback(
            title = title,
            artist = artist,
            album = album,
            fileName = originalFileName
        )

        return ExtractedAudioMetadata(
            title = resolved.first,
            artist = resolved.second,
            album = resolved.third,
            albumArtist = albumArtist?.trim().orEmpty(),
            genre = genre?.trim().orEmpty(),
            trackNumber = trackNumber,
            durationMs = durationMs.coerceAtLeast(0L),
            mimeType = mimeType.ifBlank { "audio/${AudioFormatSupport.inferExtensionFromMimeOrUrl(null, originalFileName)}" },
            artworkBytes = artworkBytes,
            replayGainDb = binary.replayGainDb
        )
    }

    fun extractFromUri(context: Context, uri: Uri, displayName: String): ExtractedAudioMetadata {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var genre: String? = null
        var trackNumber = 0
        var durationMs = 0L
        var mimeType = context.contentResolver.getType(uri).orEmpty()
        var artworkBytes: ByteArray? = null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            albumArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
            if (mimeType.isBlank()) {
                mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            }
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            trackNumber = parseTrackNumber(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            )
            artworkBytes = retriever.embeddedPicture
        } catch (_: Exception) {
        } finally {
            runCatching { retriever.release() }
        }

        val resolved = applyFilenameFallback(title, artist, album, displayName)
        return ExtractedAudioMetadata(
            title = resolved.first,
            artist = resolved.second,
            album = resolved.third,
            albumArtist = albumArtist?.trim().orEmpty(),
            genre = genre?.trim().orEmpty(),
            trackNumber = trackNumber,
            durationMs = durationMs.coerceAtLeast(0L),
            mimeType = mimeType,
            artworkBytes = artworkBytes,
            replayGainDb = null
        )
    }

    fun applyFilenameFallback(
        title: String?,
        artist: String?,
        album: String?,
        fileName: String
    ): Triple<String, String, String> {
        var resolvedTitle = title?.trim().orEmpty()
        var resolvedArtist = artist?.trim().orEmpty()
        val resolvedAlbum = album?.trim().orEmpty().ifBlank { "Single" }

        if (resolvedTitle.isBlank()) {
            val baseName = fileName.substringBeforeLast('.').trim()
            if (baseName.contains(" - ")) {
                val parts = baseName.split(" - ", limit = 2)
                if (resolvedArtist.isBlank()) {
                    resolvedArtist = parts[0].trim()
                }
                resolvedTitle = parts[1].trim()
            } else {
                resolvedTitle = baseName.replace('_', ' ').trim().ifBlank { "Unknown Track" }
            }
        }
        if (resolvedArtist.isBlank()) {
            resolvedArtist = "Unknown Artist"
        }
        return Triple(resolvedTitle, resolvedArtist, resolvedAlbum)
    }

    fun computeSha256(file: File): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(16384)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    digest.update(buf, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseTrackNumber(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        return raw.substringBefore('/').trim().toIntOrNull() ?: 0
    }

    private data class BinaryMeta(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val durationMs: Long = 0L,
        val artworkBytes: ByteArray? = null,
        val replayGainDb: Float? = null
    )

    private fun parseBinaryFallback(file: File): BinaryMeta {
        return try {
            FileInputStream(file).use { input ->
                val head = ByteArray(minOf(file.length(), 65536L).toInt())
                val read = input.read(head)
                if (read < 10) return BinaryMeta()

                var replayGain: Float? = null
                val iso = String(head, 0, read, StandardCharsets.ISO_8859_1)
                val rgIdx = iso.indexOf("REPLAYGAIN_TRACK_GAIN=", ignoreCase = true)
                if (rgIdx >= 0) {
                    val tail = iso.substring(rgIdx + 22, minOf(iso.length, rgIdx + 40))
                    val numStr = tail.takeWhile { it.isDigit() || it == '-' || it == '+' || it == '.' }
                    replayGain = numStr.toFloatOrNull()
                }

                // ID3v2 quick scan if present
                if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                    val version = head[3].toInt()
                    val tagSize = ((head[6].toInt() and 0x7F) shl 21) or
                        ((head[7].toInt() and 0x7F) shl 14) or
                        ((head[8].toInt() and 0x7F) shl 7) or
                        (head[9].toInt() and 0x7F)
                    var title: String? = null
                    var artist: String? = null
                    var album: String? = null
                    var offset = 10
                    val limit = minOf(read, 10 + tagSize)
                    while (offset + 10 < limit) {
                        val frameId = String(head, offset, 4, StandardCharsets.ISO_8859_1)
                        if (frameId[0].code == 0) break
                        val frameSize = if (version >= 4) {
                            ((head[offset + 4].toInt() and 0x7F) shl 21) or
                                ((head[offset + 5].toInt() and 0x7F) shl 14) or
                                ((head[offset + 6].toInt() and 0x7F) shl 7) or
                                (head[offset + 7].toInt() and 0x7F)
                        } else {
                            ((head[offset + 4].toInt() and 0xFF) shl 24) or
                                ((head[offset + 5].toInt() and 0xFF) shl 16) or
                                ((head[offset + 6].toInt() and 0xFF) shl 8) or
                                (head[offset + 7].toInt() and 0xFF)
                        }
                        if (frameSize <= 0 || offset + 10 + frameSize > limit) break
                        val dataOffset = offset + 10
                        when (frameId) {
                            "TIT2" -> title = decodeId3Text(head, dataOffset, frameSize)
                            "TPE1" -> artist = decodeId3Text(head, dataOffset, frameSize)
                            "TALB" -> album = decodeId3Text(head, dataOffset, frameSize)
                        }
                        offset += 10 + frameSize
                    }
                    return BinaryMeta(title = title, artist = artist, album = album, replayGainDb = replayGain)
                }

                // Vorbis comment quick scan (OGG/FLAC)
                val title = extractVorbisTag(head, read, iso, "TITLE=")
                val artist = extractVorbisTag(head, read, iso, "ARTIST=")
                val album = extractVorbisTag(head, read, iso, "ALBUM=")
                BinaryMeta(title = title, artist = artist, album = album, replayGainDb = replayGain)
            }
        } catch (_: Exception) {
            BinaryMeta()
        }
    }

    private fun extractVorbisTag(raw: ByteArray, read: Int, iso: String, key: String): String? {
        val idx = iso.indexOf(key, ignoreCase = true)
        if (idx < 0) return null
        val start = idx + key.length
        var end = start
        while (end < read && (raw[end].toInt() and 0xFF) >= 32) {
            end++
        }
        return if (end > start) String(raw, start, end - start, StandardCharsets.UTF_8).trim() else null
    }

    private fun decodeId3Text(data: ByteArray, offset: Int, length: Int): String {
        if (length <= 1) return ""
        val enc = data[offset].toInt()
        val charset = when (enc) {
            1 -> StandardCharsets.UTF_16
            2 -> StandardCharsets.UTF_16BE
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return String(data, offset + 1, length - 1, charset).replace("\u0000", "").trim()
    }
}
