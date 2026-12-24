package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The same synthetic fMP4 bytes used by the Android demuxer test, served from memory.
 * Neither the manifest nor any segment is sent to a network connection. */
class NativeDashTransferTest {
    @get:Rule val files = TemporaryFolder()
    private val root = "https://media.example.org/fixture/"
    private val source = Source(root + "clip.mpd", mapOf("Cookie" to "omit", "Accept" to "*/*"), "dash")
    private val xml = segmentFixture("clip.mpd").decodeToString()

    private class Reply(url: String, val payload: ByteArray, val range: NativeHlsRange? = null) :
        HttpURLConnection(URI(url).toURL()) {
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = if (range == null) 200 else 206
        override fun getHeaderField(key: String?) = when {
            key.equals("ETag", true) -> "revision-a"
            key.equals("Content-Range", true) && range != null -> "bytes ${range.start}-${range.end}/${payload.size}"
            else -> null
        }
        override fun getContentLengthLong() = range?.length ?: payload.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(payload, range?.start?.toInt() ?: 0,
            contentLengthLong.toInt())
        override fun disconnect() = Unit
    }

    private fun names(id: Int) = listOf("init-$id.m4s") + (1..3).map { "frag-$id-$it.m4s" }
    private fun bytes(id: Int) = names(id).map { segmentFixture(it) }
    private fun assemble(chunks: List<ByteArray>) = chunks.fold(ByteArray(0)) { all, data -> all + data }

    @Test fun oneSnapshotSuppliesTheOriginalVideoAndAudioInCorrectOrder(): Unit = runBlocking {
        val tracks = NativeDash.parse(source, xml)
        assertEquals(listOf("dash-0-0", "dash-1-1"), tracks.map { it.format.text("format_id") })
        assertArrayEquals(doubleArrayOf(.992, 1.024, .984),
            tracks[1].segments.drop(1).map { it.duration }.toDoubleArray(), .000001)
        val directory = files.newFolder()
        for (id in 0..1) {
            val data = names(id).zip(bytes(id)).toMap()
            val requests = mutableListOf<String>()
            val client = NativeHlsClient { url, headers ->
                assertFalse(headers.containsKey("Cookie"))
                assertFalse(headers.containsKey("Range"))
                val name = url.removePrefix(root)
                requests += name
                Reply(url, data.getValue(name))
            }
            val stream = NativeStream("ssm.0011223344556677.dash-$id-$id", source,
                if (id == 0) "mp4" else "m4a", video = id == 0, audio = id == 1)
            val output = NativeDash.downloadTrack(stream, tracks, directory,
                if (id == 0) "video" else "audio", 0, {}, client)
            assertEquals(names(id), requests)
            assertArrayEquals(assemble(bytes(id)), output.readBytes())
        }
    }

    private fun rangeList(chunks: List<ByteArray>): Pair<String, List<NativeHlsRange>> {
        var at = 0L
        val spans = chunks.map { data -> NativeHlsRange(at, data.size.toLong()).also { at += it.length } }
        val declarations = spans.mapIndexed { index, span ->
            val field = "${span.start}-${span.end}"
            if (index == 0) """<Initialization range="$field"/>""" else """<SegmentURL mediaRange="$field"/>"""
        }
        val manifest = """<MPD mediaPresentationDuration="PT3S"><Period>
            <SegmentList timescale="1000" duration="1000">${declarations.joinToString("")}</SegmentList>
            <AdaptationSet mimeType="video/mp4"><Representation id="v" height="64">
            <BaseURL>combined.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>"""
        return manifest to spans
    }

    @Test fun sharedResourceReadsInclusiveRangesAndResumesOnlyUncommittedFragments(): Unit = runBlocking {
        val chunks = bytes(0)
        val payload = assemble(chunks)
        val (manifest, spans) = rangeList(chunks)
        val dir = files.newFolder()
        val stream = NativeStream("dash-0-v", source, "mp4", video = true)
        val calls = mutableListOf<String>()
        var fail = true
        var reads = 0
        val client = NativeHlsClient { url, headers ->
            assertEquals(root + "combined.mp4", url)
            val range = spans.single { it.header == headers["Range"] }
            calls += range.header
            if (range == spans[2] && fail) throw IOException("Simulated interruption")
            Reply(url, payload, range)
        }
        suspend fun collect() = NativeDash.download(stream, dir, "video", 0, {}, client) { address, _, _ ->
            assertEquals(source.url, address)
            reads++
            manifest
        }
        val first = runCatching { collect() }.exceptionOrNull()
        assertTrue(first is IOException)
        assertEquals(spans.take(3).map { it.header }, calls)
        fail = false
        calls.clear()
        assertArrayEquals(payload, collect().readBytes())
        assertEquals(spans.drop(2).map { it.header }, calls)
        assertEquals(2, reads)
    }

    @Test fun aServerIgnoringTheByteRangeCannotSupplyTheWholeResourceRepeatedly(): Unit = runBlocking {
        val chunks = bytes(0)
        val payload = assemble(chunks)
        val tracks = NativeDash.parse(source, rangeList(chunks).first)
        var attempts = 0
        val client = NativeHlsClient { url, _ -> attempts++; Reply(url, payload) }
        val error = runCatching {
            NativeDash.downloadTrack(NativeStream("dash-0-v", source, "mp4"), tracks,
                files.newFolder(), "video", 0, {}, client)
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(1, attempts)
    }

    @Test fun aSnapshotFromAnotherManifestOrAnAmbiguousIdCannotRequestASegment(): Unit = runBlocking {
        val rows = NativeDash.parse(source, xml)
        val other = Source(root + "other.mpd", emptyMap(), "dash")
        val client = NativeHlsClient { _, _ -> error("No media access expected") }
        for ((track, snapshot) in listOf(
            NativeStream("dash-0-0", other, "mp4") to rows,
            NativeStream("dash-0-0", source, "mp4") to rows + rows,
            NativeStream("dash-7-0", source, "mp4") to rows)) {
            val failure = runCatching {
                NativeDash.downloadTrack(track, snapshot, files.newFolder(), "video", 0, {}, client)
            }.exceptionOrNull()
            assertTrue(failure is IOException)
        }
    }

    @Test fun splitTransferParsesOneDocumentAndSuppliesBothLocalFilesToTheMuxer(): Unit = runBlocking {
        val rows = NativeDash.parse(source, xml)
        val data = JSONObject().put("title", "Local").put("duration", 3)
            .put("formats", JSONArray(rows.map { it.format }))
        val media = Metadata.read(data, source.url, true)
        val plan = requireNotNull(media.nativePlan(media.formats.first { !it.audio }, true))
        assertTrue(plan.split)
        assertEquals(plan.primary.source, plan.second?.source)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val segments = (names(0) + names(1)).associateWith { segmentFixture(it) }
        val client = NativeHlsClient { url, _ -> Reply(url, segments.getValue(url.removePrefix(root))) }
        // Deliberately stop at the local FFmpeg boundary. This is a JVM transport
        // test. The Android fixture exercises the actual muxer and MediaExtractor.
        class InputsReady : RuntimeException()
        val transfer = NativeTransfer(0, false, { directory, args, _ ->
            val inputs = args.windowed(2).filter { it.first() == "-i" }.map { File(it.last()) }
            assertEquals(2, inputs.size)
            inputs.forEachIndexed { id, file ->
                assertEquals(directory.canonicalFile, file.canonicalFile.parentFile)
                assertArrayEquals(assemble(bytes(id)), file.readBytes())
            }
            throw InputsReady()
        }, readDocument = { address, _, _ ->
            assertEquals(source.url, address)
            assertEquals(1, reads.incrementAndGet())
            xml
        }, segments = client)
        val result = runCatching { transfer.save(plan, files.newFolder()) {} }.exceptionOrNull()
        if (result !is InputsReady) throw AssertionError("Expected two verified local inputs", result)
        assertEquals(1, reads.get())
    }

    @Test fun aSharedManifestRetriesOnlyTransientFailuresBeforeRequestingMedia(): Unit = runBlocking {
        val plan = NativePlan(Clip(source.url, "Local"), Format("MP4", "dash-0-0+dash-1-1", false),
            NativeStream("dash-0-0", source, "mp4", video = true),
            NativeStream("dash-1-1", source, "m4a", audio = true), null, "")
        var attempts = 0
        val transfer = NativeTransfer(0, false, null,
            segments = NativeHlsClient { _, _ -> error("No media request before the document is available") },
            readDocument = { address, _, _ ->
                assertEquals(source.url, address)
                if (++attempts == 1) throw java.net.SocketTimeoutException()
                throw NativeHttpError(403)
            })
        val error = runCatching { transfer.save(plan, files.root) {} }.exceptionOrNull()
        assertEquals(403, (error as NativeHttpError).status)
        assertEquals(2, attempts)
        assertTrue(files.root.listFiles()!!.isEmpty())
    }
}
