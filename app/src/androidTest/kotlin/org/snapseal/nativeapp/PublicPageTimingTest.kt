package org.snapseal.nativeapp

import android.os.Debug
import android.os.SystemClock.elapsedRealtime
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FilterReader
import java.io.Reader
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Measures only the public watch document, without asking for any stream.
 * The reader reports counters, never the page, response headers or media URLs. */
@RunWith(AndroidJUnit4::class)
class PublicPageTimingTest {
    @Test fun publicWatchPage(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(ctx.packageName == "org.snapseal.nativeapp.qa" && args.getString("pageTiming") == "true")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
        val report = File(ctx.cacheDir, "page-times.tsv")
        report.writeText("run\tfirstMs\testimatesMs\tclosedMs\tcharacters\treaderMs\tcpuMs\tqualities" +
            "\trequest\tredirects\tlastRedirectMs\tendsMobile\texact\treaderAtPreview\n")
        val page = checkNotNull(NativeYouTube.page("https://www.youtube.com/watch?v=aqz-KE-bpKQ"))
        val accepts = mapOf("Accept" to "text/html,application/xhtml+xml")
        val compare = args.getString("comparePage") == "true"
        val reverse = args.getString("reversePage") == "true"
        val mobile = "https://m.youtube.com/watch?v=${page.id}"
        var reference: Set<Int>? = null
        repeat(4) { run ->
            check(ctx.unmeteredWifi())
            val requested = if (compare && ((run in 1..2) != reverse)) mobile else page.url
            var seen = 0
            var last = ""
            var redirect = 0L
            var readAtPreview = 0L
            val start = elapsedRealtime()
            val permit: (String) -> Boolean = { next ->
                youtubeRedirectRestriction(next)?.let { throw YouTubeAccessDenied(it) }
                if (seen++ > 0) redirect = elapsedRealtime() - start
                last = next
                NativeYouTube.page(next)?.id == page.id
            }
            val row = NativeWeb.document(requested, 4_000_000, accepts, permit) { source ->
                val received = elapsedRealtime() - start
                val cpu = Debug.threadCpuTimeNanos()
                val counted = CountReads(source)
                var estimates = -1L
                var choices = 0
                try {
                    NativeYouTube.parseDocument(page, counted, false, NativeYouTube.Purpose.SELECTOR) { preview ->
                        estimates = elapsedRealtime() - start
                        readAtPreview = counted.characters
                        choices = preview.videoBytes.size
                        if (reference == null) reference = preview.videoBytes.keys
                        if (compare) check(preview.videoBytes.keys == reference)
                    }
                } catch (_: PublicPlayers) {
                    // A public player may describe sizes without offering a file.
                }
                Row(received, estimates, counted.characters, counted.readNanos / 1_000_000,
                    (Debug.threadCpuTimeNanos() - cpu) / 1_000_000, choices)
            }
            val duration = elapsedRealtime() - start
            report.appendText(listOf(run, row.first, row.estimates, duration, row.characters,
                row.readMs, row.cpuMs, row.choices, if (requested == mobile) "mobile" else "web",
                seen - 1, redirect, java.net.URI(last).host == "m.youtube.com", last == mobile, readAtPreview).joinToString("\t") + "\n")
            check(row.choices > 0 && row.estimates in row.first..duration)
        }
    }

    private data class Row(
        val first: Long, val estimates: Long, val characters: Long,
        val readMs: Long, val cpuMs: Long, val choices: Int
    )

    private class CountReads(source: Reader) : FilterReader(source) {
        var characters = 0L
        var readNanos = 0L
        override fun read(buffer: CharArray, start: Int, length: Int): Int {
            val then = System.nanoTime()
            val count = super.read(buffer, start, length)
            readNanos += System.nanoTime() - then
            if (count > 0) characters += count
            return count
        }
    }
}
