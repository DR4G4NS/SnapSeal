package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Blender Foundation, Big Buck Bunny (CC BY 3.0). Use the smallest compatible split
 * stream and temporary app storage only. No entry is published to the user's library. */
@RunWith(AndroidJUnit4::class)
class PublicTransferTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val args get() = InstrumentationRegistry.getArguments()

    @Test fun separateAudioAndVideoMergeOnDevice(): Unit = runBlocking {
        assumeTrue("Pass -e merge true", args.getString("merge") == "true")
        assumeTrue("Unmetered Wi-Fi only", ctx.unmeteredWifi())
        assumeTrue("This ABI does not support FFmpeg", ctx.app.engine.canConvert)
        assumeTrue("There is a download in progress", ctx.app.queue.items.value.none { it.downloading })
        val report = File(ctx.cacheDir, "merge.tsv")
        report.writeText("stage\tresult\n")
        val link = "https://www.youtube.com/watch?v=YE7VzlLtp-4"
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val data = ctx.app.engine.inspect(link)
            val choice = data.formats.filter { !it.audio && '+' in it.selector && it.label.endsWith("MP4") }
                .minByOrNull { it.label.substringBefore('p').toIntOrNull() ?: Int.MAX_VALUE }
                ?: throw AssertionError("No separated MP4 streams")
            assertTrue(choice.bytes in 0..80_000_000)
            val subs = data.subtitles.firstOrNull { !it.auto && it.language == "en" }
                ?: data.subtitles.firstOrNull { !it.auto }
            val selected = choice.withOptions(null, if (args.getString("captions") == "true") subs else null)!!
            report.appendText("selected\t${choice.label}, estimated=${choice.bytes}, sub=${selected.subtitle}\n")
            val graph = data.nativePlan(selected, true)
            if (graph != null) report.appendText("kotlin\t${graph.primary.source.protocol} + ${graph.second?.source?.protocol}\n")
            if (graph != null) {
                val alternatives = data.nativeStreams.values.filter { it.hls && !it.video && it.audio }
                report.appendText("audioVariant\t${alternatives.indexOf(graph.second) + 1}/${alternatives.size}\n")
            }
            val started = android.os.SystemClock.elapsedRealtime()
            ctx.inScratch { dir ->
                val phases = mutableListOf<TransferProgress>()
                // Long public samples can take several minutes at a server's ordinary media rate.
                val result = withTimeout(720000) {
                    ctx.app.engine.save(link, selected, dir) {
                        if (phases.isEmpty()) report.appendText("firstMs\t${android.os.SystemClock.elapsedRealtime() - started}\n")
                        if (it.finishing) report.appendText("downloadMs\t${android.os.SystemClock.elapsedRealtime() - started}\n")
                        phases.add(it)
                    }
                }
                report.appendText("totalMs\t${android.os.SystemClock.elapsedRealtime() - started}\n")
                report.appendText("file\t${result.extension},${result.length()},samples=${phases.size}\n")
                assertTrue(result.length() > 1_000_000)
                val source = MediaExtractor()
                try {
                    source.setDataSource(result.absolutePath)
                    val tracks = (0 until source.trackCount).map { source.getTrackFormat(it) }
                    val kinds = tracks.map { it.getString(MediaFormat.KEY_MIME).orEmpty() }
                    report.appendText("tracks\t${kinds.joinToString(",")}\n")
                    if (selected.subtitle.isNotBlank()) assertTrue("Missing selected subtitles",
                        kinds.any { it.startsWith("text/") || "subtitle" in it })
                    for (type in listOf("video/", "audio/")) {
                        val index = kinds.indexOfFirst { it.startsWith(type) }
                        assertTrue("Missing $type", index >= 0)
                        if (type == "audio/") {
                            val track = tracks[index]
                            fun value(key: String) = if (track.containsKey(key)) track.getInteger(key) else 0
                            report.appendText("audioInfo\t${value(MediaFormat.KEY_SAMPLE_RATE)} Hz, " +
                                "${value(MediaFormat.KEY_CHANNEL_COUNT)} ch, ${value(MediaFormat.KEY_BIT_RATE)} bps\n")
                        }
                        val length = tracks[index].getLong(MediaFormat.KEY_DURATION) / 1000000
                        report.appendText("$type\t$length\n")
                        assertTrue("Incomplete $type", length >= data.clip.seconds - 2L && length > 30)
                    }
                } finally { source.release() }
            }
        }
    }
}
