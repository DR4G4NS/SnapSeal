package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeTimedTextFormatsTest {
    private val url = "https://www.youtube.com/api/timedtext?v=aaaaaa11111&lang=es"
    private val srt = "1\n00:00:00,200 --> 00:00:01,250\nHola"
    private val event = """{"tStartMs":200,"dDurationMs":1050,"segs":[{"utf8":"Hola"}]}"""
    private val json = """{"events":[$event]}"""
    private val simple = "WEBVTT\n\n00:00:00.200 --> 00:00:01.250\nHola\n\n"

    private suspend fun decode(format: String, response: String): String? =
        NativeTimedText.load("$url&fmt=$format", true) { _, _, _, _ -> response }

    @Test fun metadataExposesBothFormatsButPrefersVttWhenPresent() {
        for (format in listOf("srt", "json3")) {
            val track = "$url&fmt=$format"
            val captions = JSONArray().put(JSONObject().put("ext", format).put("url", track))
            val data = JSONObject().put("url", "https://cdn.example/video.mp4").put("ext", "mp4")
                .put("automatic_captions", JSONObject().put("es", captions))
            fun selected() = Metadata.read(data, "https://www.youtube.com/watch?v=aaaaaa11111", true)
                .subtitles.single()
            assertTrue(selected().auto)
            assertEquals(format, selected().ext)
            assertEquals(track, selected().url)
            captions.put(JSONObject().put("ext", "vtt").put("url", "https://cdn.example/text.vtt"))
            assertEquals("vtt", selected().ext)
        }
    }

    private fun row(ext: String, address: String, name: String = ext) =
        JSONObject().put("ext", ext).put("url", address).put("name", name)

    private fun selected(rows: JSONObject, automatic: Boolean): List<Subtitle> {
        val data = JSONObject().put("url", "https://cdn.example/video.mp4").put("ext", "mp4")
            .put(if (automatic) "automatic_captions" else "subtitles", rows)
        return Metadata.post(data, "https://video.example/post", true).subtitles
    }

    @Test fun firstValidVttWinsAndInvalidVttKeepsTheFirstValidAlternative() {
        val first = "https://cdn.example/first.vtt"
        val invalid = listOf(
            row("vtt", "http://cdn.example/plain.vtt"),
            row("vtt", first).put("protocol", "unsupported"),
            row("vtt", first).put("has_drm", true),
            row("vtt", first).put("http_headers", JSONObject().put("Range", "bytes=0-1"))
        )
        for (automatic in listOf(false, true)) for (bad in invalid) {
            val tracks = JSONArray().put(JSONObject.NULL).put("bad row").put(bad)
                .put(row("srt", "https://cdn.example/invalid.srt"))
            val rows = JSONObject().put("es", tracks)
            assertTrue(selected(rows, automatic).isEmpty())
            tracks.put(row("json3", "$url&fmt=json3")).put(row("srt", "$url&fmt=srt"))
            assertEquals(listOf(Subtitle("es", "json3", "$url&fmt=json3", automatic, "json3")),
                selected(rows, automatic))
            tracks.put(row("vtt", first, "First")).put(row("vtt", "https://cdn.example/last.vtt"))
            assertEquals(listOf(Subtitle("es", "First", first, automatic)), selected(rows, automatic))
        }
    }

    @Test fun vttSelectionDoesNotReadFallbackUrls() {
        val unused = object {
            override fun toString(): String = error("A valid WebVTT makes the fallback URL unnecessary")
        }
        val tracks = JSONArray().put(JSONObject().put("ext", "json3").put("url", unused))
            .put(row("vtt", "https://cdn.example/text.vtt"))
        assertEquals("vtt", selected(JSONObject().put("es", tracks), true).single().ext)
    }

    @Test fun largeAutomaticTableKeepsEveryLanguageAndSortsByLabel() {
        val rows = JSONObject()
        val expected = List(157) { index ->
            val code = "x-$index"
            val label = "Language ${156 - index}"
            val address = "https://cdn.example/$code.vtt"
            rows.put(code, JSONArray().put(row("json3", "$url&fmt=json3"))
                .put(row("vtt", address, label)))
            Subtitle(code, label, address, true)
        }
        assertEquals(expected.sortedBy { it.label }, selected(rows, true))
    }

    @Test fun exactFormatAndStrictHeadersAreKeptWithoutExtraRequests() = runBlocking {
        var calls = 0
        for ((format, body) in mapOf("srt" to srt, "json3" to json)) {
            val link = "$url&name=a%20b&fmt=$format"
            val result = NativeTimedText.load(link, true) { address, limit, headers, allow ->
                calls++
                assertEquals(link, address)
                assertEquals(2_000_000, limit)
                assertEquals("Strict", headers["YouTube-Restrict"])
                assertTrue(allow(link))
                assertFalse(allow("$link&fmt=vtt"))
                body
            }
            assertEquals(simple, result)
            assertNull(NativeTimedText.load(url, true) { _, _, _, _ -> body })
            assertNull(NativeTimedText.load("$url&name=a%26fmt=$format", true) { _, _, _, _ -> body })
            for (invalid in listOf("$link&fmt=xml", "$link;fmt=srt", "$link&fmt", "$link&access_token=x",
                link.replace("/api/", "/watch/"), link.replace("www.youtube.com", "cdn.example"),
                link.replace("www.youtube.com", "a.googlevideo.com"))) {
                assertNull(NativeTimedText.load(invalid, true) { _, _, _, _ -> error("Unexpected fetch") })
            }
        }
        assertEquals(2, calls)
        assertNull(decode("srt", json))
        assertNull(decode("json3", srt))
    }

    @Test fun subripOrdersDeduplicatesAndEscapesTextAndArrows() = runBlocking {
        val body = "100:01:00.040 --> 100:01:05.001\nÁrbol 🌳\n<voz> A & B --> C\n\n$srt\n\n$srt"
        val expected = simple + "100:01:00.040 --> 100:01:05.001\nÁrbol 🌳\n&lt;voz&gt; A &amp; B --&gt; C\n\n"
        assertEquals(expected, decode("srt", "\uFEFF" + body.replace("\n", "\r\n")))
    }

    @Test fun subripMalformedOrUnseparatedCuesAreRejected() = runBlocking {
        for (bad in listOf("", "1", "WEBVTT\n\n$srt", srt.replace("01,250", "60,000"),
            srt.replace("00,200", "02,000"), srt.replace("00,200", "00,2"), srt.replace("-->", "->"),
            srt.replace("00:00:01", "169:00:01"), srt.replace("Hola", ""), "$srt\n$srt",
            "$srt\n\nMalformed", "$srt\u0000", srt.replace("Hola", "a".repeat(8193))))
            assertNull(decode("srt", bad))
    }

    @Test fun jsonOnlyReadsEventsAndJoinsSegmentsInDocumentOrder() = runBlocking {
        val raw = """{"wireMagic":"pb3","pens":[{"utf8":"ignored","flags":[-1,true,null,0.5e3]}],
            "events":[{"tStartMs":0,"id":1,"dDurationMs":8000},
             {"segs":[{"utf8":"Árbol \uD83C\uDF33"},{"utf8":"\nA & \u003Cvoz\u003E --> B","tOffsetMs":5}],
               "dDurationMs":1000,"tStartMs":1300},
             {"tStartMs":100,"aAppend":1,"segs":[{"utf8":"\n"}]},$event,$event]}"""
        assertEquals(simple + "00:00:01.300 --> 00:00:02.300\nÁrbol 🌳\nA &amp; &lt;voz&gt; --&gt; B\n\n",
            decode("json3", "\uFEFF$raw"))
    }

    @Test fun appendKeepsEachWindowIndependentAndOpenTailIsNotGuessed() = runBlocking {
        val raw = """{"events":[
            {"tStartMs":0,"dDurationMs":2000,"wWinId":1,"segs":[{"utf8":"Uno"}]},
            {"tStartMs":400,"wWinId":2,"segs":[{"utf8":"Dos"}]},
            {"tStartMs":500,"dDurationMs":2500,"aAppend":1,"wWinId":1,"segs":[{"utf8":" más"}]},
            {"tStartMs":4000,"segs":[{"utf8":"Sin fin"}]}]}"""
        assertEquals("WEBVTT\n\n00:00:00.000 --> 00:00:00.500\nUno\n\n" +
            "00:00:00.400 --> 00:00:00.500\nDos\n\n00:00:00.500 --> 00:00:03.000\nUno más\n\n",
            decode("json3", raw))
    }

    @Test fun malformedOrUntrustedJsonDoesNotYieldPartialCaptions() = runBlocking {
        for (bad in listOf("{}", "[]", "$json{}", json.dropLast(1), "{'events':[$event]}",
            """{"events":[$event,]}""", """{"events":[$event],"events":[]}""",
            """{"events":[$event],"wireMagic":"other"}""", """{"events":[$event],"x":1.}""",
            json.replace("Hola", "\\uD800"), json.replace("Hola", "\\uDC00"), json.replace("Hola", "\\u0000"),
            json.replace("Hola", "\\u01z0"), json.replace("Hola", "bad\nrow"), json.replace("Hola", "\\x20"),
            json.replace("200", "\"200\""), json.replace("200", "-1"), json.replace("200", "01"),
            json.replace("200", "999999999"), json.replace("1050", "0"), json.replace("1050", "2.3"),
            json.replace("200", "1".repeat(5000)), json.replace("\"Hola\"", "true"),
            json.replace("Hola", "Á".repeat(8193)), json.replace("segs", "other"),
            json.replace("200", """200,"tStartMs":300"""))) assertNull(decode("json3", bad))
    }

    @Test fun boundedInputStructureCountAndEscapedOutput() = runBlocking {
        val deep = "[".repeat(25) + "0" + "]".repeat(25)
        assertNull(decode("json3", """{"layout":$deep,"events":[$event]}"""))
        val many = List(12_001) { event }.joinToString(",")
        assertNull(decode("json3", """{"events":[$many]}"""))
        assertNull(decode("srt", "$srt\n\n".repeat(12_001)))
        assertNull(decode("srt", srt + "山".repeat(700_000)))
        assertNull(decode("srt", (srt + "&".repeat(7800) + "\n\n").repeat(80)))
    }
}
