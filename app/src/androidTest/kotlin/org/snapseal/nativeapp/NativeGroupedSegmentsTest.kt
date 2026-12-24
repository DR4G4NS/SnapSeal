package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock.elapsedRealtimeNanos
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Contiguous ranges of the test APK's own tracks, with a fixed optional
 * round-trip delay. The only output outside scratch space is a numeric report. */
@RunWith(AndroidJUnit4::class)
class NativeGroupedSegmentsTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val root = "https://fixture.example.org/"

    private fun sample(name: String) = inst.context.assets.open("segments/$name").use { it.readBytes() }

    private class LocalRanges(width: Int, val resources: Map<String, ByteArray>, val waitMs: Long = 0) {
        val active = AtomicInteger()
        val calls = AtomicInteger()
        val client = NativeHlsClient(width) { address, headers ->
            val data = resources.getValue(address)
            val (from, to) = headers.getValue("Range").substringAfter('=').split('-').map(String::toInt)
            check(from in data.indices && to in from..data.lastIndex)
            calls.incrementAndGet()
            if (waitMs != 0L) delay(waitMs)
            active.incrementAndGet()
            object : HttpURLConnection(URL(address)) {
                override fun getResponseCode() = 206
                override fun getContentLengthLong() = to - from + 1L
                override fun getInputStream() = ByteArrayInputStream(data, from, to - from + 1)
                override fun getHeaderField(name: String?) = when (name) {
                    "Content-Range" -> "bytes $from-$to/${data.size}"
                    "ETag" -> "\"local-version\""
                    else -> null
                }
                override fun connect() = Unit
                override fun disconnect() { active.decrementAndGet() }
                override fun usingProxy() = false
            }
        }
    }

    @Test fun splitDashKeepsBothCompleteTracksAndUsesOneSnapshot(): Unit = runBlocking {
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        val source = Source(root + "movie.mpd", emptyMap(), "dash")
        val resources = mutableMapOf<String, ByteArray>()
        fun adaptation(id: Int, type: String): String {
            val chunks = listOf(sample("init-$id.m4s")) + (1..3).map { sample("frag-$id-$it.m4s") }
            resources[root + "$type.mp4"] = chunks.fold(byteArrayOf(), ByteArray::plus)
            var at = 0
            val parts = chunks.mapIndexed { index, data ->
                val span = "$at-${at + data.lastIndex}"
                at += data.size
                if (index == 0) """<Initialization range="$span"/>""" else """<SegmentURL mediaRange="$span"/>"""
            }.joinToString("")
            return """<AdaptationSet mimeType="$type/mp4"><Representation id="$id">
                <BaseURL>$type.mp4</BaseURL><SegmentList duration="1">$parts</SegmentList>
                </Representation></AdaptationSet>"""
        }
        val manifest = """<MPD type="static" mediaPresentationDuration="PT3S"><Period>
            ${adaptation(0, "video")}${adaptation(1, "audio")}</Period></MPD>"""
        val plan = NativePlan(Clip(source.url, "SnapSeal", seconds = 3), Format("MP4", "dash-0-0+dash-1-1", false),
            NativeStream("dash-0-0", source, "mp4", video = true),
            NativeStream("dash-1-1", source, "m4a", audio = true), null, "")
        val reads = AtomicInteger()
        val http = LocalRanges(2, resources)
        val transfer = NativeTransfer(0, false, core::localFfmpeg, readDocument = { address, _, _ ->
            assertEquals(source.url, address)
            reads.incrementAndGet()
            manifest
        }, segments = http.client)
        val progress = mutableListOf<TransferProgress>()
        ctx.inScratch { dir ->
            val output = withTimeout(45_000) { transfer.save(plan, dir) { progress += it } }
            assertEquals(1, reads.get())
            assertEquals(6, http.calls.get())
            assertEquals(0, http.active.get())
            assertEquals(1, progress.count { it.finishing })
            assertTrue(progress.last().finishing)
            assertEquals(resources.values.sumOf { it.size.toLong() }, progress.last().downloadedBytes)
            val reader = MediaExtractor()
            try {
                reader.setDataSource(output.absolutePath)
                val tracks = (0 until reader.trackCount).map { reader.getTrackFormat(it) }
                val mimes = tracks.map { it.getString(MediaFormat.KEY_MIME).orEmpty() }
                assertTrue("video/avc" in mimes && "audio/mp4a-latm" in mimes)
                for (track in tracks) assertTrue(track.getLong(MediaFormat.KEY_DURATION) in 2_800_000L..3_200_000L)
                File(ctx.cacheDir, "segments-grouped.tsv").writeText("bytes\trequests\tmanifests\ttracks\n" +
                    "${output.length()}\t${http.calls.get()}\t${reads.get()}\t${mimes.joinToString(",")}\n")
            } finally { reader.release() }
        }
    }

    /** Divide one TS into 19 packet-aligned intervals for a transfer
     * comparison. These artificial boundaries do not represent key frames. */
    @Test fun serialAndGroupedRangeTiming(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("groupedTiming") == "true")
        val data = (0..2).map { sample("seg-$it.ts") }.fold(byteArrayOf(), ByteArray::plus)
        require(data.size % 188 == 0)
        val source = Source(root + "index.m3u8", emptyMap(), "m3u8_native")
        val url = root + "resource.ts"
        fun offset(i: Int) = (data.size / 188 * i / 19) * 188L
        val parts = List(19) { i ->
            NativeHlsPart(url, NativeHlsRange(offset(i), offset(i + 1) - offset(i)), 3.0 / 19)
        }
        val plan = NativeHlsPlan(source.url, emptyList(), emptyList(), parts, true, 0)
        val report = File(ctx.cacheDir, "performance-grouped.tsv")
        report.writeText("run\twindow\tms\tbytes\trequests\tdelayMs\n")
        for (round in 0..7) {
            val widths = if (round % 2 == 0) listOf(1, 3) else listOf(3, 1)
            for (width in widths) ctx.inScratch { dir ->
                val http = LocalRanges(width, mapOf(url to data), if (round == 0) 0 else 20)
                val start = elapsedRealtimeNanos()
                val file = http.client.downloadPlan(plan, source, dir, "main", 0) {}
                val ms = (elapsedRealtimeNanos() - start) / 1_000_000.0
                assertArrayEquals(data, file.readBytes())
                assertEquals(0, http.active.get())
                assertEquals(if (width == 1) 19 else 7, http.calls.get())
                if (round > 0) report.appendText("$round\t$width\t$ms\t${file.length()}\t${http.calls.get()}\t20\n")
            }
        }
    }
}
