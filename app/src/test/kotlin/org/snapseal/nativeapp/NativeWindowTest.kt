package org.snapseal.nativeapp

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NativeWindowTest {
    private fun plan(hosts: List<String>, range: Boolean = false) =
        NativeHlsPlan("https://cdn.example.org/master.m3u8", emptyList(), emptyList(),
            hosts.mapIndexed { i, host ->
                NativeHlsPart("https://$host/$i.ts", if (range) NativeHlsRange(1024L * i, 1024L) else null, 1.0)
            }, true, 0)
    private val demo = plan(List(10) { "cdn.example.org" })

    @Test fun responsesCanArriveInAnyOrderButTheWriterAlwaysSeesThePlaylistOrder() = runBlocking {
        val counter = AtomicInteger()
        val peak = AtomicInteger()
        val calls = mutableListOf<Int>()
        val done = mutableListOf<Int>()
        val output = mutableListOf<Int>()
        val worker = NativeHlsWindow(this, demo, 20) { part, receive ->
            val current = counter.incrementAndGet()
            peak.updateAndGet { maxOf(it, current) }
            val i = demo.parts.indexOf(part)
            calls += i
            try {
                if (i == 1) delay(50)
                done += i
                receive(byteArrayOf(i.toByte()).inputStream(), 1L, ByteArray(32))
            } finally { counter.decrementAndGet() }
        }
        try {
            demo.parts.indices.forEach { index ->
                worker.read(index) { data, _, _ -> output += data.read() }
            }
        } finally { worker.clear() }
        assertEquals(demo.parts.indices.toList(), output)
        assertEquals(output, calls.sorted())
        assertTrue(done.indexOf(1) > done.indexOf(2))
        assertEquals(0, counter.get())
        assertEquals(3, peak.get())
    }

    @Test fun aBlockedFirstFragmentStopsBeforeAnySpeculativeRequest(): Unit = runBlocking {
        var seen = 0
        val worker = NativeHlsWindow(this, demo, 3) { _, _ -> seen++; throw NativeHttpError(403) }
        val error = runCatching { worker.read(0) { _, _, _ -> fail() } }.exceptionOrNull()
        assertEquals(403, (error as NativeHttpError).status)
        assertEquals(1, seen)
    }

    @Test fun cancellationDiscardsOpenResponsesWithoutConsumingTheirBodies(): Unit = runBlocking {
        val active = AtomicInteger()
        val all = CompletableDeferred<Unit>()
        val job = launch {
            val window = NativeHlsWindow(this, demo, 3) { part, read ->
                if (active.incrementAndGet() == 3) all.complete(Unit)
                try {
                    if (part != demo.parts[0]) awaitCancellation()
                    read(byteArrayOf(1).inputStream(), 1, ByteArray(32))
                } finally { active.decrementAndGet() }
            }
            try {
                window.read(0) { _, _, _ -> }
                window.read(1) { _, _, _ -> fail() }
            } finally { window.clear() }
        }
        withTimeout(2000) { all.await(); job.cancelAndJoin() }
        assertEquals(0, active.get())
    }

    @Test fun byteRangesHostChangesAndRateLimitsStaySequential() = runBlocking {
        for ((data, limit) in listOf(plan(List(5) { "cdn.example.org" }, true) to 3,
            plan(List(5) { "cdn$it.example.org" }) to 3, demo to 1)) {
            var expected = 0
            val worker = NativeHlsWindow(this, data, limit) { part, read ->
                assertEquals(expected, data.parts.indexOf(part))
                read(byteArrayOf(0).inputStream(), 1, ByteArray(32))
            }
            try {
                data.parts.indices.forEach { step ->
                    worker.read(step) { _, _, _ -> }
                    yield()
                    expected++
                }
            } finally { worker.clear() }
            assertEquals(data.parts.size, expected)
        }
    }

    @Test fun failedPrefetchHasNoCheckpointAndCanBeRetriedAtTheSameIndex(): Unit = runBlocking {
        var attempts = 0
        val order = mutableListOf<Int>()
        val worker = NativeHlsWindow(this, demo, 2) { part, read ->
            val i = demo.parts.indexOf(part)
            if (i == 1 && ++attempts == 1) throw IOException()
            read(byteArrayOf(i.toByte()).inputStream(), 1, ByteArray(32))
        }
        try {
            val read: HlsReceive = { body, _, _ -> order += body.read() }
            worker.read(0, read)
            assertTrue(runCatching { worker.read(1, read) }.exceptionOrNull() is IOException)
            for (i in 1 until demo.parts.size) worker.read(i, read)
            assertEquals(demo.parts.indices.toList(), order)
        } finally { worker.clear() }
    }

    @Test fun pauseOnlyKeepsCompletedFragmentsAndSumsBothRestoredTracks() {
        val events = mutableListOf<TransferProgress>()
        val meter = NativeTrackProgress(200L, 300L) { events += it }
        meter.update(0, TransferProgress(75, 150L, 200L, false, 50L, false,
            savedBytes = 100L, savedPercent = 50, reusedBytes = 80L))
        meter.update(1, TransferProgress(99, 300L, 300L, false, 0L, true, reusedBytes = 100L))
        val sample = events.last()
        assertEquals(90, sample.percent)
        assertEquals(450L, sample.downloadedBytes)
        val paused = sample.stopped()
        assertEquals(80, paused.percent)
        assertEquals(400L, paused.downloadedBytes)
        assertEquals(180L, paused.reusedBytes)
        assertEquals(0L, paused.bytesPerSecond)
        assertFalse(paused.finishing)
        assertEquals(paused, paused.stopped())
    }

    @Test fun aSplitTransferFinishesOnceIrrespectiveOfWhichTrackFinishesFirst() {
        for (a in listOf(0,1)) {
            val events = mutableListOf<TransferProgress>()
            val meter = NativeTrackProgress(200L, 300L) { events += it }
            meter.update(a, TransferProgress(20, 10, 0, false, 5, false))
            for (i in listOf(a, a, 1 - a, 1 - a)) {
                val n = if (i == 0) 195L else 350L
                meter.update(i, TransferProgress(99, n, n, false, 0, true))
            }
            assertEquals(3, events.size)
            assertEquals(1, events.count { it.finishing })
            assertEquals(545L, events.last().downloadedBytes)
            assertEquals(545L, events.last().totalBytes)
            assertFalse(events.last().estimated)
        }
    }
}
