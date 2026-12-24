package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Build only the structural fields consumed by the reader. All text,
 * clocks, samples and HTTP replies are test data. */
class NativeDashWvttTest {
    @get:Rule val files = TemporaryFolder()
    private val root = "https://media.example.org/"
    private val source = Source(root + "movie.mpd", mapOf("Accept" to "*/*", "Cookie" to "omit"), "dash")
    private fun words(vararg numbers: Int) = ByteBuffer.allocate(4 * numbers.size)
        .apply { numbers.forEach { putInt(it) } }.array()
    private fun box(type: String, data: ByteArray = byteArrayOf()) =
        words(data.size + 8) + type.toByteArray() + data
    private fun header(
        scale: Int = 1000, codec: String = "wvtt", extra: ByteArray = byteArrayOf(),
        namespace: String = DASH_TTML_NS, auxiliary: String = ""
    ): ByteArray {
        val config = if (codec == "stpp") "$namespace\u0000\u0000$auxiliary\u0000".toByteArray()
            else box("vttC", "WEBVTT".toByteArray())
        val sample = box(codec, words(0, 1) + config + extra)
        val description = box("stsd", words(0, 1) + sample)
        val handler = if (codec == "stpp") "subt" else "text"
        val media = box("mdhd", words(0, 0, 0, scale, 0, 0)) +
            box("hdlr", words(0, 0) + handler.toByteArray() + words(0, 0, 0)) +
            box("minf", box("stbl", description))
        val track = box("trak", box("tkhd", words(7, 0, 0, 1) + ByteArray(68)) + box("mdia", media))
        val defaults = box("mvex", box("trex", words(0, 1, 1, 1000, 0, 0)))
        return box("ftyp", "iso6".toByteArray() + words(0)) + box("moov", track + defaults)
    }

    private fun line(text: String, id: String = "", settings: String = ""): ByteArray {
        val name = if (id.isEmpty()) byteArrayOf() else box("iden", id.toByteArray())
        val position = if (settings.isEmpty()) byteArrayOf() else box("sttg", settings.toByteArray())
        return box("vttc", name + position + box("payl", text.toByteArray()))
    }

    private fun fragment(
        start: Long, vararg samples: Pair<Int, ByteArray>, shift: Int = 0, duration: Boolean = true, track: Int = 1
    ): ByteArray {
        val header = box("tfhd", words(0x020022, track, 1, 0))
        val stamp = box("tfdt", if (start <= Int.MAX_VALUE) words(0, start.toInt())
            else words(0x01000000) + ByteBuffer.allocate(8).putLong(start).array())
        val sizes = samples.fold(byteArrayOf()) { all, (time, part) ->
            all + if (duration) words(time, part.size) else words(part.size)
        }
        fun moof(offset: Int): ByteArray {
            val list = box("trun", words(if (duration) 0x301 else 0x201, samples.size, offset) + sizes)
            return box("moof", box("mfhd", words(0, 1)) + box("traf", header + stamp + list))
        }
        return moof(moof(0).size + 8 + shift) + box("mdat", samples.fold(byteArrayOf()) { all, sample -> all + sample.second })
    }

    private suspend fun decode(data: ByteArray) = NativeDashWvtt(data, currentCoroutineContext()).decode()

    @Test fun mergesOnlyAdjacentCopiesAndPreservesSettingsAndUtf8(): Unit = runBlocking {
        val shared = line("¡Hola!\nSegunda línea", "s1", "line:70%")
        val next = line("Otra voz")
        val media = header() + fragment(0, 500 to box("vtte"), 500 to shared) +
            fragment(1000, 750 to shared + next, 250 to next, 500 to box("vtte")) +
            fragment(2500, 500 to shared)
        assertEquals("WEBVTT\n\ns1\n00:00:00.500 --> 00:00:01.750 line:70%\n¡Hola!\nSegunda línea\n\n" +
            "00:00:01.000 --> 00:00:02.000\nOtra voz\n\ns1\n00:00:02.500 --> 00:00:03.000 line:70%\n" +
            "¡Hola!\nSegunda línea\n\n", decode(media))
    }

    @Test fun supportsLongClocksAndTrexDefaults(): Unit = runBlocking {
        val long = header(90000) + fragment(4_500_000_000L, 45_000 to line("Fin"))
        assertEquals("WEBVTT\n\n13:53:20.000 --> 13:53:20.500\nFin\n\n", decode(long))
        val default = header() + fragment(500, 0 to line("Inicio"), duration = false)
        assertTrue(decode(default).contains("00:00:00.500 --> 00:00:01.500"))
    }

    @Test fun rejectsWrongTypeTimeTravelAmbiguousPayloadsAndTruncatedBoxes(): Unit = runBlocking {
        val valid = fragment(0, 500 to line("A"))
        val malformed = listOf(
            header(scale = 0) + valid, header(codec = "stpp") + valid, header() + valid + valid,
            header() + fragment(0, 300 to line("B"), shift = 1), header() + fragment(0, 300 to line("B"), track = 2),
            header() + fragment(0, 0 to line("B")), header() + fragment(0, 500 to box("vtte")),
            header() + fragment(0, 1 to line("Fake\n\n00:00.000 --> 00:01.000\nText")),
            header() + fragment(0, 1 to line("A", settings = "line:20%\nBad")),
            header() + fragment(0, 500 to box("vttc", box("payl", byteArrayOf(0xff.toByte())))),
            header() + fragment(0, 1000 to line("A") + line("A")),
            header() + valid.copyOf(valid.size - 2), header() + words(Int.MAX_VALUE) + "moof".toByteArray(),
            header() + box("mdat", line("A")), header() + header() + valid
        )
        for ((index, data) in malformed.withIndex())
            assertTrue("case $index", runCatching { decode(data) }.exceptionOrNull() is IOException)
    }

    @Test fun rejectsProtectionAtTheFileTrackAndSampleBoundaries(): Unit = runBlocking {
        val valid = fragment(0, 500 to line("A"))
        for (data in listOf(box("pssh") + header() + valid, header(codec = "encs") + valid,
            header(extra = box("sinf")) + valid, header() + fragment(0, 500 to box("senc")),
            header(extra = box("saiz", words(1) + "cenc".toByteArray())) + valid,
            header(extra = box("saio", words(1) + "cbcs".toByteArray())) + valid))
            assertTrue(runCatching { decode(data) }.exceptionOrNull() is ProtectedMedia)
        assertTrue(runCatching { decode(header(extra = box("saiz", words(0))) + valid) }
            .exceptionOrNull() is IOException)
    }

    private val document = """<MPD><Period>
        <AdaptationSet mimeType="video/mp4"><Representation id="main" height="144">
            <BaseURL>picture.mp4</BaseURL></Representation></AdaptationSet>
        <AdaptationSet contentType="text" lang="es"><Representation mimeType="application/mp4" codecs="wvtt">
            <BaseURL>captions.mp4</BaseURL><SegmentBase indexRange="501-559">
                <Initialization range="0-500"/></SegmentBase></Representation></AdaptationSet>
        </Period></MPD>"""

    private fun media(xml: String): Media {
        val rows = NativeDash.parse(source, xml).map { it.format }
        return Metadata.read(JSONObject().put("formats", JSONArray(rows)), source.url, true)
    }

    private val template = """<SegmentTemplate timescale="10" initialization="head.mp4"
        media="word-@Time@.m4s"><SegmentTimeline><S t="0" d="10" r="1"/><S t="30" d="10"/>
        </SegmentTimeline></SegmentTemplate>""".replace('@', '$')
    private val list = """<SegmentList duration="1"><Initialization sourceURL="head.mp4"/>
        <SegmentURL media="a.m4s"/><SegmentURL media="b.m4s"/></SegmentList>"""

    private fun split(description: String, codec: String = "wvtt"): String {
        val original = document.substringAfter("codecs=\"wvtt\">").substringBefore("</Representation>")
        return document.replace(original, description).replace("wvtt", codec)
    }

    @Test fun templateReadsOneInitializationAndUsesOnlyTheRemainingBudgetForEachPart(): Unit = runBlocking {
        val info = media(split(template))
        val format = info.formats.first()
        assertNull(info.nativePlan(format, true)?.captions)
        val track = info.captionsFor(format).single()
        val plan = checkNotNull(info.nativePlan(checkNotNull(format.withOptions(null, track)), true))
        assertEquals(root + "head.mp4", track.url)
        assertEquals(listOf(0L, 1000L, 3000L), track.parts.map { it.startMs })
        val pieces = linkedMapOf(
            "head.mp4" to header(scale = 90000),
            "word-0.m4s" to fragment(0, 45000 to box("vtte"), 45000 to line("Frase")),
            "word-10.m4s" to fragment(90000, 90000 to line("Frase")),
            "word-30.m4s" to fragment(270000, 90000 to line("Final"))
        )
        val calls = mutableListOf<String>()
        var left = DASH_TEXT_LIMIT
        val result = checkNotNull(plan.captions).manifestVtt(binary = { url, limit, headers ->
            val key = url.removePrefix(root)
            assertEquals(left, limit)
            assertEquals(mapOf("Accept" to "*/*"), headers)
            calls += key
            pieces.getValue(key).also { left -= it.size }
        })
        assertEquals(pieces.keys.toList(), calls)
        assertEquals("WEBVTT\n\n00:00:00.500 --> 00:00:02.000\nFrase\n\n" +
            "00:00:03.000 --> 00:00:04.000\nFinal\n\n", result)
    }

    @Test fun invalidInitializationOrFirstFragmentStopsRequestsImmediately(): Unit = runBlocking {
        val track = media(split(list)).subtitles.single()
        val valid = fragment(0, 1000 to line("Primera"))
        val failures = listOf(
            header(extra = box("sinf")) to null, header() + valid to null, header(codec = "stpp") to null,
            header() to header() + valid, header() to fragment(1000, 200 to line("Desfase")),
            header() to fragment(0, 1001 to line("Demasiado larga")),
            header() to fragment(0, 1000 to line("Otra pista"), track = 2),
            header() to fragment(0, 1000 to box("senc")), header() to valid.copyOf(valid.size - 2)
        )
        for ((index, data) in failures.withIndex()) {
            var calls = 0
            val failure = runCatching {
                track.manifestVtt(binary = { _, _, _ ->
                    calls++
                    if (calls == 1) data.first else checkNotNull(data.second)
                })
            }.exceptionOrNull()
            if (index == 0 || index == 7) assertTrue("case $index", failure is ProtectedMedia)
            else assertTrue("case $index", failure is IOException)
            assertEquals(if (data.second == null) 1 else 2, calls)
        }
    }

    @Test fun cancellationAndBudgetOverflowDoNotFallBackToTextOrOtherParts(): Unit = runBlocking {
        val track = media(split(list)).subtitles.single()
        for (cancel in listOf(true, false)) {
            var calls = 0
            val failure = runCatching {
                track.manifestVtt(binary = { _, limit, _ ->
                    calls++
                    if (calls == 1) header()
                    else if (cancel) throw CancellationException("paused")
                    else ByteArray(limit + 1)
                }) { _, _, _ -> error("unexpected fallback") }
            }.exceptionOrNull()
            assertEquals(2, calls)
            assertTrue(if (cancel) failure is CancellationException else failure is NativeLimit)
        }
    }

    @Test fun rangesMissingClocksUntrustedUrlsAndRepeatedInitializationsAreNotOffered() {
        for (invalid in listOf(
            list.replace("duration=\"1\"", ""), list.replace("duration=", "presentationTimeOffset=\"1\" duration="),
            list.replace("sourceURL", "range=\"0-12\" sourceURL"),
            list.replace("media=\"b.m4s\"", "media=\"b.m4s\" mediaRange=\"0-17\""),
            list.replace("a.m4s", "file:///a.m4s"), list.replace("a.m4s", "head.mp4"),
            template.replace("initialization=", "unused="), template.replace("r=\"1\"", "r=\"2000\"")
                .replace("<S t=\"30\" d=\"10\"/>", "")
        )) assertTrue(invalid, media(split(invalid)).subtitles.isEmpty())
        val rows = NativeDash.parse(source, split(template), embedded = true).map { it.format }
        assertTrue(manifestSubtitles(rows).isEmpty())
    }

    private fun ttml(text: String) = """<tt xmlns="$DASH_TTML_NS"><body><div>$text</div></body></tt>""".toByteArray()

    @Test fun stppClipsToSamplesKeepsAbsoluteTimeAndCoalescesRepeatedCues(): Unit = runBlocking {
        val subtitle = media(split(list, "stpp.ttml.im1t")).subtitles.single()
        assertEquals(DASH_STPP, subtitle.ext)
        val both = """<p begin="0.7s" end="1.2s">¡Hola!</p>"""
        val documents = mapOf(
            "head.mp4" to header(codec = "stpp", extra = box("btrt", words(0, 0, 0))),
            "a.m4s" to fragment(0, 500 to ttml(""), 500 to ttml(both)),
            "b.m4s" to fragment(1000, 1000 to ttml(both + """<p begin="1.5s" end="2.4s">Adiós</p>"""))
        )
        val output = subtitle.manifestVtt(binary = { url, _, _ -> documents.getValue(url.removePrefix(root)) })
        assertEquals("WEBVTT\n\n00:00:00.700 --> 00:00:01.200\n¡Hola!\n\n" +
            "00:00:01.500 --> 00:00:02.000\nAdiós\n\n", output)
        val single = media(document.replace("wvtt", "stpp")).subtitles.single()
        val all = documents.values.fold(byteArrayOf()) { a, b -> a + b }
        assertEquals(output, single.manifestVtt(binary = { _, _, _ -> all }))
    }

    @Test fun stppRejectsResourcesInvalidXmlMismatchedTracksAndProtectedEntries(): Unit = runBlocking {
        val subtitle = media(document.replace("wvtt", "stpp")).subtitles.single()
        val valid = fragment(0, 1000 to ttml("""<p dur="1s">Texto</p>"""))
        for (data in listOf(
            header() + valid, header(codec = "stpp", namespace = "urn:other") + valid,
            header(codec = "stpp", auxiliary = "image/png") + valid,
            header(codec = "stpp") + fragment(0, 1000 to ttml("<p>")),
            header(codec = "stpp") + fragment(0, 1000 to ttml("""<p dur="1s">Texto<image/></p>""")),
            header(codec = "stpp") + fragment(0, 1000 to ttml("").also { it[2] = 0xff.toByte() })
        )) assertTrue(runCatching { subtitle.manifestVtt(binary = { _, _, _ -> data }) }.exceptionOrNull() is IOException)
        val encrypted = header(codec = "stpp", extra = box("sinf")) + valid
        assertTrue(runCatching { subtitle.manifestVtt(binary = { _, _, _ -> encrypted }) }
            .exceptionOrNull() is ProtectedMedia)
    }

    @Test fun onlyASelectedSingleResourceWithAValidInitializationCanRequestBytes(): Unit = runBlocking {
        val sample = media(document)
        val format = sample.formats.first()
        val text = sample.captionsFor(format).single()
        assertEquals(DASH_WVTT, text.ext)
        assertTrue(text.isManifestTrack)
        assertNull(sample.nativePlan(format, true)?.captions)
        val selected = checkNotNull(sample.nativePlan(checkNotNull(format.withOptions(null, text)), true)?.captions)
        var calls = 0
        val result = selected.manifestVtt(binary = { address, limit, headers ->
            calls++
            assertEquals(DASH_TEXT_LIMIT, limit)
            assertEquals(root + "captions.mp4", address)
            assertEquals(mapOf("Accept" to "*/*"), headers)
            header() + fragment(0, 1000 to line("Hola"))
        }) { _, _, _ -> error("Unexpected text transport") }
        assertTrue(result.contains("Hola"))
        assertEquals(1, calls)
        for (other in listOf(document.replace("wvtt", "stpp.ttml.im1i"), document.replace("0-500", "1-500"),
                document.replace("<Initialization", "<Initialization sourceURL=\"other.mp4\""),
                document.replace("indexRange=", "presentationTimeOffset=\"2\" indexRange=")))
            assertTrue(media(other).subtitles.isEmpty())
    }

    @Test fun partialBinaryDocumentRetriesOnlyTheCaptionAndRefusalsRemainTerminal(): Unit = runBlocking {
        val sample = media(document)
        val format = checkNotNull(sample.formats.first().withOptions(null, sample.subtitles.single()))
        val plan = checkNotNull(sample.nativePlan(format, true))
        val bytes = header() + fragment(0, 500 to line("Prueba"))
        for (deny in listOf(false, true)) {
            var requests = 0
            val dir = files.newFolder()
            File(dir, "main.mp4").writeBytes(box("ftyp", "isom".toByteArray()))
            val client = NativeHlsClient { url, _ ->
                assertEquals(root + "captions.mp4", url)
                requests++
                if (deny) throw NativeHttpError(403)
                object : HttpURLConnection(URL(url)) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() = Unit
                    override fun getResponseCode() = 200
                    override fun getHeaderField(name: String?) = null
                    override fun getContentLengthLong() = bytes.size.toLong()
                    override fun getInputStream() = ByteArrayInputStream(if (requests == 1) bytes.copyOf(10) else bytes)
                }
            }
            val loader = NativeTransfer(0, false, { _, _, _ ->
                assertTrue(File(dir, "text.vtt").readText().contains("Prueba"))
                throw IOException("End of transport test")
            }, files = NativeFile { _, _ -> error("Unexpected media request") }, segments = client)
            val failure = runCatching { loader.save(plan, dir) {} }.exceptionOrNull()
            if (deny) assertEquals(403, (failure as NativeHttpError).status)
            else assertEquals("End of transport test", failure?.message)
            assertEquals(if (deny) 1 else 2, requests)
        }
    }

    @Test fun remainingBudgetIsEnforcedBeforeAndDuringStreaming(): Unit = runBlocking {
        for (declared in listOf(1000L, -1L, 7L)) {
            val body = ByteArrayInputStream(ByteArray(if (declared == 7L) 7 else 1000))
            val client = NativeHlsClient { url, _ ->
                object : HttpURLConnection(URL(url)) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() = Unit
                    override fun getResponseCode() = 200
                    override fun getHeaderField(name: String?) = null
                    override fun getContentLengthLong() = declared
                    override fun getInputStream() = body
                }
            }
            val result = runCatching { client.subtitleBytes(root + "a.m4s", 7, emptyMap()) }
            if (declared == 7L) assertEquals(7, result.getOrThrow().size)
            else {
                assertTrue(result.exceptionOrNull() is NativeLimit)
                assertEquals(if (declared >= 0) 1000 else 992, body.available())
            }
        }
    }

    @Test fun aBrokenMiddleSegmentRetriesInPlaceWithTheCorrectHostPolicy(): Unit = runBlocking {
        val middle = "https://www.youtube.com/example/a.m4s"
        val sample = media(split(list.replace("a.m4s", middle)))
        val format = checkNotNull(sample.formats.first().withOptions(null, sample.subtitles.single()))
        val plan = checkNotNull(sample.nativePlan(format, true))
        val data = mapOf(
            root + "head.mp4" to header(), middle to fragment(0, 1000 to line("A")),
            root + "b.m4s" to fragment(1000, 1000 to line("B"))
        )
        for (deny in listOf(false, true)) {
            val requests = mutableListOf<String>()
            val dir = files.newFolder()
            File(dir, "main.mp4").writeBytes(box("ftyp", "isom".toByteArray()))
            val client = NativeHlsClient { url, props ->
                requests += url
                assertEquals(if (url == middle) "Strict" else null, props["YouTube-Restrict"])
                assertEquals("*/*", props["Accept"])
                assertFalse("Cookie" in props || "Authorization" in props)
                if (url == middle && deny) throw NativeHttpError(403)
                val bytes = data.getValue(url)
                val part = if (requests.size == 2) bytes.copyOf(13) else bytes
                object : HttpURLConnection(URL(url)) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() = Unit
                    override fun getResponseCode() = 200
                    override fun getHeaderField(name: String?) = null
                    override fun getContentLengthLong() = bytes.size.toLong()
                    override fun getInputStream() = ByteArrayInputStream(part)
                }
            }
            val worker = NativeTransfer(0, false, { _, _, _ ->
                assertEquals("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nA\n\n" +
                    "00:00:01.000 --> 00:00:02.000\nB\n\n", File(dir, "text.vtt").readText())
                throw IOException("Mux reached")
            }, files = NativeFile { _, _ -> error("Unexpected media request") }, restricted = true, segments = client)
            val failure = runCatching { worker.save(plan, dir) {} }.exceptionOrNull()
            if (deny) {
                assertEquals(403, (failure as NativeHttpError).status)
                assertEquals(listOf(root + "head.mp4", middle), requests)
                assertFalse(File(dir, "text.vtt").exists())
            } else {
                assertEquals("Mux reached", failure?.message)
                assertEquals(listOf(root + "head.mp4", middle, middle, root + "b.m4s"), requests)
            }
        }
    }
}
