package org.snapseal.nativeapp

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativeRangesTest {
    @get:Rule val files = TemporaryFolder()
    private suspend fun RangeFixture.download(
        dir: File, fast: Boolean = true, stream: NativeStream = this.stream,
        progress: (TransferProgress) -> Unit = {}
    ) = NativeFile(::reply).downloadTrack(stream, dir, "main", 0, fast, progress)

    @Test fun onlyAnActualPartialProbeSuppliesTheStrongValidator(): Unit = runBlocking {
        val f = RangeFixture()
        assertEquals(f.tag, NativeFile(f::reply).probe(f.stream.source).rangeTag)
        f.mode = "ignored"
        assertNull(NativeFile(f::reply).probe(f.stream.source).rangeTag)
        assertEquals(0, f.open.get())
    }

    @Test fun declaredSizeStartsOneReusableRangeAndGuardsEveryOtherRequest(): Unit = runBlocking {
        val f = RangeFixture(pauseMs = 1)
        val candidate = f.stream.copy(rangeTag = null, declaredLength = true)
        val out = f.download(files.newFolder(), stream = candidate)
        assertEquals(3, f.calls.size)
        assertEquals(2, f.guarded.get())
        assertEquals(0, f.open.get())
        assertEquals(f.bytes.size, f.count.get())
        assertEquals("bytes=0-${f.bytes.size / 3 - 1}", f.calls.first())
        assertArrayEquals(f.bytes, out.readBytes())
    }

    @Test fun ignoredRangeReuses200AndMeteredNetworkIsNotProbed(): Unit = runBlocking {
        for (fast in listOf(true, false)) {
            val f = RangeFixture().apply { mode = "ignored" }
            val candidate = f.stream.copy(rangeTag = null, declaredLength = true)
            val out = f.download(files.newFolder(), fast, candidate)
            assertEquals(1, f.calls.size)
            assertEquals(fast, f.calls.single().isNotEmpty())
            assertEquals(0, f.open.get())
            assertEquals(f.bytes.size, f.count.get())
            assertArrayEquals(f.bytes, out.readBytes())
        }
    }

    @Test fun rangeProofRequiresConsistentLengthStrongTagAndAnUnchangedResource(): Unit = runBlocking {
        val f = RangeFixture()
        for (failure in listOf("weak", "absent", "invalid", "offset", "zip", "wrong-size", "changed-after-open",
                "redirect")) {
            f.calls.clear()
            f.mode = failure
            val expected = f.stream.size - if (failure == "wrong-size") 9_000 else 0
            val candidate = f.stream.copy(size = expected, rangeTag = null, declaredLength = true)
            val dir = files.newFolder()
            val out = f.download(dir, stream = candidate)
            assertEquals(failure, "", f.calls.last())
            assertEquals(failure, 0, f.open.get())
            assertArrayEquals(failure, f.bytes, out.readBytes())
            assertEquals(failure, listOf(out), dir.listFiles()!!.toList())
        }
        f.calls.clear()
        f.mode = "deny"
        val blocked = runCatching {
            f.download(files.newFolder(), stream = f.stream.copy(rangeTag = null, declaredLength = true))
        }.exceptionOrNull()
        assertEquals(403, (blocked as NativeHttpError).status)
        assertEquals(1, f.calls.size)
        assertEquals(0, f.open.get())
    }

    @Test fun declaredSizeRevalidatesAPausedJournalBeforeSerialResume(): Unit = runBlocking {
        val f = RangeFixture(pauseMs = 2)
        val candidate = f.stream.copy(rangeTag = null, declaredLength = true)
        val dir = files.newFolder()
        val gate = CountDownLatch(1)
        f.barrier = { if (it >= 700_000) gate.countDown() }
        val job = launch(Dispatchers.IO) { f.download(dir, stream = candidate) }
        assertTrue(gate.await(4, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(0, f.open.get())
        assertTrue(dir.resolve("main.ranges").isFile)
        f.calls.clear()
        f.peak.set(0)
        val out = f.download(dir, false, candidate)
        assertEquals(1, f.peak.get())
        assertEquals("bytes=0-4095", f.calls.first())
        assertArrayEquals(f.bytes, out.readBytes())
        assertEquals(0, f.open.get())
    }

    @Test fun pausedLaneNeverPublishesAnIncompleteFileAndCanResume(): Unit = runBlocking {
        val fixture = RangeFixture(pauseMs = 2)
        val folder = files.newFolder()
        val paused = runCatching {
            fixture.download(folder) {
                if (!it.finishing && it.downloadedBytes > 0) throw CancellationException("pause")
            }
        }.exceptionOrNull()
        assertTrue(paused is CancellationException)
        assertEquals(0, fixture.open.get())
        assertFalse(File(folder, "main.mp4").exists())
        assertTrue(File(folder, "main.ranges.part").isFile)
        assertArrayEquals(fixture.bytes, fixture.download(folder).readBytes())
        assertEquals(0, fixture.open.get())
    }

    @Test fun boundedRangesValidateBytesAndProgressEvenWithShorterServerWindows(): Unit = runBlocking {
        val f = RangeFixture(pauseMs = 1)
        f.cap = 300_000
        f.cutoff.set(true)
        val directory = files.newFolder()
        val signals = mutableListOf<TransferProgress>()
        val out = f.download(directory) { signals += it }
        assertTrue(f.peak.get() in 2..3)
        assertEquals(0, f.open.get())
        assertEquals(f.bytes.size, f.count.get())
        assertArrayEquals(f.bytes, out.readBytes())
        assertTrue(signals.zipWithNext().all { it.first.downloadedBytes <= it.second.downloadedBytes })
        assertEquals(f.bytes.size.toLong(), signals.last().downloadedBytes)
        assertEquals(1, signals.count { it.finishing })
        assertEquals(listOf(out), directory.listFiles()!!.toList())
    }

    @Test fun pausingLeavesIndependentCheckpointsAndResumingMayUseOneConnection(): Unit = runBlocking {
        val f = RangeFixture(pauseMs = 2)
        val dir = files.newFolder()
        val gate = CountDownLatch(1)
        f.barrier = { if (it >= 700_000) gate.countDown() }
        val job = launch(Dispatchers.IO) { f.download(dir) }
        assertTrue(gate.await(4, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(0, f.open.get())
        assertFalse(dir.resolve("main.mp4").exists())
        val marker = dir.resolve("main.ranges").readLines()
        val received = marker.drop(2).sumOf { it.toLong() }
        assertTrue(received in 1 until f.bytes.size.toLong())
        assertFalse(marker.any { "https" in it })
        f.peak.set(0)
        val file = f.download(dir, false)
        assertEquals(1, f.peak.get())
        assertArrayEquals(f.bytes, file.readBytes())
        assertEquals(f.bytes.size, f.count.get())
        assertEquals(0, f.open.get())
    }

    @Test fun serverChangesTriggerCleanSerialRestartWithoutStitchingOldData(): Unit = runBlocking {
        val f = RangeFixture()
        for (mode in listOf("ignored", "changed", "invalid", "offset", "zip", "redirect")) {
            f.mode = mode
            f.calls.clear()
            val dir = files.newFolder()
            val out = f.download(dir)
            assertEquals(mode, "", f.calls.last())
            assertEquals(mode, 1, f.calls.count { it.isEmpty() })
            assertEquals(mode, 0, f.open.get())
            assertArrayEquals(mode, f.bytes, out.readBytes())
            assertEquals(listOf(out), dir.listFiles()!!.toList())
        }
    }

    @Test fun privateRestrictionsDoNotFallbackToAnotherRequest(): Unit = runBlocking {
        val f = RangeFixture()
        f.mode = "deny"
        val dir = files.newFolder()
        val error = runCatching { f.download(dir) }.exceptionOrNull()
        assertEquals(403, (error as? NativeHttpError)?.status)
        assertFalse(f.calls.any { it.isEmpty() })
        assertFalse(dir.resolve("main.mp4").exists())
    }

    @Test fun smallMeteredAndWeaklyTaggedTransfersStaySerial(): Unit = runBlocking {
        val f = RangeFixture()
        f.download(files.newFolder(), false)
        for (item in listOf(f.stream.copy(size = 2000), f.stream.copy(rangeTag = null),
                f.stream.copy(rangeTag = "W/\"weak\""))) f.download(files.newFolder(), stream = item)
        assertEquals(listOf("", "", "", ""), f.calls)
        val noCap = NativeRanges(f::reply)
        assertNull(noCap.download(f.stream, files.newFolder(), "main", 16, true) {})
        assertEquals(4, f.calls.size)
    }

    @Test fun truncatedSparseFileCannotGetCreditForMissingBytes(): Unit = runBlocking {
        val f = RangeFixture()
        val dir = files.newFolder()
        dir.resolve("main.ranges").writeText("${f.bytes.size}\n${f.tag}\n0\n0\n2097165")
        dir.resolve("main.ranges.part").writeBytes(ByteArray(100))
        val output = f.download(dir)
        assertEquals(f.bytes.size, f.count.get())
        assertArrayEquals(f.bytes, output.readBytes())
    }
}
