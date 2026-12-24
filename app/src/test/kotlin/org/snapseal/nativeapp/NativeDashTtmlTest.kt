package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeDashTtmlTest {
    private val base = "https://media.example.org/program/"
    private val source = Source(base + "movie.mpd",
        mapOf("Accept" to "*/*", "Cookie" to "omit", "Authorization" to "omit", "Range" to "bytes=7-42"), "dash")
    private val spanish = """<AdaptationSet lang="es" contentType="text" mimeType="application/ttml+xml">
        <Label>Español</Label><Representation id="words"><BaseURL>words.xml</BaseURL></Representation>
        </AdaptationSet>"""
    private val xml = """<tt xmlns="$DASH_TTML_NS" xmlns:ttp="$DASH_TTML_NS#parameter">
        <head><metadata>Texto de cabecera</metadata></head>
        <body><div><p begin="0.2s" end="2s">Uno<br/>Dos</p></div></body></tt>"""
    private val track = Subtitle("es", "Español", base + "words.xml", ext = DASH_TTML)

    private fun metadata(extra: String = spanish, embedded: Boolean = false): Media {
        val doc = """<MPD mediaPresentationDuration="PT8S"><Period>
            <AdaptationSet mimeType="video/mp4"><Representation id="v" height="240">
                <BaseURL>video.mp4</BaseURL></Representation></AdaptationSet>
            $extra</Period></MPD>"""
        val formats = NativeDash.parse(source, doc, embedded).map { it.format }
        return Metadata.read(JSONObject().put("formats", JSONArray(formats)), source.url, true)
    }

    @Test fun selectionAndRefreshUseTheDeclaredPublicAddressAndHeaders(): Unit = runBlocking {
        val info = metadata()
        val format = info.formats.first()
        val caption = info.captionsFor(format).single()
        assertEquals("Español", caption.label)
        assertEquals(DASH_TTML, caption.ext)
        assertTrue(caption.isManifestTrack)
        assertEquals(caption, info.playableText(null).single())
        assertNull(info.nativePlan(format, true)?.captions)
        val option = checkNotNull(format.withOptions(null, caption))
        assertNull(info.nativePlan(option, false))
        val fresh = metadata(spanish.replace("words.xml", "words.xml?revision=2"))
        val selected = checkNotNull(fresh.nativePlan(option, true)?.captions)
        var calls = 0
        val result = selected.manifestVtt(binary = { _, _, _ -> error("unexpected binary transport") }) {
                url, limit, headers ->
            calls++
            assertEquals(base + "words.xml?revision=2", url)
            assertEquals(2_000_000, limit)
            assertEquals(mapOf("Accept" to "*/*"), headers)
            "\uFEFF$xml"
        }
        assertEquals("WEBVTT\n\n00:00:00.200 --> 00:00:02.000\nUno\nDos\n\n", result)
        assertEquals(1, calls)
    }

    @Test fun preservesLanguageOrderAndPrefersWebVttForDuplicateLanguages() {
        val french = spanish.replace("lang=\"es\"", "lang=\"fr\"")
            .replace("words.xml", "fr.ttml").replace("Español", "Français")
        val vtt = spanish.replace("application/ttml+xml", "text/vtt").replace("words.xml", "sub.vtt")
        val info = metadata(spanish + french + vtt)
        assertEquals(listOf("es", "fr"), info.subtitles.map { it.language })
        assertEquals(listOf(DASH_TEXT, DASH_TTML), info.subtitles.map { it.ext })
        assertEquals(base + "sub.vtt", info.subtitles.first().url)
        assertTrue(metadata(embedded = true).subtitles.isEmpty())
        for (bad in listOf(spanish.replace("words.xml", "file:///words.xml"),
            spanish.replace("words.xml", "movie.mpd"),
            spanish.replace("<BaseURL>", "<SegmentBase/><BaseURL>"),
            spanish.replace("<BaseURL>", "<SegmentTemplate duration=\"1\" media=\"file.xml\"/><BaseURL>"),
            spanish.replace("lang=\"es\"", "lang=\"es\" codecs=\"im1i\"")))
            assertTrue(bad, metadata(bad).subtitles.isEmpty())
    }

    @Test fun convertsNestedParallelIntervalsAndEscapesPayloads(): Unit = runBlocking {
        val data = """<tt:tt xmlns:tt="$DASH_TTML_NS" xmlns:x="$DASH_TTML_NS#parameter"
            x:frameRate="25" x:tickRate="100"><tt:body begin="1s"><tt:div begin="10t" dur="1500ms">
            <tt:p begin="10f" dur="2s">Uno &amp; &lt;dos&gt;<tt:span begin="0.5s"> --&gt; tres</tt:span></tt:p>
            </tt:div></tt:body></tt:tt>"""
        val vtt = track.manifestVtt { _, _, _ -> data }
        assertEquals("WEBVTT\n\n00:00:01.500 --> 00:00:02.000\nUno &amp; &lt;dos&gt;\n\n" +
            "00:00:02.000 --> 00:00:02.600\nUno &amp; &lt;dos&gt; --&gt; tres\n\n", vtt)
    }

    @Test fun rejectsExternalResourcesForeignSchemesInvalidTimeAndOversizedInput(): Unit = runBlocking {
        for (bad in listOf(
            "<!DOCTYPE tt SYSTEM 'file:///invalid'>$xml",
            "<?xml-stylesheet href=\"extra.css\"?>$xml",
            xml.replace("<body>", """<body xml:base="https://example.org/">"""),
            xml.replace("<head>", "<head><image/>"), xml.replace("<body>", "<body><font/>"),
            xml.replace("<p ", """<p src="https://media.example.org/text" """),
            xml.replace("<body>", "<body timeContainer=\"seq\">"),
            xml.replace("<div>", "<div>".repeat(25)).replace("</div>", "</div>".repeat(25)),
            xml.replace("0.2s", "604801s"), xml.replace("0.2s", "NaN"),
            xml.replace("Uno", "\uFFFD"), xml.replace("Uno", "x".repeat(8193)),
            xml.replace(DASH_TTML_NS, "urn:unexpected"), xml.dropLast(3),
            "<transcript><text start=\"1\" dur=\"1\">X</text></transcript>", "WEBVTT\n\n"
        )) assertTrue(bad.take(32),
            runCatching { track.manifestVtt { _, _, _ -> bad } }.exceptionOrNull() is IOException)
        val failure = runCatching { track.manifestVtt { _, _, _ -> "山".repeat(700_000) } }.exceptionOrNull()
        assertTrue(failure is NativeLimit)
    }

    @Test fun protectionRefusalAndCancellationCannotTriggerSecondaryRequests(): Unit = runBlocking {
        for (mime in listOf("encs", "enct")) assertTrue(runCatching {
            metadata(spanish.replace("lang=\"es\"", "lang=\"es\" codecs=\"$mime\""))
        }.exceptionOrNull() is ProtectedMedia)
        for (element in listOf("<ContentProtection/>", "<EncryptedData/>", "<pssh/>")) {
            val failure = runCatching {
                track.manifestVtt { _, _, _ -> xml.replace("<head>", "<head>$element") }
            }.exceptionOrNull()
            assertTrue(element, failure is ProtectedMedia)
        }
        for (error in listOf(NativeHttpError(403), CancellationException("pause"))) {
            var calls = 0
            val failure = runCatching {
                track.manifestVtt { _, _, _ ->
                    calls++
                    throw error
                }
            }.exceptionOrNull()
            assertEquals(1, calls)
            assertTrue(failure is NativeHttpError && failure.status == 403 || failure is CancellationException)
        }
    }
}
