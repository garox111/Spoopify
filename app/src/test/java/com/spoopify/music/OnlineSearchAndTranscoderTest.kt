package com.spoopify.music

import android.media.MediaFormat
import android.os.Build
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.importer.AudioFormatSupport
import com.spoopify.music.importer.AudioTranscoder
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.PcmProcessor
import com.spoopify.music.importer.TrackMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineSearchAndTranscoderTest {

    @Test
    fun `parseAudiusSearchJson extracts streamable tracks with artwork and duration`() {
        val sampleJson = """
            {
              "data": [
                {
                  "id": "abc123",
                  "title": "Neon Horizon",
                  "duration": 205,
                  "is_streamable": true,
                  "permalink": "/synth/neon-horizon",
                  "user": { "name": "SynthWave" },
                  "artwork": { "480x480": "https://cdn.audius.co/art.jpg" }
                },
                {
                  "id": "skip99",
                  "title": "Locked Track",
                  "duration": 100,
                  "is_streamable": false,
                  "user": { "name": "Nobody" }
                }
              ]
            }
        """.trimIndent()

        val results = OnlineMusicSearchService.parseAudiusSearchJson(sampleJson, "https://dn1.audius.co", 10)
        assertEquals(1, results.size)
        val first = results.first()
        assertEquals("audius_abc123", first.id)
        assertEquals("Neon Horizon", first.title)
        assertEquals("SynthWave", first.artist)
        assertEquals(205_000L, first.durationMs)
        assertEquals("https://dn1.audius.co/v1/tracks/abc123/stream?app_name=Spoopify", first.streamUrl)
        assertEquals(OnlineSearchEngine.AUDIUS, first.sourceEngine)
    }

    @Test
    fun `parseArchiveMetadataJson resolves mp3 stream and duration`() {
        val searchJson = """
            {
              "response": {
                "docs": [
                  { "identifier": "test_audio_item", "title": "Public Domain Etude", "creator": ["Classic Performer"] }
                ]
              }
            }
        """.trimIndent()
        val stubs = OnlineMusicSearchService.parseArchiveAdvancedSearchJson(searchJson)
        assertEquals(1, stubs.size)

        val metaJson = """
            {
              "files": [
                { "name": "etude_meta.xml" },
                { "name": "01 Etude.mp3", "length": "03:15" }
              ]
            }
        """.trimIndent()
        val resolved = OnlineMusicSearchService.parseArchiveMetadataJson(stubs.first(), metaJson)
        assertNotNull(resolved)
        assertEquals("Public Domain Etude", resolved?.title)
        assertEquals("Classic Performer", resolved?.artist)
        assertEquals(195_000L, resolved?.durationMs)
        assertTrue(resolved?.streamUrl?.contains("archive.org/download/test_audio_item/01%20Etude.mp3") == true)
    }

    @Test
    fun `PcmProcessor downmixes stereo to mono and resamples cleanly`() {
        // 4 stereo frames (L=1000, R=3000) -> mono should be 2000
        val stereo = shortArrayOf(1000, 3000, -1000, -3000, 500, 500, 0, 0)
        val mono = PcmProcessor.downmixToMono(stereo, stereo.size, channels = 2)
        assertEquals(4, mono.size)
        assertEquals(2000.toShort(), mono[0])
        assertEquals((-2000).toShort(), mono[1])
        assertEquals(500.toShort(), mono[2])

        // Resample 44100 samples (1 second at 44.1 kHz) -> 16000 samples (1 second at 16 kHz)
        val oneSec = ShortArray(44_100) { 1000 }
        val resampled = PcmProcessor.resampleMono(oneSec, srcRate = 44_100, dstRate = 16_000)
        assertEquals(16_000, resampled.size)
    }

    @Test
    fun `AudioTranscoder selects valid codec specs for 8 to 24 kbps across API levels`() {
        val specs8Api29 = AudioTranscoder.selectCandidateSpecs(AudioQualityProfile.KBPS_8, apiLevel = Build.VERSION_CODES.Q)
        assertTrue(specs8Api29.any { it.mimeType == MediaFormat.MIMETYPE_AUDIO_OPUS && it.bitrateBps == 8_000 })
        assertTrue(specs8Api29.any { it.mimeType == MediaFormat.MIMETYPE_AUDIO_AMR_WB && it.bitrateBps == 8_850 })

        val specs8Api26 = AudioTranscoder.selectCandidateSpecs(AudioQualityProfile.KBPS_8, apiLevel = Build.VERSION_CODES.O)
        assertTrue(specs8Api26.none { it.mimeType == MediaFormat.MIMETYPE_AUDIO_OPUS })
        assertTrue(specs8Api26.any { it.mimeType == MediaFormat.MIMETYPE_AUDIO_AMR_WB })

        val specs24Api26 = AudioTranscoder.selectCandidateSpecs(AudioQualityProfile.KBPS_24, apiLevel = Build.VERSION_CODES.O)
        assertTrue(specs24Api26.any { it.mimeType == MediaFormat.MIMETYPE_AUDIO_AAC && it.bitrateBps == 24_000 && it.channels == 1 })
        assertTrue(AudioFormatSupport.isSupportedExtension("compressed.3gp"))
    }

    @Test
    fun `parseItunesSearchJson and TrackMatcher resolve metadata and match open streams`() {
        val itunesJson = """
            {
              "resultCount": 1,
              "results": [
                {
                  "trackId": 999,
                  "trackName": "Midnight City",
                  "artistName": "M83",
                  "collectionName": "Hurry Up, We're Dreaming",
                  "trackTimeMillis": 243000,
                  "previewUrl": "https://audio-ssl.itunes.apple.com/preview.m4a",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/100x100bb.jpg"
                }
              ]
            }
        """.trimIndent()
        val catalog = OnlineMusicSearchService.parseItunesSearchJson(itunesJson, 5)
        assertEquals(1, catalog.size)
        val item = catalog.first()
        assertEquals("Midnight City", item.title)
        assertEquals("M83", item.artist)
        assertEquals(StreamKind.PREVIEW_30S, item.streamKind)
        assertEquals("https://is1-ssl.mzstatic.com/image/600x600bb.jpg", item.artworkUrl)

        assertEquals("M83 - Midnight City", TrackMatcher.buildSearchQuery("M83", "Midnight City"))
        assertEquals("Midnight City", TrackMatcher.buildSearchQuery("Spotify", "Midnight City"))

        val candidates = listOf(
            OnlineSearchResult(
                id = "audius_1",
                title = "Midnight City (Official Audio)",
                artist = "M83",
                album = "Audius",
                durationMs = 242_000L,
                streamUrl = "https://dn1.audius.co/stream",
                sourceEngine = OnlineSearchEngine.AUDIUS,
                streamKind = StreamKind.FULL_OPEN_STREAM
            ),
            OnlineSearchResult(
                id = "audius_2",
                title = "Unrelated Song",
                artist = "Someone Else",
                album = "Audius",
                durationMs = 180_000L,
                streamUrl = "https://dn1.audius.co/other",
                sourceEngine = OnlineSearchEngine.AUDIUS,
                streamKind = StreamKind.FULL_OPEN_STREAM
            )
        )
        val matched = TrackMatcher.findBestOpenStreamMatch("Midnight City", "M83", 243_000L, candidates)
        assertNotNull(matched)
        assertEquals("audius_1", matched?.id)
    }
}
