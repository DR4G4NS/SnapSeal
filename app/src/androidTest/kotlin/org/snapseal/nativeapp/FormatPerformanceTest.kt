package org.snapseal.nativeapp

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Collections
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Measures the same in-memory interaction in each build, without any remote fetch,
 * clipboard access, library entry, persistent preference change or download. */
@RunWith(AndroidJUnit4::class)
class FormatPerformanceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext

    @Test fun switchQualityRepeatedly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("formatTiming") == "true")
        val report = File(ctx.cacheDir, "format-times.tsv")
        val samples = File(ctx.cacheDir, "frames.tsv")
        val clip = Clip("https://example.org/sample.mp4", "Cortometraje de prueba", seconds = 90)
        val video = listOf(2160,1440,1080,720,480,360,240,144).flatMap { height ->
            listOf("MP4", "WEBM").map { ext ->
                Format("${height}p · $ext", "$ext-$height", false, height * 24000L)
            }
        }
        val audio = listOf(128,160,192,256,320).map {
            Format("MP3 · $it kbps", "mp3-$it", true, it * 3000L, mp3 = true, bitrate = it)
        }
        val media = Media(clip, video + audio, emptyList())
        val metrics = Collections.synchronizedList(mutableListOf<String>())
        val times = mutableListOf<String>()
        val thread = HandlerThread("FormatFrames").apply { start() }
        val handler = Handler(thread.looper)
        val observer = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
            fun ms(key: Int) = frame.getMetric(key) / 1_000_000.0
            metrics += "${ms(FrameMetrics.TOTAL_DURATION)}\t${ms(FrameMetrics.LAYOUT_MEASURE_DURATION)}\t" +
                "${ms(FrameMetrics.DRAW_DURATION)}\t$dropped"
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                val pending = ctx.app.queue.items.value.map { it.id }
                screen.onActivity { a ->
                    a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    a.choose(clip.url, ready = media)
                    a.press(a.uiText("Más formatos"))
                }
                inst.waitForIdleSync()
                screen.onActivity { it.window.addOnFrameMetricsAvailableListener(observer, handler) }
                try {
                    for (iteration in 0 until 36) {
                        val selected = when (iteration % 3) {
                            0 -> video[2].label
                            1 -> video[0].label
                            else -> audio[1].label
                        }
                        screen.onActivity { a ->
                            val label = checkNotNull(a.controlNamed(a.uiText(selected)))
                            val button = generateSequence(label) { it.parent as? View }.first { it.isClickable }
                            val start = SystemClock.elapsedRealtimeNanos()
                            check(button.performClick())
                            val elapsed = SystemClock.elapsedRealtimeNanos() - start
                            val next = checkNotNull(a.controlNamed(a.uiText(selected)))
                            val after = generateSequence(next) { it.parent as? View }.first { it.isClickable }
                            assertTrue(after.isSelected)
                            times += "$iteration\t${elapsed / 1_000_000.0}\t${button === after}"
                        }
                        inst.waitForIdleSync()
                        SystemClock.sleep(78)
                    }
                } finally {
                    screen.onActivity { it.window.removeOnFrameMetricsAvailableListener(observer) }
                }
                screen.onActivity { it.back(); it.back() }
                assertEquals(pending, ctx.app.queue.items.value.map { it.id })
            }
        } finally {
            thread.quitSafely()
            thread.join(2000)
            samples.writeText("ms\tlayoutMs\tdrawMs\tdropped\n" + metrics.joinToString("\n") + "\n")
            report.writeText("iteration\tchangeMs\tsameView\n" + times.joinToString("\n") + "\n")
        }
        assertEquals(36, times.size)
        assertTrue(metrics.isNotEmpty())
    }
}
