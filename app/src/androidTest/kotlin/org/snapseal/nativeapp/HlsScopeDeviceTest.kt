package org.snapseal.nativeapp

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class HlsScopeDeviceTest {
    @Test fun selectedRenditionImportsOnlyItsParentInMedia3() {
        val url = "https://cdn.example.org/item/video.m3u8?v=2"
        val plain = Source(url, mapOf("Accept" to "*/*"), "m3u8_native")
        assertEquals(url, plain.playbackAddress())
        val variant = plain.copy(hlsVariables = mapOf("episode" to "capitulo-5"))
        val local = Uri.parse(variant.playbackAddress())
        assertEquals("data", local.scheme)
        val source = DefaultDataSource.Factory(InstrumentationRegistry.getInstrumentation().targetContext)
            .createDataSource()
        val manifest = DataSourceInputStream(source, DataSpec(local)).use {
            HlsPlaylistParser().parse(local, it) as HlsMultivariantPlaylist
        }
        val actual = manifest.variants.single().url
        assertEquals(url, actual.toString())
        assertEquals(variant.hlsVariables, manifest.variableDefinitions)
        val segment = "{\$episode}/chunk.ts"
        val leaf = """
            #EXTM3U
            #EXT-X-VERSION:8
            #EXT-X-DEFINE:IMPORT="episode"
            #EXT-X-TARGETDURATION:4
            #EXTINF:4,
            $segment
            #EXT-X-ENDLIST
        """.trimIndent()
        val playlist = HlsPlaylistParser(manifest, null).parse(actual, leaf.byteInputStream()) as HlsMediaPlaylist
        val parsed = parseNativeHls(leaf, url, variant.hlsVariables).parts.single().url
        assertEquals("https://cdn.example.org/item/capitulo-5/chunk.ts", parsed)
        assertEquals(parsed, java.net.URI(url).resolve(playlist.segments.single().url).toString())
        assertTrue(playlist.hasEndTag)
    }
}
