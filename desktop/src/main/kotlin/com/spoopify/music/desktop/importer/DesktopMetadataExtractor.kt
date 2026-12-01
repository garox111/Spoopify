package com.spoopify.music.desktop.importer

import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.importer.AudioFormatSupport
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ExtractedMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String?,
    val genre: String,
    val durationMs: Long,
    val bitrate: Int,
    val sampleRate: Int,
    val trackNumber: Int,
    val year: Int?,
    val artworkBytes: ByteArray?,
    val mimeType: String,
    val replayGainDb: Float? = null
)

data class TranscodeResult(
    val outputFile: File,
    val bitrateBps: Int,
    val sampleRateHz: Int,
    val mimeType: String
)

class DesktopMetadataExtractor(
    private val runtime: DesktopMediaRuntime
) {
    fun extractFromFile(file: File, fallbackTitle: String = file.nameWithoutExtension): ExtractedMetadata {
        val (titleFromName, artistFromName) = parseArtistTitleFromFilename(fallbackTitle)
        val mime = guessMimeType(file.name)
        val ffmpeg = runtime.getFfmpegPath() ?: return ExtractedMetadata(
            title = titleFromName,
            artist = artistFromName,
            album = "Single",
            albumArtist = null,
            genre = "",
            durationMs = 0L,
            bitrate = 0,
            sampleRate = 0,
            trackNumber = 0,
            year = null,
            artworkBytes = null,
            mimeType = mime
        )

        var title = ""
        var artist = ""
        var album = ""
        var albumArtist: String? = null
        var genre = ""
        var durationMs = 0L
        var bitrateBps = 0
        var sampleRateHz = 0
        var trackNum = 0
        var year: Int? = null
        var replayGainDb: Float? = null

        val stderrLines = runCatching {
            val pb = ProcessBuilder(ffmpeg, "-hide_banner", "-i", file.absolutePath)
            pb.redirectErrorStream(false)
            val proc = pb.start()
            val errText = proc.errorStream.bufferedReader().readText()
            proc.waitFor(8, TimeUnit.SECONDS)
            proc.destroyForcibly()
            errText.lines()
        }.getOrDefault(emptyList())

        var inMetadataBlock = false
        for (rawLine in stderrLines) {
            val trimmed = rawLine.trim()
            if (trimmed.equals("Metadata:", ignoreCase = true)) {
                inMetadataBlock = true
                continue
            }
            if (trimmed.startsWith("Duration:")) {
                inMetadataBlock = false
                durationMs = parseFfmpegDurationMs(trimmed)
                val brMatch = Regex("""bitrate:\s*(\d+)\s*kb/s""", RegexOption.IGNORE_CASE).find(trimmed)
                if (brMatch != null) {
                    bitrateBps = (brMatch.groupValues[1].toIntOrNull() ?: 0) * 1000
                }
                continue
            }
            if (trimmed.startsWith("Stream #")) {
                inMetadataBlock = false
                if (trimmed.contains("Audio:", ignoreCase = true)) {
                    val srMatch = Regex("""(\d+)\s*Hz""", RegexOption.IGNORE_CASE).find(trimmed)
                    if (srMatch != null && sampleRateHz == 0) {
                        sampleRateHz = srMatch.groupValues[1].toIntOrNull() ?: 0
                    }
                    if (bitrateBps == 0) {
                        val sbr = Regex("""(\d+)\s*kb/s""", RegexOption.IGNORE_CASE).find(trimmed)
                        if (sbr != null) bitrateBps = (sbr.groupValues[1].toIntOrNull() ?: 0) * 1000
                    }
                }
                continue
            }
            if (inMetadataBlock && ':' in trimmed) {
                val key = trimmed.substringBefore(':').trim().lowercase()
                val value = trimmed.substringAfter(':').trim()
                if (value.isBlank()) continue
                when (key) {
                    "title" -> if (title.isBlank()) title = value
                    "artist" -> if (artist.isBlank()) artist = value
                    "album" -> if (album.isBlank()) album = value
                    "album_artist", "albumartist" -> if (albumArtist.isNullOrBlank()) albumArtist = value
                    "genre" -> if (genre.isBlank()) genre = value
                    "track" -> if (trackNum == 0) trackNum = value.substringBefore('/').trim().toIntOrNull() ?: 0
                    "date", "year" -> if (year == null) year = value.take(4).toIntOrNull()
                    "replaygain_track_gain" -> {
                        if (replayGainDb == null) {
                            replayGainDb = Regex("""([-+]?\d+(?:\.\d+)?)""").find(value)?.groupValues?.get(1)?.toFloatOrNull()
                        }
                    }
                }
            }
        }

        val artworkBytes = extractEmbeddedArtwork(ffmpeg, file)

        return ExtractedMetadata(
            title = title.ifBlank { titleFromName },
            artist = artist.ifBlank { artistFromName },
            album = album.ifBlank { "Single" },
            albumArtist = albumArtist?.takeIf { it.isNotBlank() },
            genre = genre,
            durationMs = durationMs,
            bitrate = bitrateBps,
            sampleRate = sampleRateHz,
            trackNumber = trackNum,
            year = year,
            artworkBytes = artworkBytes,
            mimeType = mime,
            replayGainDb = replayGainDb
        )
    }

    fun transcodeToLowBitrate(
        inputFile: File,
        outputDir: File,
        trackId: String,
        targetProfile: AudioQualityProfile
    ): TranscodeResult {
        if (!targetProfile.isLowBitrate) {
            throw IllegalArgumentException("AudioQualityProfile ${targetProfile.name} is not a low-bitrate profile")
        }
        val ffmpeg = runtime.getFfmpegPath()
            ?: throw IllegalStateException("FFmpeg is not ready for audio compression.")
        outputDir.mkdirs()
        val bitrateKbps = (targetProfile.bitrateBps / 1000).coerceAtLeast(8)
        val sr = targetProfile.targetSampleRateHz.coerceAtLeast(8000)

        // Transcode uniformly to compact mono MP3 so Desktop & all players seek reliably
        val outFile = File(outputDir, "${trackId}_${bitrateKbps}k.mp3")
        val tmpFile = File(outputDir, "${trackId}_${bitrateKbps}k_${UUID.randomUUID().toString().take(6)}.tmp.mp3")
        if (tmpFile.exists()) tmpFile.delete()

        val cmd = listOf(
            ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
            "-i", inputFile.absolutePath,
            "-vn",
            "-ac", "1",
            "-ar", sr.toString(),
            "-c:a", "libmp3lame",
            "-b:a", "${bitrateKbps}k",
            "-f", "mp3",
            tmpFile.absolutePath
        )
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val logText = proc.inputStream.bufferedReader().readText()
        val finished = proc.waitFor(120, TimeUnit.SECONDS)
        if (!finished || proc.exitValue() != 0 || !tmpFile.exists() || tmpFile.length() < 512L) {
            proc.destroyForcibly()
            runCatching { tmpFile.delete() }
            throw IllegalStateException("Compression to ${targetProfile.displayName} failed: ${logText.take(240)}")
        }
        if (outFile.exists()) outFile.delete()
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            tmpFile.delete()
        }
        return TranscodeResult(
            outputFile = outFile,
            bitrateBps = targetProfile.bitrateBps,
            sampleRateHz = sr,
            mimeType = "audio/mpeg"
        )
    }

    private fun extractEmbeddedArtwork(ffmpeg: String, audioFile: File): ByteArray? {
        val tmp = runCatching { File.createTempFile("spoop_art_", ".jpg") }.getOrNull() ?: return null
        return try {
            val pb = ProcessBuilder(
                ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
                "-i", audioFile.absolutePath,
                "-an", "-vcodec", "mjpeg", "-frames:v", "1",
                tmp.absolutePath
            )
            val proc = pb.start()
            val ok = proc.waitFor(6, TimeUnit.SECONDS)
            if (!ok || proc.exitValue() != 0 || !tmp.exists() || tmp.length() < 128L) {
                proc.destroyForcibly()
                null
            } else {
                tmp.readBytes()
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }

    companion object {
        fun computeSha256(file: File): String {
            return runCatching {
                val digest = MessageDigest.getInstance("SHA-256")
                FileInputStream(file).use { fis ->
                    val buf = ByteArray(16 * 1024)
                    var read: Int
                    while (fis.read(buf).also { read = it } != -1) {
                        digest.update(buf, 0, read)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }.getOrDefault("")
        }

        private fun parseArtistTitleFromFilename(name: String): Pair<String, String> {
            val clean = name.substringBeforeLast('.').replace('_', ' ').trim()
            val sepIdx = clean.indexOf(" - ")
            return if (sepIdx in 1 until clean.lastIndex) {
                val artist = clean.substring(0, sepIdx).trim().ifBlank { "Unknown Artist" }
                val title = clean.substring(sepIdx + 3).trim().ifBlank { clean }
                title to artist
            } else {
                clean.ifBlank { "Unknown Track" } to "Unknown Artist"
            }
        }

        private fun guessMimeType(fileName: String): String {
            return when (fileName.substringAfterLast('.', "").lowercase()) {
                "mp3" -> "audio/mpeg"
                "flac" -> "audio/flac"
                "wav" -> "audio/wav"
                "aac" -> "audio/aac"
                "m4a", "mp4" -> "audio/mp4"
                "ogg" -> "audio/ogg"
                "opus" -> "audio/opus"
                "webm" -> "audio/webm"
                else -> "audio/mpeg"
            }
        }

        private fun parseFfmpegDurationMs(line: String): Long {
            val m = Regex("""Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)""").find(line) ?: return 0L
            val hours = m.groupValues[1].toLongOrNull() ?: 0L
            val mins = m.groupValues[2].toLongOrNull() ?: 0L
            val secs = m.groupValues[3].toDoubleOrNull() ?: 0.0
            return ((hours * 3600L + mins * 60L) * 1000L + (secs * 1000.0).toLong()).coerceAtLeast(0L)
        }
    }
}
