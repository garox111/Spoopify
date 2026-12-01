package com.spoopify.music

import com.spoopify.music.importer.ExternalMetadataResolver
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalMetadataResolverTest {

    @Test
    fun `isSpotifyUrl accurately identifies open spotify links`() {
        val resolver = ExternalMetadataResolver()
        assertTrue(resolver.isSpotifyUrl("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"))
        assertTrue(resolver.isSpotifyUrl("  http://open.spotify.com/album/12345  "))
        assertFalse(resolver.isSpotifyUrl("https://example.com/song.mp3"))
    }

    @Test
    fun `resolveSpotifyOEmbed parses public oEmbed JSON metadata cleanly`() = runTest {
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val json = """
                    {
                      "title": "Never Gonna Give You Up",
                      "provider_name": "Spotify",
                      "thumbnail_url": "https://i.scdn.co/image/test"
                    }
                """.trimIndent()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val resolver = ExternalMetadataResolver(fakeClient)
        val result = resolver.resolveSpotifyOEmbed("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC")
        assertTrue(result.isSuccess)
        val meta = result.getOrThrow()
        assertEquals("Never Gonna Give You Up", meta.title)
        assertEquals("Spotify", meta.artist)
        assertEquals("Track", meta.contentType)
    }

    @Test
    fun `resolveSpotifyOEmbed rejects non-spotify URLs`() = runTest {
        val resolver = ExternalMetadataResolver()
        val result = resolver.resolveSpotifyOEmbed("https://example.com/track.mp3")
        assertTrue(result.isFailure)
    }
}
