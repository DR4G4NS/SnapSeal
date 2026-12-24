package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock.elapsedRealtimeNanos
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A/B test with an actual playable MP4 and fixed read latency. No external traffic.
 * Timings include opening all intervals and synchronizing data to disk. */
@RunWith(AndroidJUnit4::class)
class NativeRangePerformanceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val args get() = InstrumentationRegistry.getArguments()

    private suspend fun sample(): ByteArray = ctx.inScratch { dir ->
        val source = File(dir, "fixture.ts")
        source.outputStream().use { out ->
            for (index in 0..2) inst.context.assets.open("segments/seg-$index.ts").use { it.copyTo(out) }
        }
        val core = Engine(ctx, nativeOnly = true)
        core.localFfmpeg(dir, listOf("-i", source.path, "-map", "0:v:0", "-map", "0:a:0", "-c", "copy"),
            File(dir, "film.mp4")).readBytes()
    }

    @Test fun parallelAndSerialMustBeIdentical(): Unit = runBlocking {
        assumeTrue(args.getString("rangeTiming") == "true" && ctx.app.engine.canConvert)
        val declared = args.getString("declaredTiming") == "true"
        val report = File(ctx.cacheDir, if (declared) "performance-declared.tsv" else "performance-ranges.tsv")
        report.writeText("run\twindow\tms\tbytes\topen\treadDelayMs\n")
        ActivityScenario.launch(MainActivity::class.java).use {
            val prefix = sample()
            for (round in 0..7) {
                val modes = if (round % 2 == 0) listOf(false, true) else listOf(true, false)
                for (fast in modes) ctx.inScratch { dir ->
                    val fixture = RangeFixture(prefix, pauseMs = if (round == 0) 0 else 4L)
                    val samples = mutableListOf<TransferProgress>()
                    val file = NativeFile(fixture::reply)
                    val stream = if (declared) fixture.stream.copy(rangeTag = null, declaredLength = true)
                        else fixture.stream
                    val start = elapsedRealtimeNanos()
                    val output = file.downloadTrack(stream, dir, "main", 0, fast) { samples += it }
                    val ms = (elapsedRealtimeNanos() - start) / 1_000_000.0
                    val expected = if (fast) 3 else 1
                    assertEquals(0, fixture.open.get())
                    assertEquals(expected, fixture.calls.size)
                    if (declared) assertEquals(if (fast) 2 else 0, fixture.guarded.get())
                    assertEquals(fixture.bytes.size, fixture.count.get())
                    assertEquals(1, samples.count { it.finishing })
                    assertTrue(samples.zipWithNext().all { it.first.downloadedBytes <= it.second.downloadedBytes })
                    assertArrayEquals(fixture.bytes, output.readBytes())
                    val media = MediaExtractor()
                    try {
                        media.setDataSource(output.path)
                        val kinds = (0 until media.trackCount).map { media.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                        assertTrue("video/avc" in kinds && "audio/mp4a-latm" in kinds)
                    } finally { media.release() }
                    if (round > 0) report.appendText("$round\t$expected\t$ms\t${output.length()}\t${fixture.peak.get()}\t4\n")
                }
            }
        }
    }
}
