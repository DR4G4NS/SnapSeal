package org.snapseal.nativeapp

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeHlsParserTest {
    private val master = "https://cdn.example.org/show/main.m3u8?signature=first"
    private val choices = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="low",NAME="Other",LANGUAGE="fr",URI="fr.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="stereo",NAME="English",LANGUAGE="en",URI="en.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="stereo",NAME="Español, México",LANGUAGE="es-MX",DEFAULT=YES,CHANNELS="2/JOC",URI="../audio/es.m3u8?tx=1,2"
        #EXT-X-STREAM-INF:BANDWIDTH=1900000,RESOLUTION=1280x720,AUDIO="stereo",CODECS="avc1.4d401f,mp4a.40.2",FRAME-RATE=29.97
        high/720.m3u8?sig=first
        #EXT-X-STREAM-INF:BANDWIDTH=920000,RESOLUTION=640x360,AUDIO="low"
        //video.example.org/360.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=96000,CODECS="mp4a.40.2"
        ?quality=sound
    """.trimIndent()

    @Test fun masterResolvesPublicUrisAndMapsTheDefaultTrackOfEachGroup() {
        val rows = parseNativeHls(choices, master).formats(emptyMap())
        assertEquals(6, rows.size)
        assertEquals(6, rows.map { it.getString("format_id") }.toSet().size)
        assertTrue(rows.all { it.getString("format_id").startsWith("hls-") &&
            it.getString("manifest_url") == master && it.getString("protocol") == "m3u8_native" })
        val high = rows[0]
        assertEquals("https://cdn.example.org/show/high/720.m3u8?sig=first", high.getString("url"))
        assertEquals(1280, high.getInt("width"))
        assertEquals(720, high.getInt("height"))
        assertEquals(29.97, high.getDouble("fps"), 0.01)
        assertEquals("avc1.4d401f", high.getString("vcodec"))
        assertEquals("none", high.getString("acodec"))
        assertEquals("https://video.example.org/360.m3u8", rows[1].getString("url"))
        assertEquals("https://cdn.example.org/show/main.m3u8?quality=sound", rows[2].getString("url"))
        assertEquals("m4a", rows[2].getString("ext"))
        assertEquals(96, rows[2].getInt("abr"))
        val es = rows.single { it.optString("language") == "es-MX" }
        assertEquals("https://cdn.example.org/audio/es.m3u8?tx=1,2", es.getString("url"))
        assertEquals("Español, México", es.getString("format_note"))
        assertEquals("mp4a.40.2", es.getString("acodec"))
        assertEquals(2, es.getInt("audio_channels"))
        assertTrue(es.optBoolean("hls_audio_default"))
        val metadata = Metadata.read(JSONObject().put("title", "Fixture").put("formats", JSONArray(rows)), master, true)
        val selected = metadata.formats.first { it.label.contains("720p") }.selector
        assertEquals(high.getString("format_id") + "+" + es.getString("format_id"), selected)
        val low = metadata.formats.first { it.label.contains("360p") }.selector
        assertTrue(low.endsWith("+" + rows.single { it.optString("language") == "fr" }.getString("format_id")))
    }

    @Test fun changingOnlySignaturesKeepsSelectorsStable() {
        val before = parseNativeHls(choices, master).formats(emptyMap())
        val after = parseNativeHls(choices.replace("first", "next"), master.replace("first", "next")).formats(emptyMap())
        assertEquals(before.map { it.getString("format_id") }, after.map { it.getString("format_id") })
    }

    @Test fun directLeafSupportsRangesDiscontinuityAndExplicitClearMarker() {
        val leaf = parseNativeHls("""
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:124
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:4.5,first
            #EXT-X-BYTERANGE:376@1128
            movie.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:2.5,
            #EXT-X-BYTERANGE:188
            movie.ts
            #EXT-X-ENDLIST
        """.trimIndent(), master)
        assertEquals(124L, leaf.sequence)
        assertEquals(564L, leaf.knownSize)
        assertEquals("bytes=1504-1691", leaf.parts.last().range!!.header)
        val item = leaf.formats(emptyMap()).single()
        assertFalse(item.getBoolean("is_live"))
        assertEquals(7.0, item.getDouble("duration"), 0.001)
        assertEquals(564L, item.getLong("filesize"))
    }

    @Test fun keyDeclarationsAndProtectionSignalsRejectTheWholePlaylist() {
        for (line in listOf(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"leave-alone\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"test\"",
            "#EXT-X-KEY:METHOD=NONE,URI=\"invalid\"",
            "#EXT-X-KEY:",
            "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"unused\"",
            "#EXT-X-DRM:ID=test"
        )) assertThrows(ProtectedMedia::class.java) {
            parseNativeHls("#EXTM3U\n#EXTINF:1,\na.ts\n$line\n#EXT-X-ENDLIST", master)
        }
    }

    @Test fun unsafeResourcesCannotBecomeFormatsOrRequests() {
        for (address in listOf("http://example.org/o", "https://127.0.0.1/s", "https://host.local/h",
            "https://name:secret@example.org/o", "https://example.org/o?access_token=fixture", "file:///data/a")) {
            assertThrows(IOException::class.java) {
                parseNativeHls("#EXTM3U\n#EXTINF:1,\n$address\n#EXT-X-ENDLIST", master)
            }
            assertThrows(IOException::class.java) {
                parseNativeHls("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=90000\n$address", master)
            }
        }
    }

    @Test fun malformedOrIncompleteVodsCannotBeSilentlyShortened() {
        for (rows in listOf(
            "#EXTINF:1,\n#EXT-X-BYTERANGE:11\na.ts",
            "#EXTINF:1,\n#EXT-X-BYTERANGE:11@0\na.ts\n#EXTINF:1,\n#EXT-X-BYTERANGE:22\nb.ts",
            "#EXTINF:1,\n#EXT-X-BYTERANGE:100@9223372036854775805\na.ts",
            "#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:1,\na.m4s\n#EXT-X-MAP:URI=\"different.mp4\"",
            "#EXT-X-GAP\n#EXTINF:1,\nmissing.ts",
            "#EXTINF:1,\ns.ts\n#EXTINF:2,",
            "#EXTINF:NaN,\na.ts",
            "#EXT-X-STREAM-INF:CODECS=\"invalid\na.ts"
        )) assertThrows(IOException::class.java) { parseNativeHls("#EXTM3U\n$rows\n#EXT-X-ENDLIST", master) }
        assertThrows(NativeLimit::class.java) { parseNativeHls("#EXTM3U\n" + "#".repeat(18_000), master) }
    }
}
