package org.snapseal.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeTtmlTest {
    private val track = "https://www.youtube.com/api/timedtext?v=11111aaaaaa&lang=es&fmt=ttml"
    private val ns = "http://www.w3.org/ns/ttml"
    private val hello = """<p begin="00:00:00.500" end="00:00:02.250">Hola</p>"""
    private val simple = "WEBVTT\n\n00:00:00.500 --> 00:00:02.250\nHola\n\n"

    private fun doc(content: String, params: String = "") =
        """<tt xmlns="$ns" xmlns:ttp="$ns#parameter" $params><body><div>$content</div></body></tt>"""

    @Test fun metadataKeepsPublicTtmlOnlyLanguagesAndPrefersExistingVtt() {
        val page = "https://www.youtube.com/watch?v=11111aaaaaa"
        val captions = JSONArray().put(JSONObject().put("ext", "ttml").put("url", track))
        val video = JSONObject().put("ext", "mp4").put("url", "https://cdn.example/video.mp4")
            .put("subtitles", JSONObject().put("es", captions))
        val selected = Metadata.read(video, page, true).subtitles.single()
        assertEquals("ttml", selected.ext)
        assertEquals("es", selected.language)
        assertEquals(track, selected.url)
        captions.put(JSONObject().put("ext", "vtt").put("url", "https://cdn.example/text.vtt"))
        assertEquals("vtt", Metadata.read(video, page, true).subtitles.single().ext)
    }

    @Test fun namespacedCaptionsExcludeHeaderAndDuplicatesButKeepLaterLines() {
        val xml = """<t:tt xmlns:t="$ns" xml:lang="es">
            <t:head><t:metadata><t:p dur="1s">Ignore</t:p></t:metadata></t:head>
            <t:body><t:div>
                <t:p begin="8s" dur="2s">Hola</t:p>
                <t:p begin="00:00:00.500" end="00:00:02.250">Hola</t:p>
                <t:p begin="00:00:00.500" end="00:00:02.250">Hola</t:p>
                <t:p begin="00:00:00.500" dur="1750ms">Otra</t:p>
            </t:div></t:body>
        </t:tt>"""
        assertEquals(simple + "00:00:00.500 --> 00:00:02.250\nOtra\n\n" +
            "00:00:08.000 --> 00:00:10.000\nHola\n\n", NativeTimedText.toVtt("\uFEFF$xml"))
    }

    @Test fun plainTextAndForcedBreaksCannotCreateWebVttMarkupOrTimestamps() {
        val xml = doc("""<p dur="3s"><span>Árbol</span> y 山 🎵<br/><br/>
            &lt;v autor&gt;A &amp; B --&gt; 00:03<br/>
            <span xml:space="preserve">Una  línea&#10;Otra</span></p>""")
        val expected = "WEBVTT\n\n00:00:00.000 --> 00:00:03.000\nÁrbol y 山 🎵\n" +
            "&lt;v autor&gt;A &amp; B --&gt; 00:03\nUna  línea\nOtra\n\n"
        assertEquals(expected, NativeTimedText.toVtt(xml))
    }

    @Test fun relativeTimesComposeAndClipToEachAncestor() {
        val xml = """<tt><body begin="1h"><div begin="1.5m" dur="3000ms">
            <p begin="00:00:00.0005" end="1s" dur="3s">Inicio</p>
            <p begin="1s">Final</p><p begin="4s" dur="5s">Fuera</p>
        </div></body></tt>"""
        assertEquals("WEBVTT\n\n01:01:30.001 --> 01:01:31.000\nInicio\n\n" +
            "01:01:31.000 --> 01:01:33.000\nFinal\n\n", NativeTimedText.toVtt(xml))
    }

    @Test fun splitOnlyAtVisibleSpanBoundaries() {
        val xml = doc("""<p dur="4s">A<span begin="1s" dur="2s"> B<span begin="1s"> C</span></span></p>""")
        assertEquals("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nA\n\n" +
            "00:00:01.000 --> 00:00:02.000\nA B\n\n00:00:02.000 --> 00:00:03.000\nA B C\n\n" +
            "00:00:03.000 --> 00:00:04.000\nA\n\n", NativeTimedText.toVtt(xml))
    }

    @Test fun useDeclaredTicksFramesAndFractionalRate() {
        val params = """ttp:frameRate="30" ttp:subFrameRate="2" ttp:frameRateMultiplier="1000 1001" ttp:tickRate="100""""
        val xml = doc("""<p begin="00:00:00:15" dur="30f">Fotograma</p>
            <p begin="200t" end="00:00:02:01.1">Tick</p>""", params)
        assertEquals("WEBVTT\n\n00:00:00.501 --> 00:00:01.502\nFotograma\n\n" +
            "00:00:02.000 --> 00:00:02.050\nTick\n\n", NativeTimedText.toVtt(xml))
    }

    @Test fun unsupportedSyntaxAndOpenFinalIntervalsDoNotInventTimes() {
        val cases = listOf("00:60:00", "00:00:60", "00:00:00:30", "00:00:00:02.1",
            "34", "NaNs", "-1s", "1e2s", "604801s", "9999999999999h", "wallclock(10:00:00)")
        for (time in cases) assertNull(time, NativeTimedText.toVtt(doc("""<p begin="$time" dur="1s">X</p>""")))
        for (params in listOf("ttp:timeBase=\"smpte\"", "ttp:tickRate=\"0\"", "ttp:frameRate=\"-2\"",
            "ttp:frameRateMultiplier=\"10 0\"", "timeContainer=\"seq\""))
            assertNull(params, NativeTimedText.toVtt(doc(hello, params)))
        for (p in listOf("<p>Fin</p>", "<p dur=\"0ms\">Vacío</p>", "<p begin=\"2s\" end=\"1s\">X</p>"))
            assertNull(NativeTimedText.toVtt(doc(p)))
    }

    @Test fun rejectsUnsafeOrStructurallyInvalidXml() {
        for (bad in listOf(
            "<!DOCTYPE tt SYSTEM 'file:///example'>" + doc(hello),
            "<!DOCTYPE tt [<!ENTITY test 'bad'>]>" + doc(hello),
            doc(hello).replace(ns, "urn:unexpected"), doc("<script>$hello</script>"),
            doc(hello.replace("Hola", "<script>Not text</script>")),
            doc(hello).dropLast(5), doc("<div>".repeat(24) + hello + "</div>".repeat(24)),
            doc(hello.replace("Hola", "a".repeat(8193))),
            doc(hello.replace("Hola", "山".repeat(700_000))),
            doc(hello.repeat(12_001)),
            doc(hello.replace("Hola", (0..128).joinToString("") { "<span begin=\"" + it + "ms\">a</span>" }))
        )) assertNull(NativeTimedText.toVtt(bad))
    }

    @Test fun expandingTimedSpansIsBoundedAcrossTheWholeDocument() {
        val spans = (1..70).joinToString("") { "<span begin=\"" + it + "ms\">x</span>" }
        val p = """<p dur="2s">""" + "a".repeat(7800) + spans + "</p>"
        assertNull(NativeTimedText.toVtt(doc(p.repeat(6))))
    }

    @Test fun originalUrlStrictPolicyAndNoAlternativeRequest() = runBlocking {
        var requests = 0
        val load: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = { url, size, headers, allow ->
            requests++
            assertEquals(track, url)
            assertEquals(2_000_000, size)
            assertEquals("Strict", headers["YouTube-Restrict"])
            assertTrue(allow(track))
            assertFalse(allow("$track&extra=1"))
            if (requests == 1) doc(hello) else ""
        }
        for (bad in listOf(track.replace("www.youtube.com", "not.example"), track.replace("www.youtube.com", "x.googlevideo.com"),
            track.replace("/api/", "/other/"), "$track&fmt=xml", "$track&cookie=ignored"))
            assertNull(NativeTimedText.load(bad, true, load))
        assertEquals(simple, NativeTimedText.load(track, true, load))
        assertNull(NativeTimedText.load(track, true, load))
        assertEquals(2, requests)
    }

    @Test fun mismatchedResponseAndCancellationStayDistinct() = runBlocking {
        assertNull(NativeTimedText.load(track, false) { _, _, _, _ ->
            """<transcript><text start="0" dur="1">Otra</text></transcript>"""
        })
        assertNull(NativeTimedText.load(track.replace("ttml", "srv3"), false) { _, _, _, _ -> doc(hello) })
        try {
            NativeTimedText.load(track, true) { _, _, _, _ -> throw CancellationException("cancelled") }
            fail("Cancellation must propagate")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }
}
