package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URL
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Small synthetic media headers. No HTTP client or file system is used. */
class NativeArchiveTracksTest {
    private val id = "WeatherDemo"
    private val page = "https://archive.org/details/$id"
    private val root = "https://archive.org/download/$id/"
    private val boxSize = 32_768
    private val tag = "\"edition-1\""
    private fun file(name: String, original: String = "", size: Int = boxSize) =
        JSONObject().put("name", name).put("size", size).put("length", 12).put("original", original)
            .put("height", when (name.substringAfterLast('.')) { "mp4" -> 360; "ogv" -> 304; else -> 214 })
    private fun raw(vararg files: JSONObject) = JSONObject().put("metadata", JSONObject()
        .put("identifier", id).put("mediatype", "movies").put("title", "Wind"))
        .put("files", JSONArray(files.toList()))
    private fun source(vararg files: JSONObject) = checkNotNull(NativeArchive.read(id, raw(*files)))
    private fun variants() = arrayOf(file("wind.mov"), file("wind.mp4", "wind.mov"), file("wind.ogv", "wind.mov"))
    private fun single() = source(file("wind.mp4"))
    private fun JSONObject.rows() = getJSONArray("formats").items()
    private fun box(kind: String, body: ByteArray) = ByteBuffer.allocate(body.size + 8)
        .putInt(body.size + 8).put(kind.toByteArray()).put(body).array()
    private fun track(type: String) = box("trak", box("mdia",
        box("hdlr", ByteArray(8) + type.toByteArray() + ByteArray(12))))
    private val prefix = box("ftyp", "isom0000".toByteArray())
    private val video = box("moov", track("vide"))
    private val sound = box("moov", track("vide") + track("soun"))
    private fun ogg(name: String, first: Boolean = true): ByteArray {
        val packet = name.toByteArray(Charsets.ISO_8859_1)
        return "OggS".toByteArray() + byteArrayOf(0, if (first) 2 else 0) + ByteArray(20) +
            byteArrayOf(1, packet.size.toByte()) + packet
    }
    private val theora = ogg("\u0080theora100")
    private val data = ogg("picture-data", false)
    private val mdat = box("mdat", sound.copyOf(20_000))
    private val after = prefix.size + mdat.size

    private inner class Reply(
        address: String, bytes: ByteArray, private val offset: Int = 0,
        private val total: Int = boxSize, private val etag: String? = tag,
        private val mime: String = "application/octet-stream", private val code: Int = 206
    ) : HttpsURLConnection(URL(address)) {
        val body = ByteArrayInputStream(bytes)
        private val size = bytes.size
        var closed = 0
        override fun connect() = Unit
        override fun disconnect() { closed++ }
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun usingProxy() = false
        override fun getContentType() = mime
        override fun getResponseCode() = code
        override fun getHeaderField(name: String?): String? = when (name) {
            "ETag" -> etag
            "Content-Range" -> if (code == 206) "bytes $offset-${offset + size - 1}/$total" else null
            else -> null
        }
        override fun getContentLengthLong() = size.toLong()
        override fun getInputStream() = body
    }

    @Test fun eachVariantNeedsItsOwnEvidenceAndOnlyTheoraAndVideoAreSilent(): Unit = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val replies = Collections.synchronizedList(mutableListOf<Reply>())
        val doc = NativeProviders.publicFiles(page, archiveHeaders = { url, headers, allow ->
            assertTrue(allow(url))
            val ext = url.substringAfterLast('.')
            requests += ext
            assertEquals(if (ext == "ogv") "bytes=0-4095" else "bytes=0-16383", headers["Range"])
            val bytes = when (ext) {
                "mp4" -> prefix + video
                "mov" -> box("wide", ByteArray(0)) + video
                else -> theora + data
            }
            Reply(url, bytes).also { replies += it }
        }) { _, _, _, _ -> raw(*variants()).toString() }
        assertEquals("mp4", requests.first())
        assertEquals(listOf("mov", "mp4", "ogv"), requests.sorted())
        assertTrue(replies.all { it.closed == 1 })
        val item = checkNotNull(doc)
        assertTrue(item.rows().all { it.text("archive_audio") == "silent" && it.text("acodec") == "none" })
        for (canConvert in listOf(true, false)) {
            val parsed = Metadata.read(item, page, canConvert)
            assertEquals(3, parsed.formats.size)
            assertTrue(parsed.additional.isEmpty())
            assertTrue(parsed.formats.all { it.label.endsWith(" · Sin audio") && !it.audio })
            assertTrue(parsed.formats.all { parsed.nativePlan(it, canConvert)?.primary?.audio == false })
        }
    }

    @Test fun oneMovieWithSoundDoesNotHideOrSupplySoundToTheSilentMp4(): Unit = runBlocking {
        val doc = source(*variants())
        NativeArchiveTracks.inspect(id, doc) { address, _, _ ->
            Reply(address, when (address.substringAfterLast('.')) {
                "mp4" -> prefix + video
                "mov" -> prefix + sound
                else -> theora
            })
        }
        assertEquals(listOf("present", "silent", "unknown"), doc.rows().map { it.text("archive_audio") })
        val item = Metadata.read(doc, page, true)
        val mp4 = item.formats.single { it.label == "360p · MP4 · Sin audio" }
        val movie = checkNotNull(item.nativePlan(mp4, true))
        assertFalse(movie.split || movie.primary.audio)
        assertNotNull(item.formats.singleOrNull { it.label == "304p · OGV" })
        val converted = checkNotNull(item.nativePlan(item.formats.single { it.mp3 }, true))
        assertEquals("mov", converted.primary.ext)
        assertTrue(converted.primary.audio)
        assertTrue(oggHeaders(ogg("OpusHead") + theora + data).audio)
        assertTrue(oggHeaders(theora + ogg("\u0001vorbis") + data).complete)
        assertFalse(oggHeaders(theora + ogg("unclassified") + data).complete)
    }

    @Test fun aTrailingMovieRequiresAnExactBoundaryEntityAndDestination(): Unit = runBlocking {
        val address = root + "wind.mp4"
        val cdn = "https://ia800111.us.archive.org/12/items/$id/wind.mp4"
        for (decision in listOf("same", "changed-tag", "changed-host", "weak", "wrong-offset", "wrong-size")) {
            var calls = 0
            val bytes = (prefix + mdat).copyOf(16_384)
            val first = Reply(cdn, bytes, etag = if (decision == "weak") "W/$tag" else tag)
            val doc = single()
            NativeArchiveTracks.inspect(id, doc) { url, headers, allow ->
                assertEquals(address, url)
                assertTrue(allow(url) && allow(cdn))
                if (++calls == 1) first else {
                    assertEquals("bytes=$after-${boxSize - 1}", headers["Range"])
                    assertEquals(tag, headers["If-Range"])
                    Reply(if (decision == "changed-host") address else cdn, video,
                        if (decision == "wrong-offset") after + 1 else after,
                        if (decision == "wrong-size") boxSize + 1 else boxSize,
                        if (decision == "changed-tag") "\"other\"" else tag)
                }
            }
            assertEquals(if (decision == "weak") 1 else 2, calls)
            assertEquals(1, first.closed)
            assertEquals(prefix.size + 8, bytes.size - first.body.available())
            assertEquals(if (decision == "same") "silent" else "unknown", doc.rows().single().text("archive_audio"))
        }
    }

    @Test fun aMissingOrUnclearIndexKeepsTheDirectOptionWithoutGuessingOrConversion(): Unit = runBlocking {
        for (reply in listOf(Reply(root + "wind.mp4", prefix + video.copyOf(16)),
            Reply(root + "wind.mp4", prefix + box("moov", track("vide") + track("other"))),
            Reply(root + "wind.mp4", prefix + video, offset = 1),
            Reply(root + "wind.mp4", prefix + video, total = boxSize + 2),
            Reply(root + "wind.mp4", prefix + video, total = 15))) {
            val doc = single()
            NativeArchiveTracks.inspect(id, doc) { _, _, _ -> reply }
            val media = Metadata.read(doc, page, true)
            assertEquals("unknown", doc.rows().single().text("archive_audio"))
            assertEquals("360p · MP4", media.formats.single().label)
            assertTrue(media.additional.isEmpty())
            assertTrue(checkNotNull(media.nativePlan(media.formats.single(), true)).primary.direct)
            assertEquals(1, reply.closed)
        }
    }

    @Test fun totalRequestsAreCappedAndUninspectedFilesAreMarkedUnknown(): Unit = runBlocking {
        val doc = source(*variants())
        var calls = 0
        NativeArchiveTracks.inspect(id, doc) { address, headers, _ ->
            calls++
            if ("If-Range" in headers) Reply(address, video, after)
            else Reply(address, (prefix + mdat).copyOf(16_384))
        }
        assertEquals(4, calls)
        assertEquals(listOf("silent", "silent", "unknown"), doc.rows().map { it.text("archive_audio") })
        val media = Metadata.read(doc, page, true)
        assertTrue(media.formats.none { it.audio } && media.additional.isEmpty())
    }

    @Test fun twoSiblingsOverlapOnlyAfterApprovalAndShareOneRemainingIndex(): Unit = runBlocking {
        val doc = source(*variants())
        val started = CompletableDeferred<Unit>()
        val other = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        NativeArchiveTracks.inspect(id, doc) { address, headers, _ ->
            val now = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            try {
                val index = calls.incrementAndGet()
                when {
                    address.endsWith(".mp4") -> {
                        assertEquals(1, index)
                        Reply(address, prefix + video)
                    }
                    "If-Range" in headers -> {
                        assertEquals(4, index)
                        assertEquals(1, now)
                        Reply(address, sound, after)
                    }
                    address.endsWith(".mov") -> {
                        started.complete(Unit)
                        other.await()
                        Reply(address, (prefix + mdat).copyOf(16_384))
                    }
                    else -> {
                        other.complete(Unit)
                        started.await()
                        Reply(address, theora + data)
                    }
                }
            } finally { active.decrementAndGet() }
        }
        assertEquals(2, peak.get())
        assertEquals(4, calls.get())
        assertEquals(listOf("present", "silent", "silent"), doc.rows().map { it.text("archive_audio") })
    }

    @Test fun oneDeniedSiblingCancelsTheOtherWithoutPartialAudioClaims(): Unit = runBlocking {
        val doc = source(*variants())
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean()
        val calls = AtomicInteger()
        val result = runCatching {
            NativeArchiveTracks.inspect(id, doc) { address, _, _ ->
                calls.incrementAndGet()
                when {
                    address.endsWith(".mp4") -> Reply(address, prefix + video)
                    address.endsWith(".mov") -> {
                        started.complete(Unit)
                        try { awaitCancellation() } finally { cancelled.set(true) }
                    }
                    else -> {
                        started.await()
                        throw NativeHttpError(403)
                    }
                }
            }
        }
        assertTrue(result.exceptionOrNull() is ProtectedMedia)
        assertTrue(cancelled.get())
        assertEquals(3, calls.get())
        assertTrue(doc.rows().none { it.has("archive_audio") })
    }

    @Test fun playlistsLargeFilesAndChangedIdentitiesDoNotOpenHeaders(): Unit = runBlocking {
        val malformed = listOf(
            source(file("two.mp4"), file("one.mp4")), source(file("large.mp4", size = 9_000_000)),
            source(file("song.mp3")), source(file("other.webm")), single().put("duration", 181),
            single().put("id", "native-archive-0000000000000000"),
            single().apply { rows().first().put("url", root + "other.mp4") },
            single().apply { rows().first().put("url", root + "wind.mp4?key=example") },
            single().apply { rows().first().put("format_id", "archive-1234") },
            single().apply { rows().first().put("acodec", "none") }
        )
        for (doc in malformed) NativeArchiveTracks.inspect(id, doc) { _, _, _ -> error("Unexpected request") }
    }

    @Test fun restrictionsAndCancellationsStopBeforeAnyOtherVariant(): Unit = runBlocking {
        for (failure in listOf(401, 403, 404, 410, 416, 429, 451, 503).map { NativeHttpError(it) } +
            listOf(ProtectedMedia(), CancellationException(), IOException())) {
            var calls = 0
            val doc = source(*variants())
            val result = runCatching { NativeArchiveTracks.inspect(id, doc) { _, _, _ -> calls++; throw failure } }
            assertEquals(1, calls)
            when {
                failure is NativeHttpError && failure.status in setOf(401, 403, 451) ->
                    assertTrue(result.exceptionOrNull() is ProtectedMedia)
                failure.javaClass == IOException::class.java -> {
                    result.getOrThrow()
                    assertTrue(doc.rows().all { it.text("archive_audio") == "unknown" })
                }
                else -> assertEquals(failure.javaClass, result.exceptionOrNull()?.javaClass)
            }
        }
        val cancelled = source(*variants())
        val result = withTimeoutOrNull(100L) {
            NativeArchiveTracks.inspect(id, cancelled) { _, _, _ -> delay(1_000); error("cancelled") }
            true
        }
        assertNull(result)
        assertTrue(cancelled.rows().none { it.has("archive_audio") })
    }

    @Test fun aChallengeOrEncryptedHeaderCannotBecomeAnOrdinaryUnknownFile(): Unit = runBlocking {
        val encrypted = prefix + box("moov", track("vide") + box("pssh", ByteArray(32)))
        for (reply in listOf(Reply(root + "wind.mp4", encrypted),
            Reply(root + "wind.mp4", prefix + video, mime = "text/html"),
            Reply(root + "other.mp4", prefix + video))) {
            val result = runCatching { NativeArchiveTracks.inspect(id, single()) { _, _, _ -> reply } }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertEquals(1, reply.closed)
        }
        for (target in listOf(root + "wind.mp4?token=example", root + "other.mp4",
            "https://archive.org.example/12/items/$id/wind.mp4", "https://archive.org/login")) {
            val result = runCatching {
                NativeArchiveTracks.inspect(id, single()) { _, _, allow ->
                    allow(target)
                    error("Unexpected redirect")
                }
            }
            assertTrue(result.exceptionOrNull() is ProtectedMedia)
        }
    }
}
