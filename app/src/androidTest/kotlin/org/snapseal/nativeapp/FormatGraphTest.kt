package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Report the shape of a single public format table. No link, headers, signed
 * parameters or provider responses are saved. Does not request any media bytes. */
@RunWith(AndroidJUnit4::class)
class FormatGraphTest {
    @Test fun publicPairing() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("graph") == "true")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.engine.compatibility)
        val report = File(ctx.cacheDir, "format-graph.tsv")
        report.writeText("type\text\ttransport\theight\tbytes\tpaired\n")
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val start = SystemClock.elapsedRealtime()
            val media = runBlocking { ctx.app.engine.inspect("https://www.youtube.com/watch?v=YE7VzlLtp-4") }
            val elapsed = SystemClock.elapsedRealtime() - start
            val picked = media.formats.firstOrNull {
                !it.audio && it.label.startsWith("144p") && it.label.endsWith("MP4")
            }?.let { media.nativePlan(it, true) }
            val rows = buildString {
                for (track in media.nativeStreams.values) {
                    val kind = if (!track.video) "audio" else if (track.audio) "muxed" else "video"
                    val protocol = track.source.protocol.takeIf { it.matches(Regex("[a-z0-9_-]{1,40}")) } ?: "other"
                    val ext = track.ext.takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "other"
                    val linked = track == picked?.second || track == picked?.primary
                    appendLine("$kind\t$ext\t$protocol\t${track.height}\t${track.size}\t$linked")
                }
                appendLine("time\tms\tinspect\t0\t$elapsed\tfalse")
            }
            report.appendText(rows)
            assertNotNull(picked)
        }
    }
}
