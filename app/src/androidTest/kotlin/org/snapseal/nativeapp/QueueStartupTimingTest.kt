package org.snapseal.nativeapp

import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Same cached preference string and decoder in both paths. Measure the
 * main-thread work until suspension separately from time until usable. */
@RunWith(AndroidJUnit4::class)
class QueueStartupTimingTest {
    private data class Timing(val initial: Long, val ready: Long, val queue: Downloads)

    private suspend fun measure(fixture: QueueStartupFixture, background: Boolean) =
        withContext(Dispatchers.Main) {
            val loader = QueueLoader {
                check((Looper.myLooper() === Looper.getMainLooper()) != background)
                fixture.read()
            }
            val start = SystemClock.elapsedRealtimeNanos()
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                if (background) loader.await() else loader.queue
            }
            val initial = SystemClock.elapsedRealtimeNanos()
            val result = pending.await()
            val ready = SystemClock.elapsedRealtimeNanos()
            assertSame(result, loader.loaded)
            Timing(initial - start, ready - start, result)
        }

    @Test fun mainThreadAndReadyTime(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("queueTiming") == "true")
        val report = StringBuilder("rows\trun\tmode\tinitialMainMs\tqueueReadyMs\n")
        for (size in listOf(0, 250, 1000)) QueueStartupFixture().use { fixture ->
            val rows = startupRows(size)
            fixture.store(rows)
            val unread = rows.count { it.unread }
            for (run in 0..7) {
                val first = run % 2 == 0
                for (background in listOf(first, !first)) {
                    val result = measure(fixture, background)
                    assertEquals(rows, result.queue.items.value)
                    assertEquals(unread, result.queue.unread.value)
                    if (run == 0) continue
                    report.append(String.format(Locale.ROOT, "%d\t%d\t%s\t%.3f\t%.3f\n",
                        size, run, if (background) "io" else "main",
                        result.initial / 1e6, result.ready / 1e6))
                }
            }
        }
        val root = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        File(root, "queue-startup-times.tsv").writeText(report.toString())
    }
}
