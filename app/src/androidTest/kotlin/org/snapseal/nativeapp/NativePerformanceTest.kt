package org.snapseal.nativeapp

import android.os.SystemClock.elapsedRealtimeNanos
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Repeatable A/B run. Time includes media validation, journal and storage sync. Each
 * request is held for the same interval. The measurement does not estimate CDN bandwidth. */
@RunWith(AndroidJUnit4::class)
class NativePerformanceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val root = "https://tests.example.org/segments/"
    private val source = Source(root + "clip.m3u8", emptyMap(), "m3u8_native")

    private class Reply(url: String, private val data: ByteArray, private val closing: () -> Unit) :
        HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getHeaderField(key: String?): String? = null
        override fun getContentLengthLong() = data.size.toLong()
        override fun getInputStream() = data.inputStream()
        override fun disconnect() = closing()
    }

    @Test fun pipelineVersusSerial(): Unit = runBlocking {
        assumeTrue(args.getString("benchmark") == "true")
        val report = File(ctx.cacheDir, "performance.tsv")
        report.writeText("run\twindow\tms\tbytes\topen\tdelayMs\n")
        val bodies = List(3) { index -> inst.context.assets.open("segments/seg-$index.ts").use { it.readBytes() } }
        val parts = List(18) { i -> NativeHlsPart(root + "$i.ts", null, 1.0) }
        val expected = java.io.ByteArrayOutputStream().apply {
            parts.indices.forEach { write(bodies[it % bodies.size]) }
        }.toByteArray()
        val plan = NativeHlsPlan(source.url, emptyList(), emptyList(), parts, true, 0)
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            for (round in 0..7) {
                for (width in if (round % 2 == 0) listOf(1, 3) else listOf(3, 1)) {
                    ctx.inScratch { dir ->
                        val latency = if (round == 0) 0L else 25L
                        val peak = AtomicInteger()
                        val active = AtomicInteger()
                        val calls = AtomicInteger()
                        val client = NativeHlsClient(width) { address, _ ->
                            calls.incrementAndGet()
                            val index = address.removePrefix(root).substringBefore('.').toInt()
                            val count = active.incrementAndGet()
                            peak.updateAndGet { maxOf(it, count) }
                            delay(latency)
                            Reply(address, bodies[index % bodies.size]) { active.decrementAndGet() }
                        }
                        val start = elapsedRealtimeNanos()
                        val out = client.downloadPlan(plan, source, dir, "main", 0) {}
                        val duration = (elapsedRealtimeNanos() - start) / 1_000_000.0
                        assertArrayEquals(expected, out.readBytes())
                        assertEquals(0, active.get())
                        assertEquals(parts.size, calls.get())
                        assertTrue(peak.get() in 1..width)
                        if (round > 0) report.appendText("$round\t$width\t$duration\t${out.length()}\t${peak.get()}\t$latency\n")
                    }
                }
            }
        }
    }

    @Test fun publicDirectTiming(): Unit = runBlocking {
        assumeTrue(args.getString("directTiming") == "true" && ctx.unmeteredWifi())
        assumeTrue(ctx.app.queue.items.value.none { it.downloading })
        val report = File(ctx.cacheDir, "performance-direct.tsv")
        report.writeText("run\tinspectMs\tfirstMs\ttransferMs\tbytes\tengine\n")
        val core = Engine(ctx, nativeOnly = true)
        val url = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            for (round in 1..4) ctx.inScratch { dir ->
                assumeTrue(ctx.unmeteredWifi())
                val start = elapsedRealtimeNanos()
                val media = core.inspect(url)
                val choice = media.formats.single { !it.audio }
                var first = 0L
                val transfer = elapsedRealtimeNanos()
                val output = core.save(url, choice, dir) {
                    if (first == 0L && it.downloadedBytes > 0) first = elapsedRealtimeNanos()
                }
                val finish = elapsedRealtimeNanos()
                assertEquals(1_128_375L, output.length())
                assertTrue(first in transfer..finish)
                assertEquals("native-file", choice.pageSource)
                fun ms(nanos: Long) = nanos / 1_000_000.0
                report.appendText("$round\t${ms(transfer - start)}\t${ms(first - transfer)}\t" +
                    "${ms(finish - transfer)}\t${output.length()}\t${choice.pageSource}\n")
            }
        }
    }
}
