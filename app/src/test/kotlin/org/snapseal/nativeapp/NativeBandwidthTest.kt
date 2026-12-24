package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class NativeBandwidthTest {
    @Test fun rateChangesShareOneBudgetAcrossContextSwitches(): Unit = runBlocking {
        var now = 0L
        val limit = NativeBandwidth(128, { now }) { now += it * 1_000_000L }
        withContext(limit) {
            assertSame(limit, nativeBandwidth(16))
            val meter = NativeMeter(nativeBandwidth(0)) {}
            repeat(4) { meter.update((it + 1) * 16384L, 65536L, 16384) }
            assertEquals(500_000_000L, now)
            limit.setLimit(64)
            assertEquals(8192, meter.readSize)
            val src = ByteArray(32768).apply { "ftypisom".toByteArray().copyInto(this, 4) }
            withContext(Dispatchers.IO) {
                val sink = ByteArrayOutputStream()
                src.inputStream().copyMovie(sink, MovieResponse(0, 32768, 32768), 0) {}
                assertArrayEquals(src, sink.toByteArray())
            }
            assertTrue(now in 1_000_000_000L..1_001_000_000L)
            val before = now
            limit.setLimit(0)
            assertEquals(65536, meter.readSize)
            meter.update(65536L, 65536L, 65536)
            assertEquals(before, now)
        }
    }

    @Test fun simultaneousReadersDoNotEachGetTheFullRate(): Unit = runBlocking {
        var now = 0L
        val limit = NativeBandwidth(256, { now }) { now += it * 1_000_000L }
        withContext(limit) {
            (1..4).map { async(Dispatchers.Default) {
                repeat(16) { nativeBandwidth(0).consume(4096) }
            } }.awaitAll()
        }
        assertEquals(1_000_000_000L, now)
    }

    @Test fun networkDelayCountsButLongPausesDoNotAccumulateUnlimitedCredit(): Unit = runBlocking {
        var now = 0L
        val limit = NativeBandwidth(16, { now }) { now += it * 1_000_000L }
        now += 75_000_000L
        limit.consume(2048)
        assertEquals(125_000_000L, now)
        now += 30_000_000_000L
        val previous = now
        limit.consume(16384)
        assertEquals(875_000_000L, now - previous)
    }

    @Test fun adjustingTheLimitMidBlockOnlyChargesTheUnpaidBytes(): Unit = runBlocking {
        var now = 0L
        lateinit var limit: NativeBandwidth
        limit = NativeBandwidth(16, { now }) { millis ->
            if (now == 0L) {
                now += 62_500_000L
                limit.setLimit(32)
            } else now += millis * 1_000_000L
        }
        limit.consume(2048)
        assertEquals(94_500_000L, now)
    }

    @Test fun removingLimitWakesQueuedReadersAndCancellationReleasesTheMutex(): Unit = runBlocking {
        val limit = NativeBandwidth(1)
        val first = launch(start = CoroutineStart.UNDISPATCHED) { limit.consume(65536) }
        val waiting = List(4) { launch(start = CoroutineStart.UNDISPATCHED) { limit.consume(65536) } }
        first.cancelAndJoin()
        delay(10)
        assertTrue(waiting.all { it.isActive })
        limit.setLimit(0)
        withTimeout(1500) { waiting.forEach { it.join() } }
        assertTrue(waiting.none { it.isCancelled })
        limit.setLimit(256)
        withTimeout(1500) { limit.consume(2048) }
    }
}
