package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic transport, no external connections. Exercises the production
 * range validation, writer, cancellation and restore logic together. */
class NativeHlsWindowTest {
    @get:Rule val temp = TemporaryFolder()
    private val origin = "https://media.example.org/"
    private val source = Source(origin + "index.m3u8", emptyMap(), "m3u8_native")
    private val ts = origin + "show.ts"
    private val packets = List(10) { n -> ByteArray(188) { n.toByte() }.apply {
        this[0] = 0x47
        this[1] = 0x40
        this[2] = 0x21
        this[3] = 0x10
    } }
    private val bytes = packets.fold(byteArrayOf(), ByteArray::plus)

    private fun packet(number: Int, url: String = ts) =
        NativeHlsPart(url, NativeHlsRange(188L * number, 188), 1.0)
    private fun plan(parts: List<NativeHlsPart>) =
        NativeHlsPlan(source.url, emptyList(), emptyList(), parts, ended = true, sequence = 0)
    private fun segments(n: Int) = plan(List(n) { packet(it) })
    private fun box(name: String, body: ByteArray = byteArrayOf()) = ByteBuffer.allocate(body.size + 8)
        .putInt(body.size + 8).put(name.toByteArray()).put(body).array()
    private val init = box("moov", box("trak"))
    private fun fragment(i: Int) = box("moof") + box("mdat", byteArrayOf(i.toByte()))

    private val open = AtomicInteger()
    private val peak = AtomicInteger()
    private val calls = Collections.synchronizedList(mutableListOf<String>())

    private fun response(
        url: String, range: String, payload: ByteArray = bytes, stream: InputStream? = null,
        revision: String = "\"stable\"", close: () -> Unit = {}
    ): HttpURLConnection {
        val (start, end) = if (range.isEmpty()) listOf(0, payload.lastIndex)
            else range.substringAfter('=').split('-').map(String::toInt)
        check(start in payload.indices && end in start..payload.lastIndex)
        val length = end - start + 1
        val count = open.incrementAndGet()
        peak.updateAndGet { maxOf(it, count) }
        return object : HttpURLConnection(URL(url)) {
            override fun getResponseCode() = if (range.isEmpty()) 200 else 206
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun getContentLengthLong() = length.toLong()
            override fun getInputStream() = stream ?: ByteArrayInputStream(payload, start, length)
            override fun getHeaderField(key: String?) = when {
                key.equals("ETag", true) -> revision
                key.equals("Content-Range", true) && range.isNotEmpty() -> "bytes $start-$end/${payload.size}"
                else -> null
            }
            override fun disconnect() {
                open.decrementAndGet()
                close()
            }
        }
    }

    private fun client(
        width: Int = 3, reply: suspend (String, String) -> HttpURLConnection = { url, range -> response(url, range) }
    ) = NativeHlsClient(width) { url, headers ->
        val range = headers["Range"].orEmpty()
        calls += range
        reply(url, range)
    }

    private suspend fun NativeHlsClient.save(
        input: NativeHlsPlan, dir: File = temp.root, limit: Int = 0,
        progress: (TransferProgress) -> Unit = {}
    ) = downloadPlan(input, source, dir, "main", limit, progress)

    @Test fun oneValidatedResponseCanFillSeveralIndependentJournalRecords(): Unit = runBlocking {
        val samples = mutableListOf<TransferProgress>()
        val result = client().save(segments(7)) { samples += it }
        assertArrayEquals(bytes.copyOf(7 * 188), result.readBytes())
        assertEquals(listOf("bytes=0-187", "bytes=188-751", "bytes=752-1315"), calls)
        assertEquals(1, peak.get())
        assertEquals(0, open.get())
        assertEquals(36L + 7 * 72, temp.root.resolve("main.hls.state").length())
        assertTrue(samples.all { it.totalBytes == 7L * 188 && !it.estimated })
        assertTrue(samples.zipWithNext().all { (a, b) -> a.downloadedBytes <= b.downloadedBytes })
        assertEquals(1, samples.count { it.finishing })
    }

    @Test fun noCoalescingAcrossDifferentQueriesGapsOrLimits(): Unit = runBlocking {
        val alt = "$ts?revision=other"
        val selected = listOf(packet(0), packet(1), packet(2), packet(4), packet(5, alt), packet(6, alt))
        val expected = bytes.copyOfRange(0, 564) + bytes.copyOfRange(752, 1316)
        val out = client().save(plan(selected))
        assertArrayEquals(expected, out.readBytes())
        assertEquals(listOf("bytes=0-187", "bytes=188-563", "bytes=752-939", "bytes=940-1315"), calls)
        calls.clear()
        val limited = client().save(plan(selected), temp.newFolder(), 8_192)
        assertArrayEquals(expected, limited.readBytes())
        assertEquals(selected.map { it.range!!.header }, calls)
        assertEquals(0, open.get())
    }

    @Test fun aNewLimitAllowsTheCurrentGroupToDrainWithoutOpeningAnother(): Unit = runBlocking {
        val policy = NativeBandwidth(0)
        val fetch = client { url, range ->
            if (range == "bytes=188-751") policy.setLimit(8192)
            response(url, range)
        }
        val file = withContext(policy) { fetch.save(segments(7)) }
        assertEquals(listOf("bytes=0-187", "bytes=188-751", "bytes=752-939", "bytes=940-1127", "bytes=1128-1315"), calls)
        assertArrayEquals(bytes.copyOf(1316), file.readBytes())
        assertEquals(0, open.get())
    }

    @Test fun aShortGroupedResponseRestartsAtTheFirstUncommittedFragment(): Unit = runBlocking {
        val output = client { url, range ->
            when (range) {
                "bytes=188-751" -> response(url, range, stream = ByteArrayInputStream(bytes, 188, 188 + 55))
                else -> response(url, range)
            }
        }.save(segments(5))
        assertArrayEquals(bytes.copyOf(940), output.readBytes())
        assertEquals(listOf("bytes=0-187", "bytes=188-751", "bytes=376-563", "bytes=564-939"), calls)
        assertEquals(0, open.get())
    }

    private fun closeFailure(data: ByteArray) = object : ByteArrayInputStream(data) {
        override fun close() { throw SocketTimeoutException() }
    }

    @Test fun lateCloseFailureRetriesTheFinalSliceAndKeepsEarlierSlices(): Unit = runBlocking {
        val output = client { url, range ->
            if (range == "bytes=188-751")
                response(url, range, stream = closeFailure(bytes.copyOfRange(188, 752)))
            else response(url, range)
        }.save(segments(4))
        assertArrayEquals(bytes.copyOf(752), output.readBytes())
        assertEquals(listOf("bytes=0-187", "bytes=188-751", "bytes=564-751"), calls)
        assertEquals(0, open.get())
    }

    @Test fun aPrefetchedCloseErrorCannotOverrideAnEncryptedPacket(): Unit = runBlocking {
        val media = plan(List(2) { NativeHlsPart(origin + "$it.ts", null, 1.0) })
        val encrypted = packets[1].clone().apply { this[3] = 0x90.toByte() }
        val fetch = client { url, range ->
            if (url.endsWith("0.ts")) response(url, range, packets[0])
            else response(url, range, encrypted, closeFailure(encrypted))
        }
        assertTrue(runCatching { fetch.save(media) }.exceptionOrNull() is ProtectedMedia)
        assertEquals(2, calls.size)
        assertEquals(0, open.get())
        assertArrayEquals(packets[0], temp.root.resolve("main.hls.part").readBytes())
    }

    @Test fun aPrefetchedRefusalInterruptsAStalledPredecessorWithoutRetry(): Unit = runBlocking {
        val parts = plan(List(5) { NativeHlsPart(origin + "$it.ts", null, 1.0) })
        val reading = CompletableDeferred<Unit>()
        val stopped = CountDownLatch(1)
        val stalled = object : InputStream() {
            override fun read(): Int = error("Expected a bulk read")
            override fun read(data: ByteArray, offset: Int, length: Int): Int {
                reading.complete(Unit)
                check(stopped.await(8, TimeUnit.SECONDS))
                throw IOException()
            }
        }
        val fetch = client(2) { url, range ->
            when (url.substringAfterLast('/')) {
                "0.ts" -> response(url, range, packets[0])
                "1.ts" -> response(url, range, packets[1], stalled) { stopped.countDown() }
                "2.ts" -> { reading.await(); throw NativeHttpError(403) }
                else -> error("No additional request is permitted")
            }
        }
        try {
            val error = runCatching { withTimeout(3_000) { fetch.save(parts) } }.exceptionOrNull()
            assertEquals(403, (error as NativeHttpError).status)
            assertEquals(3, calls.size)
            assertEquals(0, open.get())
            assertArrayEquals(packets[0], temp.root.resolve("main.hls.part").readBytes())
        } finally { stopped.countDown() }
    }

    @Test fun aDifferentRedirectTargetCannotReuseTheSameValidator(): Unit = runBlocking {
        val fetch = client { _, range ->
            val destination = if (range == "bytes=0-187") "origin-a" else "origin-b"
            response("https://$destination.example.org/video.ts", range)
        }
        assertTrue(runCatching { fetch.save(segments(4)) }.exceptionOrNull() is IOException)
        assertEquals(0, open.get())
        assertEquals(0L, temp.root.resolve("main.hls.part").length())
        assertFalse(temp.root.resolve("main.hls.ts").exists())
    }

    @Test fun truncatedJournalsInvalidateOnlyTheMissingRecords(): Unit = runBlocking {
        val input = segments(4)
        val reader = client()
        reader.save(input)
        val journal = temp.root.resolve("main.hls.state")
        val record = journal.readBytes()
        journal.writeBytes(record.copyOf(record.size - 12))
        calls.clear()
        assertArrayEquals(bytes.copyOf(752), reader.save(input).readBytes())
        assertEquals(listOf("bytes=564-751"), calls)
        journal.writeBytes(record.copyOf(4))
        calls.clear()
        assertArrayEquals(bytes.copyOf(752), reader.save(input).readBytes())
        assertEquals(listOf("bytes=0-187", "bytes=188-751"), calls)
        assertArrayEquals(record, journal.readBytes())
        assertEquals(0, open.get())
    }

    @Test fun onlyUnsatisfiableRangesAllowSplittingARejectedGroup(): Unit = runBlocking {
        for (code in listOf(401, 403, 429, 416)) {
            val dir = temp.newFolder()
            calls.clear()
            val result = runCatching {
                client { url, range ->
                    if (range == "bytes=188-751") throw NativeHttpError(code)
                    response(url, range)
                }.save(segments(5), dir)
            }
            if (code == 416) {
                assertArrayEquals(bytes.copyOf(940), result.getOrThrow().readBytes())
                assertEquals(listOf("bytes=0-187", "bytes=188-751", "bytes=188-375", "bytes=376-563",
                    "bytes=564-751", "bytes=752-939"), calls)
            } else {
                assertEquals(code, (result.exceptionOrNull() as NativeHttpError).status)
                assertEquals(listOf("bytes=0-187", "bytes=188-751"), calls)
                assertEquals(188L, dir.resolve("main.hls.part").length())
            }
            assertEquals(0, open.get())
        }
    }

    @Test fun changedRevisionOrExcessBytesNeverProduceAFile(): Unit = runBlocking {
        for (changed in listOf(true, false)) {
            val dir = temp.newFolder()
            val broken = client { url, range ->
                if (range == "bytes=0-187") response(url, range)
                else if (changed) response(url, range, revision = "\"different\"")
                else response(url, range, stream = ByteArrayInputStream(bytes, 188, 3 * 188 + 1))
            }
            val result = runCatching { broken.save(segments(4), dir) }
            assertTrue(result.exceptionOrNull() is IOException)
            assertFalse(dir.resolve("main.hls.ts").exists())
            assertEquals(if (changed) 0L else 3L * 188, dir.resolve("main.hls.part").length())
            assertEquals(0, open.get())
        }
    }

    @Test fun cancellationInsideAGroupClosesTheSocketAndResumesAtTheBoundary(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val wait = object : ByteArrayInputStream(bytes, 188, 188 * 3) {
            override fun read(dst: ByteArray, offset: Int, length: Int): Int {
                if (pos >= 376) {
                    started.complete(Unit)
                    check(release.await(8, TimeUnit.SECONDS))
                    throw IOException()
                }
                return super.read(dst, offset, length)
            }
        }
        val blocked = client { url, range ->
            if (range == "bytes=188-751") response(url, range, stream = wait) { release.countDown() }
            else response(url, range)
        }
        val job = launch { blocked.save(segments(5)) }
        try {
            withTimeout(3_000) {
                started.await()
                job.cancelAndJoin()
            }
            assertEquals(0, open.get())
            assertEquals(376L, temp.root.resolve("main.hls.part").length())
            calls.clear()
            val out = client().save(segments(5))
            assertEquals(listOf("bytes=376-563", "bytes=564-939"), calls)
            assertArrayEquals(bytes.copyOf(940), out.readBytes())
            assertEquals(0, open.get())
        } finally { release.countDown() }
    }

    @Test fun aValidatedDashInitAllowsConcurrentLaterRequestsWithOrderedOutput(): Unit = runBlocking {
        val parts = listOf(NativeHlsPart(origin + "init.mp4", null, 0.0, init = true)) +
            (1..3).map { NativeHlsPart(origin + "$it.m4s", null, 1.0) }
        val input = plan(parts)
        val total = AtomicInteger()
        val all = CompletableDeferred<Unit>()
        val reader = client { url, range ->
            if (url.endsWith(".mp4")) response(url, range, init)
            else {
                if (total.incrementAndGet() == 3) all.complete(Unit)
                all.await()
                response(url, range, fragment(url.substringAfterLast('/').substringBefore('.').toInt()))
            }
        }
        val out = withTimeout(3_000) { reader.save(input) }
        assertArrayEquals(init + fragment(1) + fragment(2) + fragment(3), out.readBytes())
        assertEquals(4, calls.size)
        assertEquals(0, open.get())
    }

    @Test fun groupedDashRangesAreNeverOpenedBeforeInitializationIsValidated(): Unit = runBlocking {
        for (protected in listOf(true, false)) {
            val dir = temp.newFolder()
            calls.clear()
            val header = if (protected) box("moov", box("pssh")) else init
            val chunks = listOf(header, fragment(1), fragment(2), fragment(3))
            val payload = chunks.fold(byteArrayOf(), ByteArray::plus)
            var from = 0L
            val input = plan(chunks.mapIndexed { index, data ->
                val range = NativeHlsRange(from, data.size.toLong())
                from += data.size
                NativeHlsPart(origin + "movie.mp4", range, if (index == 0) 0.0 else 1.0, index == 0)
            })
            val result = runCatching { client { url, span -> response(url, span, payload) }.save(input, dir) }
            assertEquals("bytes=0-${header.lastIndex}", calls.first())
            if (protected) {
                assertTrue(result.exceptionOrNull() is ProtectedMedia)
                assertEquals(1, calls.size)
            } else {
                assertArrayEquals(payload, result.getOrThrow().readBytes())
                assertEquals(2, calls.size)
                assertEquals("bytes=${header.size}-${payload.lastIndex}", calls.last())
            }
            assertEquals(0, open.get())
        }
    }
}
