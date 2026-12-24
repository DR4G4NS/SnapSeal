package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No Internet. Alternate fast and slow playlist responses and check that all
 * physical reads stay bounded and publication order is stable. */
@RunWith(AndroidJUnit4::class)
class ManifestPerformanceTest {
    private val root = "https://example.org/test/"
    private fun ms(start: Long) = String.format(Locale.ROOT, "%.3f", (System.nanoTime() - start) / 1e6)
    private fun localTable(): JSONObject {
        val master = buildString {
            appendLine("#EXTM3U")
            repeat(4) { group ->
                val voices = listOf("es", "fr", "de", "en", "pt", "it", "ko", "ja", "zh", "vi", "ar", "ca")
                for ((position, lang) in voices.withIndex()) {
                    val flags = if (position == 0) "DEFAULT=YES,AUTOSELECT=YES," else ""
                    appendLine("""#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g$group",NAME="$lang",LANGUAGE="$lang",${flags}URI="$group-$lang.m3u8"""".trim())
                }
                repeat(8) { i ->
                    val h = (1 + i + group * 8) * 90
                    appendLine("""#EXT-X-STREAM-INF:BANDWIDTH=${h * 1200},RESOLUTION=${h * 16 / 9}x$h,CODECS="avc1.4d4028,mp4a.40.2",AUDIO="g$group"""".trim())
                    appendLine("$h.m3u8")
                }
            }
        }
        val table = parseNativeHls(master, root + "top.m3u8").formats(emptyMap())
        assertEquals(80, table.size)
        return JSONObject().put("formats", JSONArray(table)).put("title", "Demo").put("duration", 600)
    }

    @Test fun alternateLatenciesAndGroupedTracks(): Unit = runBlocking(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("manifestTiming") == "true")
        val report = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "manifests.tsv")
        report.writeText("run\tmanifestsMs\tformatsMs\treads\tpeak\n")
        val local = localTable()
        val pages = List(8) { i -> JSONObject().put("url", "$root$i.m3u8").put("protocol", "m3u8_native") }
        val leaf = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:3,\n001.ts\n#EXT-X-ENDLIST\n"
        repeat(9) { n ->
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val calls = AtomicInteger()
            val loader = NativeManifests { source ->
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                calls.incrementAndGet()
                try {
                    delay(if (source.url.removePrefix(root).first().digitToInt() % 2 == 0) 75L else 10L)
                    parseNativeHls(leaf, source.url).formats(emptyMap())
                } finally { active.decrementAndGet() }
            }
            val start = System.nanoTime()
            val items = loader.expand(pages)
            val lists = ms(start)
            assertEquals(8, calls.get())
            assertEquals(2, peak.get())
            assertEquals(pages.map { it.text("url") }, items.map { it.text("url") })
            repeat(4) {
                val then = System.nanoTime()
                val data = Metadata.read(local, root, true)
                val elapsed = ms(then)
                assertEquals(32, data.variants.size)
                assertEquals(48, data.tracks.size)
                assertTrue(data.variants.all { data.playableAudio(it).size == 12 && it.streams.size == 2 })
                if (n > 0) report.appendText("$n\t${if (it == 0) lists else ""}\t$elapsed\t${calls.get()}\t${peak.get()}\n")
            }
        }
    }
}
