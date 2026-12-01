package com.spoopify.music

import com.spoopify.music.importer.AudioFormatSupport
import com.spoopify.music.importer.MetadataExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AudioFormatAndMetadataTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `supported extensions and mime inference match implemented Media3 formats`() {
        listOf("song.mp3", "track.FLAC", "clip.wav", "audio.aac", "m4a_file.m4a", "vorbis.ogg", "voice.opus")
            .forEach { assertTrue("Expected supported: $it", AudioFormatSupport.isSupportedExtension(it)) }

        assertFalse(AudioFormatSupport.isSupportedExtension("page.html"))
        assertFalse(AudioFormatSupport.isSupportedExtension("video.mkv"))

        assertEquals("flac", AudioFormatSupport.inferExtensionFromMimeOrUrl("audio/flac", "https://cdn.example.com/stream"))
        assertEquals("ogg", AudioFormatSupport.inferExtensionFromMimeOrUrl(null, "https://cdn.example.com/a.ogg?token=1"))
    }

    @Test
    fun `audio header validation rejects HTML and JSON and accepts real headers`() {
        val htmlFile: File = tempFolder.newFile("error_page.mp3")
        htmlFile.writeText("<!DOCTYPE html><html><body>Not found</body></html>")
        assertFalse(AudioFormatSupport.isValidAudioFile(htmlFile))

        val jsonFile: File = tempFolder.newFile("api_error.mp3")
        jsonFile.writeText("""{"error":"forbidden"}""")
        assertFalse(AudioFormatSupport.isValidAudioFile(jsonFile))

        val mp3File: File = tempFolder.newFile("valid.mp3")
        val mp3 = ByteArray(128).apply {
            this[0] = 'I'.code.toByte(); this[1] = 'D'.code.toByte(); this[2] = '3'.code.toByte()
        }
        mp3File.writeBytes(mp3)
        assertTrue(AudioFormatSupport.isValidAudioFile(mp3File))

        val flacFile: File = tempFolder.newFile("valid.flac")
        val flac = ByteArray(128).apply {
            this[0] = 'f'.code.toByte(); this[1] = 'L'.code.toByte()
            this[2] = 'a'.code.toByte(); this[3] = 'C'.code.toByte()
        }
        flacFile.writeBytes(flac)
        assertTrue(AudioFormatSupport.isValidAudioFile(flacFile))

        val oggFile: File = tempFolder.newFile("valid.ogg")
        val ogg = ByteArray(128).apply {
            this[0] = 'O'.code.toByte(); this[1] = 'g'.code.toByte()
            this[2] = 'g'.code.toByte(); this[3] = 'S'.code.toByte()
        }
        oggFile.writeBytes(ogg)
        assertTrue(AudioFormatSupport.isValidAudioFile(oggFile))

        val wavFile: File = tempFolder.newFile("valid.wav")
        val wav = ByteArray(128).apply {
            this[0] = 'R'.code.toByte(); this[1] = 'I'.code.toByte(); this[2] = 'F'.code.toByte(); this[3] = 'F'.code.toByte()
            this[8] = 'W'.code.toByte(); this[9] = 'A'.code.toByte(); this[10] = 'V'.code.toByte(); this[11] = 'E'.code.toByte()
        }
        wavFile.writeBytes(wav)
        assertTrue(AudioFormatSupport.isValidAudioFile(wavFile))
    }

    @Test
    fun `filename fallback parses Artist - Title cleanly`() {
        val (title, artist, album) = MetadataExtractor.applyFilenameFallback(
            title = null,
            artist = null,
            album = null,
            fileName = "Daft Punk - Harder Better Faster Stronger.mp3"
        )
        assertEquals("Harder Better Faster Stronger", title)
        assertEquals("Daft Punk", artist)
        assertEquals("Single", album)

        val (title2, artist2, _) = MetadataExtractor.applyFilenameFallback(
            title = "",
            artist = "",
            album = "My Album",
            fileName = "Midnight_City.ogg"
        )
        assertEquals("Midnight City", title2)
        assertEquals("Unknown Artist", artist2)
    }
}
