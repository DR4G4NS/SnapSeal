package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeTimedTextTest {
    private val track = "https://www.youtube.com/api/timedtext?v=aaaaaaa1111&lang=es"
    private val simple = """<transcript><text start="0" dur="1">Hola</text></transcript>"""

    @Test fun classicNormalizesTimesAndEscapesPlainTextWithoutMarkup() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <transcript>
              <text start="3601.0045" dur=".25">Fin</text>
              <text start="0.25" dur="1.5">A &amp; B &amp;#39; &lt;v&gt; --&gt; 00:10
              
                  Otra línea <i>en español</i>
              </text>
            </transcript>"""
        val expected = "WEBVTT\n\n00:00:00.250 --> 00:00:01.750\nA &amp; B ' &lt;v&gt; --&gt; 00:10\n" +
            "Otra línea en español\n\n01:00:01.005 --> 01:00:01.255\nFin\n\n"
        assertEquals(expected, NativeTimedText.toVtt("\uFEFF$xml"))
    }

    @Test fun timedTextUsesMillisecondCuesAndIgnoresNonSpeechData() {
        for (format in listOf(2, 3)) {
            val xml = """<timedtext format="$format">
                <head><pen id="0"/><p t="1" d="2">Decoración</p></head>
                <body>
                  <w t="0" d="1234" />
                  <p t="1234" d="2300"><s>Una</s><s t="401"> casa</s><br/>山</p>
                  <p t="1234" d="2300">Una casa&#10;山</p>
                  <p t="7200001" d="999">🎼</p>
                </body>
            </timedtext>"""
            assertEquals("WEBVTT\n\n00:00:01.234 --> 00:00:03.534\nUna casa\n山\n\n" +
                "02:00:00.001 --> 02:00:01.000\n🎼\n\n", NativeTimedText.toVtt(xml))
        }
    }

    @Test fun inferOnlyFromLaterCuesWithoutInventingAnEndTime() {
        val xml = """<transcript>
            <text start="0">Primero</text><text start="0">También</text>
            <text start="1.5" dur="0">Sin duración</text>
            <text start="NaN" dur="1">Inválido</text>
            <text start="-3" dur="1">Previo</text>
            <text start="2">Último</text>
        </transcript>"""
        assertEquals("WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nPrimero\n\n" +
            "00:00:00.000 --> 00:00:02.000\nTambién\n\n", NativeTimedText.toVtt(xml))
        assertNull(NativeTimedText.toVtt("""<transcript><text start="1">Sin fin</text></transcript>"""))
    }

    @Test fun rejectsNonCaptionsDeclarationsMalformedMarkupAndExcessiveSizes() {
        for (bad in listOf("", " ", "WEBVTT", "<html>no</html>", "<transcript/>",
                "<transcript><text start=\"0\" dur=\"1\">incompleto",
                "<!DOCTYPE transcript SYSTEM 'https://example.invalid/bad'>$simple",
                "<!DOCTYPE transcript [<!ENTITY sample 'bad'>]>$simple",
                simple.replace("Hola", "<script>texto</script>"),
                simple.replace("Hola", "\u0000"), simple.replace("Hola", "x".repeat(8193)),
                simple.replace("Hola", "<i>".repeat(30) + "x" + "</i>".repeat(30)),
                simple.replace("Hola", "x".repeat(2_000_001))))
            assertNull(NativeTimedText.toVtt(bad))
    }

    @Test fun readsOnlyTheSuppliedPublicTrackAndHonorsStrictMode() = runBlocking {
        for (ext in listOf("xml", "srv1", "srv2", "srv3", ".XML", "ttml", ".TTML", "srt", ".JSON3"))
            assertTrue(NativeTimedText.supports(ext))
        for (ext in listOf("vtt", "json", "ttml+xml", "ssa", ""))
            assertFalse(NativeTimedText.supports(ext))
        val link = "$track&fmt=srv1&name=a%20b"
        var calls = 0
        val output = NativeTimedText.load(link, true) { url, limit, headers, allow ->
            calls++
            assertEquals(link, url)
            assertEquals("Strict", headers["YouTube-Restrict"])
            assertEquals(2_000_000, limit)
            assertTrue(allow(link))
            assertFalse(allow("$link&extra=1"))
            assertFalse(allow("https://other.example/api/timedtext"))
            simple
        }
        assertEquals(1, calls)
        assertEquals("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHola\n\n", output)
    }

    @Test fun emptyTracksDoNotTriggerParameterChangesOrAlternativeRequests() = runBlocking {
        var count = 0
        val load: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = { url, _, _, _ ->
            assertEquals(track, url)
            count++
            ""
        }
        for (invalid in listOf("http://youtube.com/api/timedtext", "https://other.example/api/timedtext",
            "https://www.youtube.com/path", "$track&access_token=test", "$track#ref", "$track&fmt=json",
            "$track&fmt=srv1&fmt=srv2", "https://user@youtube.com/api/timedtext")) {
            assertNull(NativeTimedText.load(invalid, false, load))
        }
        assertEquals(0, count)
        assertNull(NativeTimedText.load(track, false, load))
        assertEquals(1, count)
    }
}
