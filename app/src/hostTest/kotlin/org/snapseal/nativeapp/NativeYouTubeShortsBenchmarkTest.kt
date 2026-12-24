package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.lang.management.ManagementFactory
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.snapseal.nativeapp.NativeYouTube.Purpose

/** Exercise the same source in two modes. The fake feed contributes no
 * information about the selected clip. Time never determines pass or fail. */
class NativeYouTubeShortsBenchmarkTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val page = checkNotNull(NativeYouTube.page("https://www.youtube.com/shorts/$id"))
    private val allocations = (ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean)
        ?.takeIf { it.isThreadAllocatedMemorySupported && it.isThreadAllocatedMemoryEnabled }
    private val thread = Thread.currentThread().id

    private fun input() = buildString {
        append("<head><style>").append(".video{width:100%;display:block}".repeat(26_000)).append("</style>")
        append("""<script>var ytInitialPlayerResponse={
            "videoDetails":{"title":"Sample","videoId":"$id","lengthSeconds":"10"},
            "playabilityStatus":{"status":"OK"},"unused":"${"p".repeat(32_000)}",
            "streamingData":{"formats":[{"itag":18,"height":640,"width":360,"qualityLabel":"360p",
              "mimeType":"video/mp4","url":"https://sample.googlevideo.com/public/short.mp4",
              "contentLength":"345678"}]}
        };</script></head><body>""")
        append("""<script>var menu="${"m".repeat(410_000)}";</script>""")
        append("""<script>var ytInitialData={"engagementPanels":[{"engagementPanelSectionListRenderer":{
            "content":{"unrelatedItems":[""")
        val cell = """{"item":"${"a".repeat(108)}"}"""
        repeat(2048) { if (it > 0) append(','); append(cell) }
        append("]}}}]};</script></body>")
    }.toByteArray(Charsets.UTF_8)

    private class Result(val info: JSONObject, val consumed: Int, val nanos: Long, val allocated: Long)

    private fun measure(source: ByteArray, purpose: Purpose): Result {
        val input = ByteArrayInputStream(source)
        val reader = input.reader(Charsets.UTF_8).buffered(16_384)
        val before = allocations?.getThreadAllocatedBytes(thread) ?: 0L
        val start = System.nanoTime()
        val info = checkNotNull(NativeYouTube.parseDocument(page, reader, false, purpose))
        val elapsed = System.nanoTime() - start
        val bytes = allocations?.getThreadAllocatedBytes(thread)?.minus(before) ?: -1L
        return Result(info, source.size - input.available(), elapsed, bytes)
    }

    @Test fun selectedClipDoesNotNeedTheFeedTail() {
        val source = input()
        val benchmark = System.getenv("SNAPSEAL_SHORTS_BENCH") == "1"
        val count = if (benchmark) 51 else 1
        val warm = if (benchmark) 18 else 0
        val complete = mutableListOf<Result>()
        val selected = mutableListOf<Result>()
        var faster = 0
        repeat(count + warm) { n ->
            val first = if (n % 2 == 0) Purpose.DETAILS else Purpose.PLAYBACK
            val second = if (first == Purpose.DETAILS) Purpose.PLAYBACK else Purpose.DETAILS
            val a = measure(source, first)
            val b = measure(source, second)
            val full = if (first == Purpose.DETAILS) a else b
            val quick = if (first == Purpose.PLAYBACK) a else b
            assertEquals(source.size, full.consumed)
            assertTrue(source.size - quick.consumed > 500_000)
            assertEquals(full.info.toString(), quick.info.toString())
            assertEquals("360p", quick.info.getJSONArray("formats").getJSONObject(0).getString("qualityLabel"))
            if (n >= warm) {
                complete.add(full)
                selected.add(quick)
                if (quick.nanos < full.nanos) faster++
            }
        }
        if (benchmark) {
            fun report(mode: String, rows: List<Result>) {
                val nanos = rows.map { it.nanos }.sorted()[count / 2]
                val allocated = rows.map { it.allocated }.sorted()[count / 2]
                println("Shorts $mode input=${source.size} consumed=${rows.first().consumed} ns=$nanos allocated=$allocated")
            }
            report("details", complete)
            report("playback", selected)
            println("Shorts pairs=$count faster=$faster")
        }
    }
}
