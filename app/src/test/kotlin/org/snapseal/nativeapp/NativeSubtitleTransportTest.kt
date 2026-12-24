package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic responses only. Start with the public format table and end at
 * the boundary where the local muxer receives a completed WebVTT file. */
class NativeSubtitleTransportTest {
    @get:Rule val files = TemporaryFolder()
    private val root = "https://media.example.org/post/"
    private val index = root + "es.m3u8?episode=2"
    private val heading = "WEBVTT\n\n"
    private val first = "00:00.100 --> 00:01.200\n¡Uno! 🎵\n\n"
    private val last = "00:01.600 --> 00:02.600\nDos\n\n"
    private val chunks = listOf(heading, first, last).map { it.toByteArray() }
    private val ranges = chunks.mapIndexed { i, bytes ->
        NativeHlsRange(chunks.take(i).sumOf { it.size.toLong() }, bytes.size.toLong())
    }
    private val total = chunks.sumOf { it.size }
    private val playlist = """
        #EXTM3U
        #EXT-X-MAP:URI="all.vtt",BYTERANGE="${ranges[0].length}@0"
        #EXTINF:1.5,
        #EXT-X-BYTERANGE:${ranges[1].length}@${ranges[1].start}
        all.vtt
        #EXTINF:1.5,
        #EXT-X-BYTERANGE:${ranges[2].length}
        all.vtt
        #EXT-X-ENDLIST
    """.trimIndent()

    private open class Reply(
        address: String, val bytes: ByteArray, val status: Int = 200, val span: String? = null,
        val declared: Long = bytes.size.toLong(), val coding: String? = null, val tag: String? = null
    ) : HttpURLConnection(URL(address)) {
        var disconnected = false
        var opened = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getContentLengthLong() = declared
        override fun getContentEncoding() = coding
        override fun getHeaderField(name: String?) = when (name) {
            "Content-Range" -> span
            "ETag" -> tag
            else -> null
        }
        override fun getInputStream(): InputStream {
            opened = true
            return ByteArrayInputStream(bytes)
        }
    }

    private fun table(vararg tracks: JSONObject, automatic: Boolean = false): Media {
        val video = JSONObject().put("format_id", "video").put("url", root + "clip.mp4")
            .put("ext", "mp4").put("protocol", "https").put("height", 360)
            .put("vcodec", "avc1").put("acodec", "mp4a")
        val data = JSONObject().put("title", "Texto").put("formats", JSONArray().put(video))
            .put(if (automatic) "automatic_captions" else "subtitles", JSONObject().put("es", JSONArray(tracks.toList())))
        return Metadata.post(data, "https://www.example.org/post", true)
    }

    private fun row(url: String, protocol: String = "m3u8_native") =
        JSONObject().put("ext", "vtt").put("protocol", protocol).put("url", url)

    private fun selection(url: String, protocol: String = "m3u8_native"): NativePlan {
        val media = table(row(url, protocol))
        val quality = media.formats.first { !it.audio }
        val choice = checkNotNull(quality.withOptions(null, media.captionsFor(quality).single()))
        return checkNotNull(media.nativePlan(choice, true))
    }

    private class Mux(val content: String) : Exception()

    private suspend fun mux(client: NativeHlsClient, plan: NativePlan = selection(index)): String {
        files.root.resolve("main.mp4").writeText("complete")
        val worker = NativeTransfer(0, false, { dir, args, _ ->
            assertEquals(dir.resolve("text.vtt").absolutePath, args[3])
            assertTrue("1:s:0" in args && "mov_text" in args && "language=es" in args)
            assertTrue(args.none { "https:" in it })
            throw Mux(dir.resolve("text.vtt").readText())
        }, files = NativeFile { _, _ -> error("No media requests expected") }, restricted = true, segments = client)
        try {
            worker.save(plan, files.root) {}
            error("Missing local mux")
        } catch (result: Mux) { return result.content }
    }

    private fun part(i: Int, tag: String = "version1", bytes: ByteArray = chunks[i], start: Long = ranges[i].start) =
        Reply(root + "all.vtt", bytes, 206, "bytes $start-${ranges[i].end}/$total", ranges[i].length, tag = tag)

    @Test fun explicitHlsProtocolOnAnOpaqueAddressReachesThePlayerAndTheChosenDownload(): Unit = runBlocking {
        val url = root + "subtitles?language=es"
        val allowed = mapOf("Accept" to "text/vtt", "Origin" to "https://www.example.org")
        for (protocol in listOf("m3u8", "m3u8_native")) {
            val props = JSONObject().put("accept", "text/vtt").put("Origin", "https://www.example.org/")
                .put("User-Agent", "invalid\nvalue").put("Referer", "https://example.org/?sessionid=omit")
                .put("YouTube-Restrict", "Strict").put("X-Custom", "omit")
            val media = table(row(url, protocol).put("http_headers", props), automatic = true)
            props.put("accept", "different")
            val track = media.playableText(null).single()
            assertTrue(track.auto && track.isManifestTrack)
            assertEquals(allowed, track.headers)
            val quality = media.formats.first { !it.audio }
            val choice = checkNotNull(quality.withOptions(null, track))
            assertNull(media.nativePlan(choice.copy(autoSubtitle = false), true))
            val plan = checkNotNull(media.nativePlan(choice, true))
            assertEquals(track, plan.captions)
            val calls = mutableListOf<String>()
            val client = NativeHlsClient { address, headers ->
                calls += address
                assertEquals(allowed, headers)
                val body = if (address == url) "#EXTM3U\n#EXTINF:2,\nsegment.vtt\n#EXT-X-ENDLIST" else heading + first
                Reply(address, body.toByteArray())
            }
            val playback = track.manifestVtt(fetch = client::transferDocument)
            assertTrue(playback.contains("¡Uno!"))
            assertEquals(playback, mux(client, plan))
            assertEquals(listOf(url, root + "segment.vtt", url, root + "segment.vtt"), calls)
        }
    }

    @Test fun protectedPrivateOrUnsupportedInstructionsAreNeverOfferedAsPublicSubtitles() {
        val hidden = listOf(
            row(index).put("has_drm", true), row(index).put("encrypted", 1),
            row(index).put("is_encrypted", true), row(index).put("drm", "scheme"),
            row(index).put("fragment_headers", JSONObject()), row(index).put("hls_aes", JSONObject()),
            row(index).put("cookies", "omit"), row(index).put("extra_param_to_segment_url", "omit"),
            row(index).put("is_live", true), row(index, "http_dash_segments"),
            row(index).put("http_headers", JSONArray()), row("https://127.0.0.1/track.vtt"),
            row("https://media.example.org/subs.vtt?sessionid=omit"),
            row("https://notyoutube.com/api/timedtext", "https").put("ext", "ttml"),
            row("https://www.youtube.com/api/timedtext#fake", "https").put("ext", "json3")
        ) + listOf("Authorization", "cookie", "Proxy-Authorization", "Range", "if-range").map {
            row(index).put("http_headers", JSONObject().put(it, "omit"))
        }
        for ((i, candidate) in hidden.withIndex()) {
            assertTrue("row $i", table(candidate).subtitles.isEmpty())
            assertTrue("automatic row $i", table(candidate, automatic = true).subtitles.isEmpty())
        }
    }

    @Test fun realVttKeepsPriorityOverTimedTextAndOpaqueFilesKeepTheirSafeHeaders(): Unit = runBlocking {
        val timed = row("https://www.youtube.com/api/timedtext?fmt=json3", "https").put("ext", "json3")
        val opaque = row(root + "opaque", "https").put("http_headers", JSONObject().put("Accept-Language", "es"))
        assertEquals("json3", table(timed).subtitles.single().ext)
        val preferred = table(timed, opaque).subtitles.single()
        assertEquals("vtt", preferred.ext)
        assertTrue(preferred.isManifestTrack)
        val raw = heading + first
        assertEquals(raw, preferred.manifestVtt { address, _, props ->
            assertEquals(root + "opaque", address)
            assertEquals(mapOf("Accept-Language" to "es"), props)
            raw
        })
        assertTrue(table(row(index, "https")).subtitles.single().isManifestTrack)
    }

    @Test fun adapterVttSelectionReadsTheIndexOnceAndRetriesOnlyTheIncompleteRange(): Unit = runBlocking {
        val requests = mutableListOf<String>()
        val plan = selection(index)
        assertTrue(checkNotNull(plan.captions).isManifestTrack)
        val client = NativeHlsClient(1, { address, headers ->
            assertEquals(root + "all.vtt", address)
            val range = headers.getValue("Range")
            requests += range
            val i = ranges.indexOfFirst { it.header == range }
            if (i == 2 && requests.size == 4) part(i, bytes = chunks[i].copyOf(7)) else part(i)
        }, { address, headers ->
            assertEquals(index, address)
            assertTrue(headers.isEmpty())
            requests += address
            Reply(address, playlist.toByteArray())
        })
        val rendered = mux(client, plan)
        assertEquals(listOf(index) + ranges.map { it.header } + ranges.last().header, requests)
        assertEquals("WEBVTT\n\n00:00:00.100 --> 00:00:01.200\n¡Uno! 🎵\n\n" +
            "00:00:01.600 --> 00:00:02.600\nDos\n\n", rendered)
    }

    @Test fun anOpaqueEndpointCanServeEitherAnIndexOrAnUnmodifiedVtt(): Unit = runBlocking {
        val url = root + "subtitle?lang=es"
        val raw = "WEBVTT - Español\r\n\r\nNOTE versión 1\r\n\r\n" + first
        val plan = selection(url, "https")
        assertFalse(checkNotNull(plan.captions).isManifestTrack)
        val requests = mutableListOf<String>()
        val direct = NativeHlsClient { address, _ ->
            requests += address
            Reply(url, ("\uFEFF" + raw).toByteArray())
        }
        assertEquals(raw, mux(direct, plan))
        assertEquals(listOf(url), requests)
        requests.clear()
        val adaptive = NativeHlsClient { address, _ ->
            requests += address
            val body = if (address == url) "#EXTM3U\n#EXTINF:2,\nparts/first.vtt\n#EXT-X-ENDLIST"
                else heading + first
            Reply(address, body.toByteArray())
        }
        assertTrue(mux(adaptive, plan).contains("¡Uno!"))
        assertEquals(listOf(url, root + "parts/first.vtt"), requests)
    }

    @Test fun aSyntacticallyValidPrefixCannotMasqueradeAsACompleteVtt(): Unit = runBlocking {
        val raw = (heading + first + last).toByteArray()
        var attempts = 0
        val client = NativeHlsClient { address, _ ->
            Reply(address, if (++attempts == 1) (heading + first).toByteArray() else raw, declared = raw.size.toLong())
        }
        assertEquals(heading + first + last, mux(client, selection(root + "es.vtt", "https")))
        assertEquals(2, attempts)
    }

    @Test fun aRedirectedPlaylistResolvesEveryRelativeReferenceAtItsFinalPublicAddress(): Unit = runBlocking {
        val destination = "https://cdn.example.org/vod/season/track.m3u8?edition=3"
        val requests = mutableListOf<String>()
        val list = "#EXTM3U\n#EXTINF:1.5,\n../one.vtt\n#EXTINF:1.5,\ntwo.vtt\n#EXT-X-ENDLIST"
        val client = NativeHlsClient { url, _ ->
            requests += url
            when (url) {
                index -> Reply(destination, list.toByteArray())
                "https://cdn.example.org/vod/one.vtt" -> Reply(url, (heading + first).toByteArray())
                "https://cdn.example.org/vod/season/two.vtt" -> Reply(url, (heading + last).toByteArray())
                else -> error("Resolved against the wrong origin or inherited a query")
            }
        }
        val rendered = mux(client)
        assertTrue(rendered.contains("¡Uno!") && rendered.contains("Dos"))
        assertEquals(3, requests.size)
        var attempts = 0
        val invalid = NativeHlsClient { _, _ ->
            attempts++
            Reply("https://127.0.0.1/private.m3u8", list.toByteArray())
        }
        assertTrue(runCatching { mux(invalid) }.exceptionOrNull() is IOException)
        assertEquals(1, attempts)
    }

    @Test fun invalidRangesAndProtectedOrOverlappingListsNeverGetMixedIntoTheText(): Unit = runBlocking {
        for (bad in listOf(
            Reply(root + "all.vtt", chunks[1]), part(1, tag = "changed"), part(1, start = 0L),
            part(1, bytes = chunks[1].copyOf().apply { this[0] = 0x80.toByte() })
        )) {
            var calls = 0
            val client = NativeHlsClient { address, _ ->
                when (++calls) {
                    1 -> Reply(address, playlist.toByteArray())
                    2 -> part(0)
                    3 -> bad
                    else -> error("Invalid range was retried or accepted")
                }
            }
            assertTrue(runCatching { mux(client) }.exceptionOrNull() is IOException)
            assertEquals(3, calls)
            assertFalse(files.root.resolve("text.vtt").exists())
        }
        for (invalid in listOf(
            playlist.replace("all.vtt", "all.mp4"),
            playlist.replace("@${ranges[1].start}", "@1"),
            playlist.replace("BYTERANGE:${ranges[2].length}", "BYTERANGE:8000000"),
            playlist.replace("#EXT-X-ENDLIST", "#EXT-X-KEY:METHOD=AES-128,URI=\"file\"\n#EXT-X-ENDLIST")
        )) {
            var calls = 0
            val client = NativeHlsClient { address, _ -> calls++; Reply(address, invalid.toByteArray()) }
            val failure = runCatching { mux(client) }.exceptionOrNull()
            assertTrue(failure is IOException || failure is ProtectedMedia)
            assertEquals(1, calls)
        }
    }

    @Test fun denialsAreTerminalAndRestrictedHeadersFollowEachDestination(): Unit = runBlocking {
        val target = "https://www.youtube.com/example/es.vtt"
        for (code in listOf(401, 403, 429)) {
            val plan = selection(index)
            val caption = checkNotNull(plan.captions).copy(headers = mapOf("Accept" to "text/vtt",
                "Range" to "bytes=0-99", "Cookie" to "omit", "Authorization" to "omit"))
            var calls = 0
            val client = NativeHlsClient { address, headers ->
                calls++
                if (address == index) {
                    assertEquals(mapOf("Accept" to "text/vtt"), headers)
                    Reply(index, playlist.replace("all.vtt", target).toByteArray())
                } else {
                    assertEquals(target, address)
                    assertEquals(mapOf("Accept" to "text/vtt", "Range" to ranges[0].header,
                        "YouTube-Restrict" to "Strict"), headers)
                    Reply(address, byteArrayOf(), status = code)
                }
            }
            val failure = runCatching { mux(client, plan.copy(captions = caption)) }.exceptionOrNull()
            assertEquals(code, (failure as? NativeHttpError)?.status)
            assertEquals(2, calls)
            assertFalse(files.root.resolve("text.vtt").exists())
        }
    }

    @Test fun documentsShareTheWireBudgetAndCheckBothGzipLimitsAndLengths(): Unit = runBlocking {
        val plain = "x".repeat(4096)
        val packed = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(plain.toByteArray()) } }.toByteArray()
        suspend fun load(reply: Reply, limit: Int = plain.length) =
            NativeHlsClient { _, _ -> reply }.transferDocument(index, limit, emptyMap())
        var now = 0L
        val rate = NativeBandwidth(1, { now }) { ms -> now += ms * 1_000_000 }
        withContext(rate) {
            assertEquals(plain, load(Reply(index, packed, coding = "gzip")))
            assertEquals(plain, load(Reply(index, plain.toByteArray())))
        }
        val expected = (plain.length + packed.size) * 1_000_000_000L / 1024
        assertTrue("charged $now ns, expected $expected", now in expected..expected + 1_000_000L)
        val huge = Reply(index, packed, coding = "gzip", declared = 4097)
        assertTrue(runCatching { load(huge) }.exceptionOrNull() is NativeLimit)
        assertTrue(huge.disconnected && !huge.opened)
        val compressed = Reply(index, packed, coding = "gzip", declared = -1)
        assertTrue(runCatching { load(compressed, 512) }.exceptionOrNull() is NativeLimit)
        val short = Reply(index, packed, coding = "gzip", declared = packed.size + 1L)
        assertTrue(runCatching { load(short) }.exceptionOrNull() is EOFException)
        assertTrue(runCatching { load(Reply(index, packed, 206)) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { load(Reply(index, packed, coding = "br")) }.exceptionOrNull() is IOException)
    }

    @Test fun cancellingAReadClosesTheSocketWithoutConsumingARetry(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val reply = object : Reply(index, byteArrayOf(), declared = -1L) {
            override fun disconnect() { super.disconnect(); finish.countDown() }
            override fun getInputStream() = object : InputStream() {
                override fun read(): Int = error("Expected a block")
                override fun read(buffer: ByteArray, off: Int, size: Int): Int {
                    started.complete(Unit)
                    check(finish.await(5, TimeUnit.SECONDS))
                    throw EOFException()
                }
            }
        }
        var calls = 0
        val client = NativeHlsClient { _, _ -> calls++; reply }
        withTimeout(5_000L) {
            val job = launch { mux(client) }
            started.await()
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
        assertTrue(reply.disconnected)
        assertEquals(1, calls)
        assertFalse(files.root.resolve("text.vtt").exists())
    }
}
