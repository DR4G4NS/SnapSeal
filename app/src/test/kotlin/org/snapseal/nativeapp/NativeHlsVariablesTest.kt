package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeHlsVariablesTest {
    private val root = "https://media.example.org/shows/"
    private val master = root + "top.m3u8?lang=es%2DMX"
    private val path = "{\$base}"
    private val code = "{\$lang}"
    private val top = """
        #EXTM3U
        #EXT-X-DEFINE:NAME="base",VALUE="episode"
        #EXT-X-DEFINE:QUERYPARAM="lang"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-$code",NAME="Main, $code",LANGUAGE="$code",URI="$path/$code.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="txt",NAME="Text, $code",LANGUAGE="$code",URI="$path/cc.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1100000,RESOLUTION=1280x720,AUDIO="audio-$code",SUBTITLES="txt",CODECS="avc1.4d401f,mp4a.40.2"
        $path/high.m3u8
    """.trimIndent()
    private fun leaf(extra: String, part: String = "$path/piece.ts") =
        "#EXTM3U\n$extra\n#EXTINF:3,\n$part\n#EXT-X-ENDLIST"

    @Test fun masterScopeSurvivesTheChooserForVideoAudioAndText(): Unit = runBlocking {
        val rows = parseNativeHls(top, master).formats(emptyMap())
        val media = Metadata.read(JSONObject().put("title", "Example").put("formats", JSONArray(rows)), master, true)
        val streams = media.variants.single().streams
        assertEquals(listOf("episode/high.m3u8", "episode/es-MX.m3u8"), streams.map { it.url.removePrefix(root) })
        val expected = mapOf("base" to "episode", "lang" to "es-MX")
        for (source in streams) {
            assertEquals(expected, source.hlsVariables)
            assertTrue(source.headers.isEmpty())
            assertFalse(source.url.contains("lang="))
        }
        val captions = media.subtitles.single()
        assertEquals(expected, captions.hlsVariables)
        assertEquals("es-MX", captions.language)
        val seen = mutableListOf<String>()
        val rendered = captions.manifestVtt { url, _, headers ->
            assertTrue(headers.isEmpty())
            seen += url
            when (url) {
                root + "episode/cc.m3u8" -> leaf("#EXT-X-DEFINE:IMPORT=\"lang\"", "$code.vtt")
                root + "episode/es-MX.vtt" -> "WEBVTT\n\n00:00:00.000 --> 00:00:01.500\nTexto\n"
                else -> error("Unrelated text request")
            }
        }
        assertTrue(rendered.contains("Texto"))
        assertEquals(2, seen.size)
    }

    @Test fun mapAndByteRangesShareTheFinalExpandedPath() {
        val local = """
            #EXTM3U
            #EXT-X-DEFINE:NAME="base",VALUE="one,two"
            #EXT-X-MAP:URI="$path.mp4",BYTERANGE="64@0"
            #EXTINF:3,
            #EXT-X-BYTERANGE:120@64
            $path.mp4
            #EXTINF:2,
            #EXT-X-BYTERANGE:80
            $path.mp4
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = parseNativeHls(local, master)
        assertTrue(parsed.variables.isEmpty())
        assertEquals(listOf(root + "one,two.mp4"), parsed.parts.map { it.url }.distinct())
        assertEquals(184L, parsed.parts.last().range!!.start)
        assertEquals(264L, parsed.knownSize)
    }

    @Test fun declarationsAreCaseSensitiveExplicitAndLocal() {
        val parent = parseNativeHls(top, master).variables
        val imported = leaf("#EXT-X-DEFINE:IMPORT=\"base\"")
        assertEquals(root + "episode/piece.ts", parseNativeHls(imported, master, parent).parts.single().url)
        assertThrows(IOException::class.java) { parseNativeHls(imported, master) }
        for (bad in listOf(
            leaf(""), leaf("#EXT-X-DEFINE:IMPORT=\"BASE\""), leaf("#EXT-X-DEFINE:IMPORT=\"base\",NAME=\"base\""),
            top.replace("NAME=\"base\",VALUE=\"episode\"", "IMPORT=\"base\""),
            leaf("#EXT-X-DEFINE:NAME=base,VALUE=\"bad\""),
            leaf("#EXT-X-DEFINE:NAME=\"base\",VALUE=\"$path\""),
            leaf("#EXT-X-DEFINE:NAME=\"base\",VALUE=\"ok\"\n#EXT-X-DEFINE:IMPORT=\"base\""),
            leaf("#EXT-X-DEFINE:NAME=\"base\",VALUE=\"http://site.example.org\""),
            leaf("#EXT-X-DEFINE:NAME=\"base\",VALUE=\"https://127.0.0.1\"")
        )) assertThrows(IOException::class.java) { parseNativeHls(bad, master, parent) }
    }

    @Test fun neverCopiesAnArbitraryQueryToTheNextHost() {
        val prefix = root + "index.m3u8?"
        for (bad in listOf("lang=", "lang=..", "lang=%2f", "lang=es&lang=en", "other=abc", "lang=es%0A")) {
            assertThrows(IOException::class.java) { parseNativeHls(top, prefix + bad) }
        }
        val unexpected = top.replace("lang", "signature")
        assertThrows(IOException::class.java) { parseNativeHls(unexpected, prefix + "signature=test") }
    }

    @Test fun boundedExpansionCannotTurnAReferenceIntoAnUnboundedLine() {
        val long = "#EXT-X-DEFINE:NAME=\"base\",VALUE=\"${"a".repeat(4096)}\""
        assertThrows(NativeLimit::class.java) { parseNativeHls(leaf(long, path.repeat(7)), master) }
        val many = (0..64).joinToString("\n") { "#EXT-X-DEFINE:NAME=\"v$it\",VALUE=\"ok\"" }
        assertThrows(NativeLimit::class.java) { parseNativeHls(leaf(many, "ok.ts"), master) }
        assertThrows(ProtectedMedia::class.java) {
            parseNativeHls(leaf("$long\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\""), master)
        }
    }
}
