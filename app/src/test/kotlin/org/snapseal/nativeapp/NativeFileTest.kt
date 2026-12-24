package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativeFileTest {
    @get:Rule val files = TemporaryFolder()
    private companion object { const val TRACK = "https://cdn.example.org/track.mp4?token=secret" }
    private val source = Source(TRACK, mapOf("Accept" to "video/mp4"), "https")
    private val kind = NativeKind("mp4", false)
    private val sample = ByteArray(1657) { it.toByte() }.also {
        byteArrayOf(0, 0, 0, 20).copyInto(it)
        "ftypisom".toByteArray().copyInto(it, 4)
    }

    private class Reply(
        private val bytes: ByteArray, private val tag: String? = "\"source\"",
        private val range: String? = null, private val size: Long = bytes.size.toLong(),
        private val mime: String = "video/mp4", private val stream: InputStream? = null,
        target: String = TRACK,
        private val stopped: () -> Unit = {}
    ) : HttpsURLConnection(URL(target)) {
        var closed = 0
        override fun connect() = Unit
        override fun disconnect() { closed++; stopped() }
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun usingProxy() = false
        override fun getHeaderField(key: String?) = when (key) {
            "ETag" -> tag
            "Content-Range" -> range
            "Content-Type" -> mime
            else -> null
        }
        override fun getContentType() = mime
        override fun getResponseCode() = if (range == null) 200 else 206
        override fun getContentLengthLong() = size
        override fun getInputStream() = stream ?: ByteArrayInputStream(bytes)
    }

    private suspend fun NativeFile.fetch(dir: File, progress: (TransferProgress) -> Unit = {}) =
        download(source, dir, "main", kind, 0, progress)

    @Test fun probeChecksBinarySignatureAndRetriesAnUnsupportedRangeOnce(): Unit = runBlocking {
        var calls = 0
        val reply = Reply(sample)
        val file = NativeFile { _, headers ->
            if (calls++ == 0) {
                assertEquals("bytes=0-4095", headers["Range"])
                throw NativeHttpError(416)
            }
            assertFalse("Range" in headers)
            reply
        }
        assertEquals(NativeProbe(kind, sample.size.toLong()), file.probe(source))
        assertEquals(2, calls)
        assertEquals(1, reply.closed)
        val fromOtherOffset = Reply(sample, range = "bytes 5-1661/1662")
        val invalid = NativeFile { _, _ -> fromOtherOffset }
        assertTrue(runCatching { invalid.probe(source) }.exceptionOrNull() is IOException)
        assertEquals(1, fromOtherOffset.closed)
    }

    @Test fun pausedStrongFileContinuesAtTheExactPreviousOffset(): Unit = runBlocking {
        val dir = files.newFolder()
        val changes = mutableListOf<TransferProgress>()
        val replies = listOf(Reply(sample),
            Reply(sample.copyOfRange(512, sample.size), range = "bytes 512-1656/1657"))
        val sent = mutableListOf<Map<String,String>>()
        val file = NativeFile { _, headers -> sent.add(headers); replies[sent.lastIndex] }
        val pause = launch { file.fetch(dir) { cancel() } }
        pause.join()
        assertTrue(pause.isCancelled)
        val partial = File(dir, "main.mp4.part")
        val state = File(dir, "main.validator")
        assertEquals(512, partial.length())
        assertEquals("1657\n\"source\"", state.readText())
        val result = file.fetch(dir) { changes += it }
        assertEquals("bytes=512-", sent.last()["Range"])
        assertEquals("\"source\"", sent.last()["If-Range"])
        assertArrayEquals(sample, result.readBytes())
        assertTrue(changes.last().finishing)
        assertEquals(1657L, changes.last().downloadedBytes)
        assertTrue(changes.all { it.reusedBytes == 512L && it.savedBytes == it.downloadedBytes })
        assertFalse(state.exists() || partial.exists())
        assertTrue(replies.all { it.closed == 1 })
    }

    @Test fun changedValidatorAndUnsatisfiableRangeRestartWithoutMixing(): Unit = runBlocking {
        for (response in listOf("different", "416", "whole")) {
            val dir = files.newFolder()
            File(dir, "main.mp4.part").writeBytes(ByteArray(700) { 12 })
            File(dir, "main.validator").writeText("1657\n\"old\"")
            val requests = mutableListOf<Map<String,String>>()
            val file = NativeFile { _, headers ->
                requests += headers
                if (requests.size == 1) {
                    assertEquals("\"old\"", headers["If-Range"])
                    when (response) {
                        "different" -> Reply(sample.copyOfRange(700, 1657), range = "bytes 700-1656/1657")
                        "416" -> throw NativeHttpError(416)
                        else -> Reply(sample)
                    }
                } else {
                    assertTrue("Range" !in headers && "If-Range" !in headers)
                    Reply(sample)
                }
            }
            assertArrayEquals(sample, file.fetch(dir).readBytes())
            assertEquals(if (response == "whole") 1 else 2, requests.size)
        }
    }

    @Test fun boundedServerRangesCompleteWithOneValidator(): Unit = runBlocking {
        val dir = files.newFolder()
        var calls = 0
        val file = NativeFile { _, headers ->
            if (calls++ == 0) Reply(sample.copyOf(1000), range = "bytes 0-999/1657")
            else {
                assertEquals("bytes=1000-", headers["Range"])
                Reply(sample.copyOfRange(1000,1657), range = "bytes 1000-1656/1657")
            }
        }
        assertArrayEquals(sample, file.fetch(dir).readBytes())
        assertEquals(2, calls)
    }

    @Test fun aRedirectedTransferCanResumeOnlyAtTheSameDestination(): Unit = runBlocking {
        val start = "https://one.example.org/same.mp4?temporary=secret"
        val changed = "https://two.example.org/same.mp4?temporary=secret"
        val second = sample.clone().apply { this[59] = 72 }
        for (target in listOf(start, changed, TRACK)) {
            val dir = files.newFolder()
            val requested = mutableListOf<String>()
            val next = if (target == start) sample else second
            val reader = NativeFile { _, headers ->
                requested += headers["Range"].orEmpty()
                when (requested.size) {
                    1 -> Reply(sample.copyOf(800), range = "bytes 0-799/1657", target = start)
                    2 -> {
                        val checkpoint = dir.resolve("main.validator").readText()
                        assertFalse(checkpoint.contains("secret") || checkpoint.contains("https"))
                        Reply(next.copyOfRange(800, 1657), range = "bytes 800-1656/1657", target = target)
                    }
                    else -> Reply(next, target = target)
                }
            }
            assertArrayEquals(next, reader.fetch(dir).readBytes())
            val expected = listOf("", "bytes=800-")
            assertEquals(if (target == start) expected else expected + "", requested)
        }
    }

    @Test fun refusedReplacementDoesNotLoseThePreviousSerialCheckpoint(): Unit = runBlocking {
        for (failure in listOf("changed", "416")) {
            val dir = files.newFolder()
            val bytes = sample.copyOf(800)
            val marker = "1657\n\"source\""
            dir.resolve("main.validator").writeText(marker)
            dir.resolve("main.mp4.part").writeBytes(bytes)
            val requests = mutableListOf<String>()
            val refused = NativeFile { _, headers ->
                requests += headers["Range"].orEmpty()
                if (requests.size > 1) throw NativeHttpError(403)
                if (failure == "416") throw NativeHttpError(416)
                Reply(sample.copyOfRange(800, 1657), "\"other\"", "bytes 800-1656/1657")
            }
            val error = runCatching { refused.fetch(dir) }.exceptionOrNull()
            assertEquals(403, (error as NativeHttpError).status)
            assertEquals(listOf("bytes=800-", ""), requests)
            assertArrayEquals(bytes, dir.resolve("main.mp4.part").readBytes())
            assertEquals(marker, dir.resolve("main.validator").readText())
            val resumed = NativeFile { _, headers ->
                assertEquals("bytes=800-", headers["Range"])
                Reply(sample.copyOfRange(800, 1657), range = "bytes 800-1656/1657")
            }
            assertArrayEquals(sample, resumed.fetch(dir).readBytes())
        }
    }

    @Test fun aRepeatedPartialPrefixStopsBeforeDiscardingVerifiedBytes(): Unit = runBlocking {
        val directory = files.newFolder()
        val starts = mutableListOf<String>()
        val file = NativeFile { _, headers ->
            starts += headers["Range"].orEmpty()
            check(starts.size <= 2)
            Reply(sample.copyOf(800), range = "bytes 0-799/1657")
        }
        assertTrue(runCatching { file.fetch(directory) }.exceptionOrNull() is IOException)
        assertEquals(listOf("", "bytes=800-"), starts)
        assertArrayEquals(sample.copyOf(800), directory.resolve("main.mp4.part").readBytes())
        val resumed = NativeFile { _, headers ->
            assertEquals("bytes=800-", headers["Range"])
            Reply(sample.copyOfRange(800, 1657), range = "bytes 800-1656/1657")
        }
        assertArrayEquals(sample, resumed.fetch(directory).readBytes())
    }

    @Test fun anUnannouncedReplacementPrefixMayRestartOnlyOnce(): Unit = runBlocking {
        val directory = files.newFolder()
        val sent = mutableListOf<String>()
        val newer = sample.clone().also { it[87] = 33 }
        val file = NativeFile { _, headers ->
            sent += headers["If-Range"].orEmpty()
            when (sent.size) {
                1 -> Reply(sample.copyOf(900), "\"old\"", "bytes 0-899/1657")
                2 -> Reply(newer.copyOf(600), "\"new\"", "bytes 0-599/1657")
                else -> Reply(newer.copyOfRange(600, 1657), "\"new\"", "bytes 600-1656/1657")
            }
        }
        assertArrayEquals(newer, file.fetch(directory).readBytes())
        assertEquals(listOf("", "\"old\"", "\"new\""), sent)
    }

    @Test fun chunkedRangeSurplusRollsBackOnlyTheUnconfirmedTail(): Unit = runBlocking {
        val directory = files.newFolder()
        directory.resolve("main.validator").writeText("1657\n\"source\"")
        directory.resolve("main.mp4.part").writeBytes(sample.copyOf(800))
        val bad = NativeFile { _, headers ->
            assertEquals("bytes=800-", headers["Range"])
            Reply(sample.copyOfRange(800, 1657) + byteArrayOf(9), range = "bytes 800-1656/1657", size = -1)
        }
        assertTrue(runCatching { bad.fetch(directory) }.exceptionOrNull() is IOException)
        assertArrayEquals(sample.copyOf(800), directory.resolve("main.mp4.part").readBytes())
        val good = NativeFile { _, headers ->
            assertEquals("bytes=800-", headers["Range"])
            Reply(sample.copyOfRange(800, 1657), range = "bytes 800-1656/1657", size = -1)
        }
        assertArrayEquals(sample, good.fetch(directory).readBytes())
    }

    @Test fun resumedHeadersRejectTextEvenWhenTheServerPreservesTheValidator(): Unit = runBlocking {
        val dir = files.newFolder()
        dir.resolve("main.validator").writeText("1657\n\"source\"")
        dir.resolve("main.mp4.part").writeBytes(sample.copyOf(800))
        val reply = Reply(sample.copyOfRange(800, 1657), range = "bytes 800-1656/1657", mime = "text/html")
        val failed = runCatching { NativeFile { _, _ -> reply }.fetch(dir) }.exceptionOrNull()
        assertTrue(failed is IllegalStateException)
        assertEquals(1, reply.closed)
        assertArrayEquals(sample.copyOf(800), dir.resolve("main.mp4.part").readBytes())
        assertFalse(dir.resolve("main.mp4").exists())
    }

    @Test fun aMissingChunkedEndMarkerRetriesFromTheOriginalOffset(): Unit = runBlocking {
        val dir = files.newFolder()
        dir.resolve("main.validator").writeText("1657\n\"source\"")
        dir.resolve("main.mp4.part").writeBytes(sample.copyOf(800))
        val tail = sample.copyOfRange(800, 1657)
        val timeout = object : ByteArrayInputStream(tail) {
            override fun read(): Int = throw java.net.SocketTimeoutException()
        }
        var calls = 0
        val reader = NativeFile { _, headers ->
            assertEquals("bytes=800-", headers["Range"])
            Reply(tail, range = "bytes 800-1656/1657", size = -1, stream = if (++calls == 1) timeout else null)
        }
        assertArrayEquals(sample, reader.fetch(dir).readBytes())
        assertEquals(2, calls)
    }

    @Test fun failedFallbackProbeDoesNotRepeatTheKnownUnsupportedRange(): Unit = runBlocking {
        val sent = mutableListOf<String>()
        val reader = NativeFile { _, headers ->
            sent += headers["Range"].orEmpty()
            when (sent.size) {
                1 -> throw NativeHttpError(416)
                2 -> Reply(sample.copyOf(15), size = sample.size.toLong())
                else -> Reply(sample)
            }
        }
        assertEquals(NativeProbe(kind, sample.size.toLong()), reader.probe(source))
        assertEquals(listOf("bytes=0-4095", "", ""), sent)
    }

    @Test fun partialWithoutValidatorAndHtmlFailClosed(): Unit = runBlocking {
        for (reply in listOf(
            Reply(sample.copyOf(1000), "W/\"weak\"", "bytes 0-999/1657"),
            Reply(sample, mime = "text/html"),
            Reply("<html>sign in</html>".toByteArray()),
            Reply(sample, range = "bytes 0-1800/1950")
        )) {
            val dir = files.newFolder()
            val file = NativeFile { _, _ -> reply }
            val error = runCatching { file.fetch(dir) }.exceptionOrNull()
            assertTrue(error is IllegalStateException || error is IOException)
            assertFalse(File(dir, "main.mp4").exists())
            assertEquals(1, reply.closed)
        }
    }

    @Test fun transientServiceFailureRetriesButPolicyErrorIsTerminal(): Unit = runBlocking {
        for (code in listOf(503, 403, 429)) {
            var calls = 0
            val file = NativeFile { _, _ ->
                if (++calls == 1) throw NativeHttpError(code)
                Reply(sample)
            }
            val outcome = runCatching { file.fetch(files.newFolder()) }
            if (code == 503) {
                assertArrayEquals(sample, outcome.getOrThrow().readBytes())
                assertEquals(2, calls)
            } else {
                assertEquals(code, (outcome.exceptionOrNull() as NativeHttpError).status)
                assertEquals(1, calls)
            }
        }
    }

    @Test fun cancellingABlockedReadDisconnectsPromptly(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val exit = CountDownLatch(1)
        val stalled = object : InputStream() {
            override fun read(): Int {
                started.complete(Unit)
                exit.await(10, TimeUnit.SECONDS)
                throw IOException()
            }
        }
        val reply = Reply(sample, stream = stalled) { exit.countDown() }
        val file = NativeFile { _, _ -> reply }
        val dir = files.newFolder()
        val job = launch { file.fetch(dir) }
        try {
            withTimeout(3000) {
                started.await()
                job.cancelAndJoin()
            }
            assertEquals(1, reply.closed)
            assertFalse(File(dir, "main.mp4").exists())
        } finally { exit.countDown() }
    }

    @Test fun spanParsingRejectsIncorrectOrOverflowingRanges() {
        assertEquals(NativeSpan(10, 300, 600), responseSpan(206, -1, "bytes 10-309/600"))
        assertEquals(NativeSpan(0, -1, -1), responseSpan(200, -1, null))
        assertNull(responseSpan(206, -1, "bytes 0-999/999"))
        assertNull(responseSpan(206, 1, "bytes 0-5/500"))
        assertNull(responseSpan(206, -1, "bytes 0-5/100000000000000000000"))
        assertNull(responseSpan(200, 30, "bytes 0-29/60"))
        assertNull(responseSpan(204, 12, null))
        assertNull(identifyMedia(sample, "mp4", "application/json"))
        assertNull(identifyMedia(sample.clone().apply { "avif".toByteArray().copyInto(this, 8) }))
    }
}
