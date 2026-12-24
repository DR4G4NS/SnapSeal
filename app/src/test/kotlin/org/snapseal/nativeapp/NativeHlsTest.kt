package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** HTTP replies are supplied in memory. All output belongs to TemporaryFolder. */
class NativeHlsTest {
    @get:Rule val files = TemporaryFolder()
    private val root = "https://test.example.org/vod/"
    private val source = Source(root + "index.m3u8?signature=transient", mapOf(
        "user-agent" to "SnapSeal", "Accept" to "*/*", "Authorization" to "never",
        "Cookie" to "never", "Range" to "bytes=22-25", "Origin" to "http://example.org",
        "Accept-Language" to "invalid\r\nextra"
    ), "m3u8_native")

    private class Reply(
        url: String, val body: ByteArray, val code: Int = 200, val range: String? = null,
        val declared: Long = body.size.toLong(), val block: InputStream? = null,
        val onDisconnect: () -> Unit = {}, val etag: String? = null
    ) : HttpURLConnection(URI(url).toURL()) {
        var disconnects = 0
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String?): String? = when (name) {
            "Content-Range" -> range
            "ETag" -> etag
            else -> null
        }
        override fun getContentLengthLong() = declared
        override fun getInputStream(): InputStream = block ?: ByteArrayInputStream(body)
        override fun disconnect() {
            disconnects++
            onDisconnect()
        }
    }

    private class Requests(private val respond: (String, Map<String, String>) -> Reply) {
        val sent = mutableListOf<Pair<String, Map<String, String>>>()
        val replies = mutableListOf<Reply>()
        val client = NativeHlsClient { address, headers ->
            sent += address to headers
            respond(address, headers).also { replies += it }
        }
        fun allClosed() = assertTrue(replies.all { it.disconnects == 1 })
    }

    private fun ts(value: Int): ByteArray = ByteArray(188) { value.toByte() }.apply {
        this[0] = 0x47
        this[1] = 0x40
        this[2] = 0x21
        this[3] = 0x10
    }

    private fun atom(type: String, value: ByteArray = byteArrayOf()) = ByteBuffer.allocate(8 + value.size)
        .putInt(8 + value.size).put(type.toByteArray()).put(value).array()

    private fun vod(vararg segments: String) = ("#EXTM3U\n" +
        segments.joinToString("\n") { "#EXTINF:3,\n$it" } + "\n#EXT-X-ENDLIST\n").toByteArray()

    private suspend inline fun <reified T : Throwable> rejects(block: () -> Unit) {
        try { block() } catch (error: Throwable) {
            if (error is T) return
            throw error
        }
        throw AssertionError("Expected ${T::class.simpleName}")
    }

    @Test fun hlsScopeTravelsFromRedirectToTimelineAndDownloadWithoutHeaders(): Unit = runBlocking {
        val option = "{\$quality}"
        val parent = """
            #EXTM3U
            #EXT-X-DEFINE:QUERYPARAM="quality"
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,CODECS="avc1.42001f,mp4a.40.2"
            $option.m3u8
        """.trimIndent()
        val child = """
            #EXTM3U
            #EXT-X-DEFINE:IMPORT="quality"
            #EXTINF:3,
            $option.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val packet = ts(1) + ts(2)
        val requests = Requests { url, headers ->
            assertEquals(setOf("User-Agent", "Accept"), headers.keys)
            when (url) {
                source.url -> Reply(root + "master.m3u8?quality=high", parent.toByteArray())
                root + "high.m3u8" -> Reply(url, child.toByteArray())
                root + "high.ts" -> Reply(url, packet)
                else -> error("Unexpected request")
            }
        }
        val row = requests.client.expand(source, inspectTimeline = true).single()
        assertEquals(3.0, row.getDouble("duration"), 0.0001)
        assertFalse(row.getBoolean("is_live"))
        val media = Metadata.read(org.json.JSONObject().put("title", "HLS")
            .put("formats", org.json.JSONArray().put(row)), source.url, true)
        val choice = media.nativePlan(media.formats.first { !it.audio }, true)!!.primary
        val file = requests.client.download(choice.source, files.root, "main", 0) {}
        assertArrayEquals(packet, file.readBytes())
        assertEquals(listOf(source.url, root + "high.m3u8", root + "high.m3u8", root + "high.ts"),
            requests.sent.map { it.first })
        requests.allClosed()
    }

    @Test fun followsFinalPublicPathAndNeverInheritsPrivateHeaders(): Unit = runBlocking {
        val final = "https://static.example.net/movie/manifest.m3u8"
        val packet = ts(1) + ts(2)
        val calls = Requests { address, headers ->
            assertEquals(mapOf("Accept" to "*/*", "User-Agent" to "SnapSeal"), headers)
            when (address) {
                source.url -> Reply(final, vod("file.ts"))
                "https://static.example.net/movie/file.ts" -> Reply(address, packet)
                else -> error("Unexpected request")
            }
        }
        val format = calls.client.expand(source).single()
        assertEquals(final, format.getString("url"))
        assertEquals(2, format.getJSONObject("http_headers").length())
        val samples = mutableListOf<TransferProgress>()
        val result = calls.client.download(source, files.root, "video", 0) { samples.add(it) }
        assertEquals("video.hls.ts", result.name)
        assertArrayEquals(packet, result.readBytes())
        assertTrue(samples.last().finishing)
        assertEquals(packet.size.toLong(), samples.last().downloadedBytes)
        assertEquals(packet.size.toLong(), samples.last().totalBytes)
        calls.allClosed()
    }

    @Test fun standaloneMasterUsesOneChildToDistinguishLiveFromCompletedWithoutLoadingMedia() = runBlocking {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="en",NAME="English",URI="en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=640x360,AUDIO="en"
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,AUDIO="en"
            high.m3u8
        """.trimIndent().toByteArray()
        for (live in listOf(true, false)) {
            val leaf = if (live)
                "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:4\n#EXTINF:3,\n4.ts\n".toByteArray() else vod("a.ts", "b.ts")
            val calls = Requests { address, headers ->
                assertEquals(mapOf("Accept" to "*/*", "User-Agent" to "SnapSeal"), headers)
                when (address) {
                    source.url -> Reply(address, master)
                    root + "high.m3u8" -> Reply(address, leaf)
                    else -> error("Unexpected request for a second quality or a segment")
                }
            }
            val variants = calls.client.expand(source, inspectTimeline = true)
            assertEquals(3, variants.size)
            assertTrue(variants.all { it.getBoolean("is_live") == live })
            assertTrue(variants.all { it.optInt("duration") == if (live) 0 else 6 })
            assertEquals(2, calls.sent.size)
            calls.allClosed()
        }
        val known = Requests { address, _ -> assertEquals(source.url, address); Reply(address, master) }
        assertEquals(3, known.client.expand(source).size)
        assertEquals(1, known.sent.size)
        known.allClosed()
    }

    @Test fun aMuxedTableChecksOneTimelineOnlyWhenEveryVariantDeclaresBothCodecs() = runBlocking {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2"
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1100000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2"
            high.m3u8
        """.trimIndent()
        for (live in listOf(true, false)) {
            val calls = Requests { address, _ ->
                when (address) {
                    source.url -> Reply(address, master.toByteArray())
                    root + "high.m3u8" -> Reply(address, if (live) "#EXTM3U\n#EXTINF:2,\na.ts\n".toByteArray()
                        else vod("a.ts", "b.ts"))
                    else -> error("Unexpected segment")
                }
            }
            val table = calls.client.expand(source, confirmMuxed = true)
            assertEquals(2, calls.sent.size)
            assertTrue(table.declaresMuxedHls())
            assertTrue(table.all { it.getBoolean("is_live") == live })
            calls.allClosed()
        }
        for (incomplete in listOf(master.replaceFirst(",mp4a.40.2", ""),
            master.replaceFirst("avc1.4d401e,", ""), master.replaceFirst("RESOLUTION=640x360,", ""))) {
            val calls = Requests { address, _ ->
                assertEquals(source.url, address)
                Reply(address, incomplete.toByteArray())
            }
            val table = calls.client.expand(source, confirmMuxed = true)
            assertFalse(table.declaresMuxedHls())
            assertEquals(1, calls.sent.size)
        }
    }

    @Test fun standaloneTimelineDoesNotFollowAnotherMasterOrIgnoreProtection(): Unit = runBlocking {
        val top = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=300000\nchild.m3u8\n".toByteArray()
        val guarded = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:3,\nx.ts\n".toByteArray()
        val replies = listOf(top, guarded, byteArrayOf())
        for ((i, child) in replies.withIndex()) {
            val requests = Requests { address, _ ->
                if (address == source.url) Reply(address, top) else {
                    assertEquals(root + "child.m3u8", address)
                    Reply(address, child, code = if (i == 2) 403 else 200)
                }
            }
            when (i) {
                0 -> rejects<IOException> { requests.client.expand(source, true) }
                1 -> rejects<ProtectedMedia> { requests.client.expand(source, true) }
                else -> rejects<NativeHttpError> { requests.client.expand(source, true) }
            }
            assertEquals(2, requests.sent.size)
            requests.allClosed()
        }
    }

    @Test fun liveAndProtectedPlaylistsNeverFetchMedia(): Unit = runBlocking {
        var manifest = "#EXTM3U\n#EXTINF:3,\nlive.ts"
        val calls = Requests { address, _ ->
            assertEquals(source.url, address)
            Reply(address, manifest.toByteArray())
        }
        assertTrue(calls.client.expand(source).single().getBoolean("is_live"))
        rejects<IllegalStateException> { calls.client.download(source, files.root, "main", 0) {} }
        manifest += "\n#EXT-X-KEY:METHOD=AES-128,URI=\"a.key\"\n#EXT-X-ENDLIST"
        rejects<ProtectedMedia> { calls.client.expand(source) }
        rejects<ProtectedMedia> { calls.client.download(source, files.root, "main", 0) {} }
        assertTrue(files.root.list().orEmpty().isEmpty())
        calls.allClosed()
    }

    @Test fun unsafeRedirectAndOversizeManifestFailBeforePublication(): Unit = runBlocking {
        val bad = Requests { _, _ -> Reply("https://127.0.0.1/not-public", vod("a.ts")) }
        rejects<IOException> { bad.client.expand(source) }
        bad.allClosed()
        val huge = Requests { url, _ -> Reply(url, byteArrayOf(), declared = NATIVE_HLS_MANIFEST_LIMIT + 1L) }
        rejects<NativeLimit> { huge.client.expand(source) }
        huge.allClosed()
    }

    @Test fun mapAndExplicitAndImplicitRangesYieldOneFragmentedTrack(): Unit = runBlocking {
        val init = atom("ftyp", "iso6".toByteArray()) + atom("moov", atom("trak"))
        val one = atom("moof", atom("traf")) + atom("mdat", byteArrayOf(11, 22, 33))
        val two = atom("moof") + atom("mdat", byteArrayOf(44, 55))
        val whole = init + one + two
        val index = """
            #EXTM3U
            #EXT-X-MAP:URI="v.mp4",BYTERANGE="${init.size}@0"
            #EXTINF:6,
            #EXT-X-BYTERANGE:${one.size}@${init.size}
            v.mp4
            #EXT-X-MAP:URI="v.mp4",BYTERANGE="${init.size}@0"
            #EXTINF:5.9,
            #EXT-X-BYTERANGE:${two.size}
            v.mp4
            #EXT-X-ENDLIST
        """.trimIndent()
        val calls = Requests { url, headers ->
            if (url == source.url) Reply(url, index.toByteArray()) else {
                assertEquals(root + "v.mp4", url)
                val (start, end) = headers.getValue("Range").substringAfter('=').split('-').map { it.toInt() }
                Reply(url, whole.copyOfRange(start, end + 1), 206, "bytes $start-$end/${whole.size}")
            }
        }
        val samples = mutableListOf<TransferProgress>()
        val result = calls.client.download(source, files.root, "main", 0) { samples.add(it) }
        assertEquals("main.hls.mp4", result.name)
        assertArrayEquals(whole, result.readBytes())
        assertEquals(4, calls.sent.size)
        assertTrue(samples.all { !it.estimated && it.totalBytes == whole.size.toLong() })
        assertTrue(samples.zipWithNext().all { (a, b) -> a.downloadedBytes <= b.downloadedBytes })
        calls.allClosed()
    }

    // The two one-program sections from our synthetic segments/seg-0.ts.
    // Keep their real checksums, with 0xff stuffing to packet boundaries.
    private fun table(hex: String) = ByteArray(188) { -1 }.apply {
        hex.split(' ').forEachIndexed { i, value -> this[i] = value.toInt(16).toByte() }
    }
    private val pat = table("47 40 00 10 00 00 b0 0d 00 01 c1 00 00 00 01 f0 00 2a b1 04 b2")
    private val pmt = table("47 50 00 10 00 02 b0 17 00 01 c1 00 00 e1 00 f0 00 1b e1 00 f0 00 0f e1 01 f0 00 2f 44 b9 9b")

    @Test fun transportMapByRangeIsCommittedOnceAndRestoredBeforeTheRemainingMedia(): Unit = runBlocking {
        val index = """
            #EXTM3U
            #EXT-X-MAP:URI="data",BYTERANGE="376@0"
            #EXTINF:1,
            #EXT-X-BYTERANGE:188@376
            data
            #EXT-X-MAP:URI="data",BYTERANGE="376@0"
            #EXTINF:1,
            #EXT-X-BYTERANGE:188
            data
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()
        val media = ts(7).apply { this[1] = 0x41; this[2] = 0 }
        val whole = pat + pmt + media + media
        var interrupted = true
        val calls = Requests { url, headers ->
            if (url == source.url) Reply(url, index) else {
                assertEquals(root + "data", url)
                val (start, end) = headers.getValue("Range").substringAfter('=').split('-').map { it.toInt() }
                val bytes = whole.copyOfRange(start, end + 1)
                if (interrupted && start == 564) Reply(url, byteArrayOf(), code = 404)
                else Reply(url, bytes, 206, "bytes $start-$end/${whole.size}", block = object : ByteArrayInputStream(bytes) {
                    override fun read(buffer: ByteArray, off: Int, len: Int): Int = super.read(buffer, off, minOf(1, len))
                })
            }
        }
        rejects<NativeHttpError> { calls.client.download(source, files.root, "main", 0) {} }
        assertArrayEquals(pat + pmt + media, files.root.resolve("main.hls.part").readBytes())
        interrupted = false
        val progress = mutableListOf<TransferProgress>()
        val result = calls.client.download(source, files.root, "main", 0) { progress += it }
        assertEquals("main.hls.ts", result.name)
        assertArrayEquals(whole, result.readBytes())
        assertEquals(564L, progress.first().downloadedBytes)
        assertEquals(752L, progress.last().totalBytes)
        assertEquals(listOf("bytes=0-375", "bytes=376-563", "bytes=564-751", "bytes=564-751"),
            calls.sent.mapNotNull { it.second["Range"] })
        calls.allClosed()
    }

    @Test fun transportMapNeedsCompleteMatchingTablesBeforeOpeningAnyMedia(): Unit = runBlocking {
        val index = "#EXTM3U\n#EXT-X-MAP:URI=\"init\"\n#EXTINF:1,\nfile.ts\n#EXT-X-ENDLIST".toByteArray()
        val invalid = listOf(
            pat, pmt + pat, pat + ts(3), pat + pmt.copyOf(187),
            pat + pmt.clone().apply { this[2] = 1 }, // Wrong PMT PID
            pat.clone().apply { this[4] = -1 } + pmt, // Pointer past packet boundary
            pat + pmt.clone().apply { this[3] = 0x30; this[4] = -1 }, // Oversize adaptation
            pat + pmt.clone().apply { this[30] = 0 }, // Invalid checksum
            pat.clone().apply { this[21] = 0 } + pmt, // Trailing section after a valid PAT
            pat + pmt + ts(1), pat + pmt + pat + pmt
        )
        for ((i, init) in invalid.withIndex()) {
            val client = NativeHlsClient(3) { url, _ -> when (url) {
                source.url -> Reply(url, index)
                root + "init" -> Reply(url, init)
                else -> error("Media opened for invalid map $i")
            } }
            val dir = files.newFolder("invalid-$i")
            rejects<IOException> { client.download(source, dir, "main", 0) {} }
            assertEquals(0L, dir.resolve("main.hls.part").length())
        }
    }

    @Test fun transportMapDoesNotRelaxDashOrPermitSwitchingContainers(): Unit = runBlocking {
        val index = "#EXTM3U\n#EXT-X-MAP:URI=\"init\"\n#EXTINF:1,\npart\n#EXT-X-ENDLIST"
        val hls = parseNativeHls(index, source.url)
        val dash = NativeHlsPlan(root + "track.mpd", emptyList(), emptyList(), hls.parts, true, 0)
        // An adaptation field and one byte of pointer stuffing change the
        // section offset, but must leave the table and its checksum intact.
        val tables = pat + pmt.clone().apply {
            pmt.copyInto(this, 8, 5, size - 3)
            this[3] = 0x30
            this[4] = 1
            this[5] = 0
            this[6] = 1
            this[7] = -1
        }
        val calls = Requests { url, _ -> when (url) {
            root + "init" -> Reply(url, tables)
            root + "part" -> Reply(url, atom("moof") + atom("mdat", byteArrayOf(5)))
            else -> error("Unexpected request")
        } }
        rejects<IOException> { calls.client.downloadPlan(dash, source, files.root, "video", 0) {} }
        assertEquals(listOf(root + "init"), calls.sent.map { it.first })
        rejects<IOException> { calls.client.downloadPlan(hls, source, files.root, "main", 0) {} }
        assertArrayEquals(tables, files.root.resolve("main.hls.part").readBytes())
        calls.allClosed()
    }

    @Test fun externallyParsedPlanDoesNotFetchTheDashManifest(): Unit = runBlocking {
        val init = atom("moov", atom("trak"))
        val media = atom("moof") + atom("mdat", "payload".toByteArray())
        val plan = NativeHlsPlan(root + "index.mpd", emptyList(), emptyList(), listOf(
            NativeHlsPart(root + "init.mp4", null, 0.0, init = true),
            NativeHlsPart(root + "one.m4s", null, 3.0)
        ), ended = true, sequence = 0)
        val calls = Requests { url, _ -> when (url) {
            root + "init.mp4" -> Reply(url, init)
            root + "one.m4s" -> Reply(url, media)
            else -> error("No manifest request expected")
        } }
        val output = calls.client.downloadPlan(plan, source, files.root, "video", 0) {}
        assertArrayEquals(init + media, output.readBytes())
        assertEquals(2, calls.sent.size)
        calls.allClosed()
    }

    @Test fun aServerIgnoringOrMisreportingRangeCannotCommitASegment(): Unit = runBlocking {
        val uri = root + "item.ts"
        val index = vod("#EXT-X-BYTERANGE:188@188\nitem.ts")
        val packet = ts(2)
        for (bad in listOf(Reply(uri, packet + packet), Reply(uri, packet, 206, "bytes 0-187/376"),
            Reply(uri, packet, 206, "bytes 188-375/374"),
            Reply(uri, packet.copyOf(180), 206, "bytes 188-375/376", declared = 188))) {
            val calls = Requests { url, _ -> if (url == source.url) Reply(url, index) else
                Reply(uri, bad.body, bad.code, bad.range, bad.declared) }
            rejects<IOException> { calls.client.download(source, files.root, "main", 0) {} }
            calls.allClosed()
            assertTrue(files.root.listFiles().orEmpty().none { it.name.endsWith(".ts") })
        }
    }

    @Test fun retryStartsAtTheBeginningOfOnlyTheFailedFragment(): Unit = runBlocking {
        val a = ts(7)
        val b = ts(8) + ts(9)
        var tries = 0
        val calls = Requests { url, _ -> when (url) {
            source.url -> Reply(url, vod("first.ts", "next.ts"))
            root + "first.ts" -> Reply(url, a)
            else -> if (++tries == 1) Reply(url, b.copyOf(188), declared = b.size.toLong()) else Reply(url, b)
        } }
        val result = calls.client.download(source, files.root, "video", 0) {}
        assertArrayEquals(a + b, result.readBytes())
        assertEquals(1, calls.sent.count { it.first == root + "first.ts" })
        assertEquals(2, tries)
        calls.allClosed()
    }

    @Test fun aTruncatedLeafIsRetriedBeforeOpeningAnyMedia(): Unit = runBlocking {
        var reads = 0
        val data = vod("file.ts")
        val calls = Requests { address, _ ->
            if (address != source.url) Reply(address, ts(1))
            else if (++reads == 1) Reply(address, data.copyOf(13), declared = data.size.toLong())
            else Reply(address, data)
        }
        val result = calls.client.download(source, files.root, "main", 0) {}
        assertArrayEquals(ts(1), result.readBytes())
        assertEquals(listOf(source.url, source.url, root + "file.ts"), calls.sent.map { it.first })
        calls.allClosed()
        val blocked = Requests { address, _ -> Reply(address, data, code = 403) }
        rejects<NativeHttpError> { blocked.client.download(source, files.root, "main", 0) {} }
        assertEquals(1, blocked.sent.size)
        blocked.allClosed()
    }

    @Test fun selectedCaptionsRetryOnlyTheFailedVttAndNeverRestartTheVideo(): Unit = runBlocking {
        val calls = Requests { url, _ ->
            if (url == source.url) Reply(url, vod("main.ts")) else Reply(url, ts(1))
        }
        val text = Subtitle("es", "Español", root + "es.m3u8", ext = "hls-vtt")
        val plan = NativePlan(Clip(source.url, "Prueba"), Format("MP4", "v", false, subtitle = "es"),
            NativeStream("v", source, "mp4", video = true), null, text, "")
        val reads = mutableListOf<String>()
        class Captured : RuntimeException()
        val transfer = NativeTransfer(0, false, { dir, _, _ ->
            assertArrayEquals(ts(1), dir.resolve("main.hls.ts").readBytes())
            val captions = dir.resolve("text.vtt").readText()
            assertTrue("Primero" in captions && "Segundo" in captions)
            throw Captured()
        }, segments = calls.client, readDocument = { url, _, _ ->
            val name = url.substringAfterLast('/')
            reads += name
            when (name) {
                "es.m3u8" -> String(vod("one.vtt", "two.vtt"))
                "one.vtt" -> "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nPrimero\n"
                "two.vtt" -> if (reads.count { it == name } == 1) throw NativeHttpError(503)
                    else "WEBVTT\n\n00:00:03.000 --> 00:00:04.000\nSegundo\n"
                else -> error("Unexpected text")
            }
        })
        rejects<Captured> { transfer.save(plan, files.root) {} }
        assertEquals(listOf("es.m3u8", "one.vtt", "two.vtt", "two.vtt"), reads)
        assertEquals(listOf(source.url, root + "main.ts"), calls.sent.map { it.first })
        calls.allClosed()
    }

    @Test fun differentRangeRevisionAfterPauseCannotBeAppended(): Unit = runBlocking {
        val index = vod("#EXT-X-BYTERANGE:188@0\nfilm.ts", "#EXT-X-BYTERANGE:188\nfilm.ts")
        val firstTag = "\"private-response-validator\""
        var restored = false
        val calls = Requests { url, headers ->
            when {
                url == source.url -> Reply(url, index)
                headers["Range"] == "bytes=0-187" -> Reply(url, ts(1), 206, "bytes 0-187/376", etag = firstTag)
                !restored -> throw NativeHttpError(403)
                else -> Reply(url, ts(2), 206, "bytes 188-375/376", etag = "\"changed\"")
            }
        }
        rejects<NativeHttpError> { calls.client.download(source, files.root, "video", 0) {} }
        val sidecar = files.root.resolve("video.hls.state").readBytes()
        assertFalse(String(sidecar, Charsets.ISO_8859_1).contains(firstTag))
        assertEquals(188L, files.root.resolve("video.hls.part").length())
        restored = true
        rejects<IOException> { calls.client.download(source, files.root, "video", 0) {} }
        assertEquals(0L, files.root.resolve("video.hls.part").length())
        assertFalse(files.root.resolve("video.hls.ts").exists())
        assertEquals(2, calls.sent.count { it.second["Range"] == "bytes=188-375" })
        calls.allClosed()
    }

    @Test fun cancellationDisconnectsAndRecoversOnlyVerifiedFragments(): Unit = runBlocking {
        val index = vod("a.ts?signature=one", "b.ts?signature=two")
        val opened = CompletableDeferred<Unit>()
        val released = CountDownLatch(1)
        val blocked = object : InputStream() {
            override fun read(): Int = error("Bulk reads only")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                opened.complete(Unit)
                check(released.await(8, TimeUnit.SECONDS))
                throw IOException("Stopped")
            }
        }
        val a = ts(10)
        val b = ts(20)
        var pause = true
        val calls = Requests { url, _ -> when {
            url == source.url -> Reply(url, index)
            url.startsWith(root + "a.ts") -> Reply(url, a)
            pause -> Reply(url, b, block = blocked, onDisconnect = { released.countDown() })
            else -> Reply(url, b)
        } }
        val job = launch { calls.client.download(source, files.root, "video", 0) {} }
        withTimeout(5_000) { opened.await() }
        withTimeout(5_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        val state = files.root.resolve("video.hls.state").readBytes()
        assertFalse(String(state, Charsets.ISO_8859_1).contains("signature"))
        assertFalse(String(state, Charsets.ISO_8859_1).contains("https"))
        assertArrayEquals(a, files.root.resolve("video.hls.part").readBytes())
        pause = false
        val samples = mutableListOf<TransferProgress>()
        val output = calls.client.download(source, files.root, "video", 0) { samples += it }
        assertEquals(a.size.toLong(), samples.first().savedBytes)
        assertEquals(50, samples.first().savedPercent)
        assertTrue(samples.all { it.reusedBytes == a.size.toLong() })
        assertArrayEquals(a + b, output.readBytes())
        assertEquals(1, calls.sent.count { it.first.startsWith(root + "a.ts") })
        assertEquals(2, calls.sent.count { it.first.startsWith(root + "b.ts") })
        calls.allClosed()
    }

    @Test fun corruptCheckpointsAndChangedPlaylistsCannotMixDifferentMedia(): Unit = runBlocking {
        val a = ts(10)
        val b = ts(20)
        val c = ts(30)
        var index = vod("a.ts", "b.ts")
        val calls = Requests { url, _ -> Reply(url, when (url) {
            source.url -> index
            root + "a.ts" -> a
            root + "b.ts" -> b
            root + "c.ts" -> c
            else -> error("Unexpected request")
        }) }
        val first = calls.client.download(source, files.root, "main", 0) {}
        RandomAccessFile(first, "rw").use {
            it.seek(a.size + 18L)
            it.writeByte(121)
        }
        val repaired = calls.client.download(source, files.root, "main", 0) {}
        assertArrayEquals(a + b, repaired.readBytes())
        assertEquals(1, calls.sent.count { it.first == root + "a.ts" })
        assertEquals(2, calls.sent.count { it.first == root + "b.ts" })
        index = vod("a.ts", "c.ts")
        val changed = calls.client.download(source, files.root, "main", 0) {}
        assertArrayEquals(a + c, changed.readBytes())
        assertEquals(2, calls.sent.count { it.first == root + "a.ts" })
        calls.allClosed()
    }

    @Test fun rejectsEncryptedBoxesScrambledTsAndTruncatedPackets(): Unit = runBlocking {
        val encrypted = atom("ftyp", "iso6".toByteArray()) + atom("moov", atom("pssh"))
        val init = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:1,\nvideo.m4s\n#EXT-X-ENDLIST"
        val calls = Requests { url, _ -> when (url) {
            source.url -> Reply(url, init.toByteArray())
            root + "init.mp4" -> Reply(url, encrypted)
            else -> error("Encrypted initialization must stop all further requests")
        } }
        rejects<ProtectedMedia> { calls.client.download(source, files.root, "main", 0) {} }
        calls.allClosed()
        val scrambled = ts(12).apply { this[3] = 0x90.toByte() }
        var bytes = scrambled
        val media = Requests { url, _ -> Reply(url, if (url == source.url) vod("video.ts") else bytes) }
        rejects<ProtectedMedia> { media.client.download(source, files.root, "main", 0) {} }
        for (body in listOf(ts(2).copyOf(182), "<!DOCTYPE html>".toByteArray(), byteArrayOf())) {
            bytes = body
            rejects<IOException> { media.client.download(source, files.root, "main", 0) {} }
        }
        assertEquals(0L, files.root.resolve("main.hls.part").length())
        media.allClosed()
    }

    @Test fun packedAacCrossesEveryBufferBoundaryAndHonorsTheRateLimit(): Unit = runBlocking {
        val frame = byteArrayOf(-1, -15, 0x50, 0x80.toByte(), 1, 0x7f, -4, 1, 2, 3, 4)
        val tag = byteArrayOf(0x49, 0x44, 0x33, 4, 0, 0, 0, 0, 0, 0)
        val bytes = tag + ByteArray(frame.size * 24) { frame[it % frame.size] }
        val stream = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
        }
        val calls = Requests { url, _ ->
            if (url == source.url) Reply(url, vod("track.aac")) else Reply(url, bytes, block = stream)
        }
        val begin = System.nanoTime()
        val result = calls.client.download(source, files.root, "audio", 1) {}
        assertTrue(System.nanoTime() - begin >= 230_000_000L)
        assertEquals("audio.hls.aac", result.name)
        assertArrayEquals(bytes, result.readBytes())
        calls.allClosed()
    }
}
