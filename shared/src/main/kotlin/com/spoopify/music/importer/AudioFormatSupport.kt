package com.spoopify.music.importer

import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets

/**
 * Defines audio formats genuinely supported by Android Media3 / ExoPlayer
 * and validates magic bytes to reject HTML/XML/JSON error payloads (adapted from Jukebox+ AudioMetadataParser).
 */
object AudioFormatSupport {

    val SUPPORTED_EXTENSIONS = setOf("mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "3gp")

    val SUPPORTED_MIME_TYPES = arrayOf(
        "audio/mpeg",
        "audio/mp3",
        "audio/flac",
        "audio/x-flac",
        "audio/wav",
        "audio/x-wav",
        "audio/aac",
        "audio/mp4",
        "audio/m4a",
        "audio/x-m4a",
        "audio/ogg",
        "application/ogg",
        "audio/opus",
        "audio/3gpp",
        "audio/amr-wb"
    )

    fun isSupportedExtension(fileNameOrPath: String): Boolean {
        val ext = fileNameOrPath.substringAfterLast('.', "").lowercase()
        return ext in SUPPORTED_EXTENSIONS
    }

    fun isSupportedMimeType(mimeType: String?): Boolean {
        if (mimeType.isNullOrBlank()) return false
        val lower = mimeType.lowercase().substringBefore(';').trim()
        return lower in SUPPORTED_MIME_TYPES || lower.startsWith("audio/")
    }

    fun inferExtensionFromMimeOrUrl(mimeType: String?, urlOrName: String): String {
        val cleanPath = urlOrName.substringBefore('?').substringBefore('#').lowercase()
        for (ext in SUPPORTED_EXTENSIONS) {
            if (cleanPath.endsWith(".$ext")) return ext
        }
        val mime = mimeType?.lowercase().orEmpty()
        return when {
            mime.contains("flac") -> "flac"
            mime.contains("wav") -> "wav"
            mime.contains("ogg") -> "ogg"
            mime.contains("opus") -> "opus"
            mime.contains("aac") -> "aac"
            mime.contains("mp4") || mime.contains("m4a") -> "m4a"
            else -> "mp3"
        }
    }

    fun isValidAudioHeader(header: ByteArray, length: Int): Boolean {
        if (length < 12) return false

        val prefix = String(header, 0, minOf(length, 256), StandardCharsets.ISO_8859_1)
            .trimStart()
            .lowercase()
        if (prefix.startsWith("<!doc") ||
            prefix.startsWith("<html") ||
            prefix.startsWith("<?xml") ||
            prefix.startsWith("<body") ||
            prefix.startsWith("{\"") ||
            prefix.startsWith("[{\"")
        ) {
            return false
        }

        // MP3 ID3v2
        if (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
            return true
        }
        // FLAC ("fLaC")
        if (header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
        ) {
            return true
        }
        // OGG / Opus ("OggS")
        if (header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte()
        ) {
            return true
        }
        // WAV ("RIFF....WAVE")
        if (header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'A'.code.toByte() &&
            header[10] == 'V'.code.toByte() && header[11] == 'E'.code.toByte()
        ) {
            return true
        }
        // M4A / MP4 ("....ftyp")
        if (header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        ) {
            return true
        }
        // Reject common image / HTML error payloads before scanning for MPEG/ADTS sync words
        if (length >= 3 &&
            (header[0].toInt() and 0xFF) == 0xFF &&
            (header[1].toInt() and 0xFF) == 0xD8 &&
            (header[2].toInt() and 0xFF) == 0xFF
        ) {
            return false
        }
        if (length >= 4 &&
            (header[0].toInt() and 0xFF) == 0x89 &&
            header[1] == 'P'.code.toByte() &&
            header[2] == 'N'.code.toByte() &&
            header[3] == 'G'.code.toByte()
        ) {
            return false
        }
        // MP3 (validated MPEG audio frame header) or AAC ADTS sync frame (0xFFFx, layer == 0, valid sample rate idx)
        val scanLimit = minOf(length - 3, 2048)
        for (i in 0 until scanLimit) {
            val b0 = header[i].toInt() and 0xFF
            if (b0 != 0xFF) continue
            val b1 = header[i + 1].toInt() and 0xFF
            val b2 = header[i + 2].toInt() and 0xFF
            val b3 = header[i + 3].toInt() and 0xFF
            if (com.spoopify.music.audio.Mp3FrameValidator.isValidMpegFrameHeader(b0, b1, b2)) {
                return true
            }
            // ADTS syncword 0xFFF (12 bits) + layer bits (bits 2..1 of b1) must be 00, sampling freq idx < 13
            if ((b1 and 0xF6) == 0xF0) {
                val sampleIdx = (b2 ushr 2) and 0x0F
                val channelCfg = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
                if (sampleIdx < 13 && channelCfg in 1..7) {
                    return true
                }
            }
        }
        return false
    }

    fun isValidAudioFile(file: File): Boolean {
        if (!file.exists() || !file.canRead() || file.length() < 32L) return false
        return try {
            FileInputStream(file).use { input ->
                val buf = ByteArray(4096)
                val read = input.read(buf)
                isValidAudioHeader(buf, read)
            }
        } catch (_: Exception) {
            false
        }
    }
}
