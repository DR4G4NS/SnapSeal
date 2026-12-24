package org.snapseal.nativeapp

import java.io.EOFException
import java.io.File
import java.net.SocketTimeoutException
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

/** All failures are injected at a known offset in an in-memory 6 MiB response. */
class NativeRangesRecoveryTest {
    @get:Rule val files = TemporaryFolder()
    private val f = RangeFixture()
    private val candidate get() = f.stream.copy(rangeTag = null, declaredLength = true)

    private suspend fun NativeFile.get(dir: File, fast: Boolean = true) =
        downloadTrack(candidate, dir, "main", 0, fast) {}

    private fun checkpoint(dir: File, validator: String = f.tag, bytes: Int = 32_768) {
        dir.resolve("main.ranges.part").writeBytes(f.bytes.copyOf(bytes))
        dir.resolve("main.ranges").writeText("${f.bytes.size}\n$validator\n$bytes\n0\n0")
    }

    private fun complete(dir: File, out: File) {
        assertEquals(0, f.open.get())
        assertEquals(listOf(out), dir.listFiles()!!.toList())
        assertArrayEquals(f.bytes, out.readBytes())
    }

    @Test fun twoFailedRangeHeadersLeaveOnePlainAttemptAndNoOtherLanes(): Unit = runBlocking {
        val calls = AtomicInteger()
        f.cutoffBytes = 8
        f.cutoff.set(true)
        val file = NativeFile { address, headers ->
            if (calls.incrementAndGet() == 1) throw SocketTimeoutException()
            if ("If-Range" !in headers) assertEquals(0, f.open.get())
            f.reply(address, headers)
        }
        val out = file.get(files.root)
        assertEquals(3, calls.get())
        assertEquals(2, f.calls.size)
        assertTrue(f.calls.first().startsWith("bytes=0-"))
        assertEquals("", f.calls.last())
        assertEquals(0, f.guarded.get())
        assertEquals(f.bytes.size + 8, f.count.get())
        complete(files.root, out)
    }

    @Test fun oneTimeoutCanRecoverAndKeepThreeValidatedRanges(): Unit = runBlocking {
        val calls = AtomicInteger()
        val file = NativeFile { address, headers ->
            if (calls.incrementAndGet() == 1) throw SocketTimeoutException()
            f.reply(address, headers)
        }
        val out = file.get(files.root)
        assertEquals(4, calls.get())
        assertEquals(3, f.calls.size)
        assertEquals(2, f.guarded.get())
        assertEquals(f.bytes.size, f.count.get())
        complete(files.root, out)
    }

    @Test fun textInALaterRangeStopsTheTransferEvenWithAMatchingValidator(): Unit = runBlocking {
        f.mode = "html"
        val error = runCatching { NativeFile(f::reply).get(files.root) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertFalse(f.calls.any { it.isEmpty() })
        assertFalse(files.root.resolve("main.mp4").exists())
        assertEquals(0, f.open.get())
    }

    @Test fun anUnconfirmedChunkedTailIsReadAgainFromTheLastBlock(): Unit = runBlocking {
        f.mode = "timed-end"
        val output = NativeFile(f::reply).downloadTrack(f.stream, files.root, "main", 0, true) {}
        val firstEnd = f.bytes.size / 3
        val unverified = firstEnd % NativeBandwidth.BUFFER
        assertEquals(4, f.calls.size)
        assertTrue("bytes=${firstEnd - unverified}-${firstEnd - 1}" in f.calls)
        assertEquals(f.bytes.size + unverified, f.count.get())
        complete(files.root, output)
    }

    @Test fun currentLimitSuppressesBothPreprobedAndDeclaredRangeRequests(): Unit = runBlocking {
        var now = 0L
        val budget = NativeBandwidth(8192, { now }) { now += it * 1_000_000L }
        withContext(budget) {
            for (track in listOf(f.stream, candidate)) {
                val dir = files.newFolder()
                val output = NativeFile(f::reply).downloadTrack(track, dir, "main", 0, true) {}
                complete(dir, output)
            }
        }
        assertEquals(listOf("", ""), f.calls)
        assertTrue(now >= 1_500_000_000L)
    }

    @Test fun openingAndReusingTheWholeResponseShareTwoRetries(): Unit = runBlocking {
        val calls = AtomicInteger()
        f.mode = "ignored"
        f.barrier = { throw EOFException() }
        val file = NativeFile { address, headers ->
            if (calls.incrementAndGet() == 1) throw NativeHttpError(503)
            assertEquals(0, f.open.get())
            f.reply(address, headers)
        }
        val failure = runCatching { file.get(files.root) }.exceptionOrNull()
        assertTrue(failure is EOFException)
        assertEquals(3, calls.get())
        assertEquals(2, f.calls.size)
        assertTrue(f.calls.first().startsWith("bytes=0-"))
        assertEquals("", f.calls.last())
        assertEquals(0, f.open.get())
        assertTrue(files.root.listFiles()!!.isEmpty())
    }

    @Test fun firstRangeKeepsItsRetryBudgetAfterDeliveringData(): Unit = runBlocking {
        val attempts = AtomicInteger()
        f.cutoff.set(true)
        val file = NativeFile { address, headers ->
            val from = headers.getValue("Range").substringAfter('=').substringBefore('-').toInt()
            if (from < f.bytes.size / 3) {
                when (attempts.incrementAndGet()) {
                    1 -> throw SocketTimeoutException()
                    2 -> assertEquals(0, from)
                    else -> {
                        assertEquals(f.tag, headers["If-Range"])
                        assertEquals(f.cutoffBytes, from)
                        throw NativeHttpError(502)
                    }
                }
            }
            f.reply(address, headers)
        }
        val failure = runCatching { file.get(files.root) }.exceptionOrNull()
        assertEquals(502, (failure as NativeHttpError).status)
        assertEquals(3, attempts.get())
        assertEquals(0, f.open.get())
        assertFalse(files.root.resolve("main.mp4").exists())
        val committed = files.root.resolve("main.ranges").readLines()[2].toInt()
        assertEquals(f.cutoffBytes, committed)
        complete(files.root, NativeFile(f::reply).get(files.root))
    }

    @Test fun aTruncatedRevalidationUsesOnlyTheOldConfirmedPrefix(): Unit = runBlocking {
        checkpoint(files.root)
        f.cutoffBytes = 120
        f.cutoff.set(true)
        val output = NativeFile(f::reply).get(files.root, fast = false)
        assertEquals(1, f.peak.get())
        assertEquals(listOf("bytes=0-4095", "bytes=0-4095"), f.calls.take(2))
        assertTrue(f.calls[2].startsWith("bytes=32768-"))
        assertEquals(f.bytes.size - 32_768 + 4096 + 120, f.count.get())
        complete(files.root, output)
    }

    @Test fun resumedWholeResponseIsConsumedOnceAndTheSupersededJournalIsRemoved(): Unit = runBlocking {
        checkpoint(files.root, "\"old\"")
        f.mode = "ignored"
        val out = NativeFile(f::reply).get(files.root, fast = false)
        assertEquals(listOf("bytes=0-4095"), f.calls)
        assertEquals(f.bytes.size, f.count.get())
        complete(files.root, out)
    }

    @Test fun terminalFailuresLeaveAPausedDownloadIntactWithoutRetrying(): Unit = runBlocking {
        for (status in listOf(401, 403, 404, 429, 451)) {
            val dir = files.newFolder()
            checkpoint(dir)
            val before = dir.resolve("main.ranges").readText()
            var calls = 0
            val reader = NativeFile { _, _ -> calls++; throw NativeHttpError(status) }
            val error = runCatching { reader.get(dir) }.exceptionOrNull()
            assertEquals(status, (error as NativeHttpError).status)
            assertEquals(1, calls)
            assertEquals(before, dir.resolve("main.ranges").readText())
            assertEquals(32_768L, dir.resolve("main.ranges.part").length())
            assertFalse(dir.resolve("main.mp4").exists())
        }
    }

    @Test fun refusedSerialFallbackPreservesThePreviousJournal(): Unit = runBlocking {
        checkpoint(files.root)
        val sent = mutableListOf<String>()
        val reader = NativeFile { _, headers ->
            sent += headers["Range"].orEmpty()
            throw NativeHttpError(if (sent.size == 1) 416 else 403)
        }
        val error = runCatching { reader.get(files.root) }.exceptionOrNull()
        assertEquals(403, (error as NativeHttpError).status)
        assertEquals(listOf("bytes=0-4095", ""), sent)
        assertTrue(files.root.resolve("main.ranges").isFile)
        assertEquals(32_768L, files.root.resolve("main.ranges.part").length())
        complete(files.root, NativeFile(f::reply).get(files.root))
    }

    @Test fun refusalAfterAConfirmedPreprobeKeepsTheOldSparseCursors(): Unit = runBlocking {
        checkpoint(files.root)
        val marker = files.root.resolve("main.ranges").readText()
        val sent = mutableListOf<String>()
        val reader = NativeFile { _, headers ->
            sent += headers["Range"].orEmpty()
            throw NativeHttpError(if (sent.size == 1) 416 else 403)
        }
        val error = runCatching {
            reader.downloadTrack(f.stream, files.root, "main", 0, false) {}
        }.exceptionOrNull()
        assertEquals(403, (error as NativeHttpError).status)
        assertEquals(listOf("bytes=32768-${f.bytes.size / 3 - 1}", ""), sent)
        assertEquals(marker, files.root.resolve("main.ranges").readText())
        val out = NativeFile(f::reply).downloadTrack(f.stream, files.root, "main", 0, true) {}
        assertEquals(f.bytes.size - 32_768, f.count.get())
        complete(files.root, out)
    }

    @Test fun cancellationAbortsTheBlockedHeaderWithoutOpeningSecondaries(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val interrupted = CountDownLatch(1)
        f.onClose = { interrupted.countDown() }
        f.barrier = {
            started.complete(Unit)
            check(interrupted.await(8, TimeUnit.SECONDS))
            throw SocketTimeoutException()
        }
        val job = launch { NativeFile(f::reply).get(files.root) }
        try {
            withTimeout(3_000) {
                started.await()
                job.cancelAndJoin()
            }
            assertEquals(1, f.calls.size)
            assertEquals(0, f.open.get())
            assertTrue(files.root.listFiles()!!.isEmpty())
        } finally { interrupted.countDown() }
    }
}
