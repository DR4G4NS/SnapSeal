package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** All three playlists use the same local synthetic H.264/AAC payload. */
@RunWith(AndroidJUnit4::class)
class NativeHlsTsMapDeviceTest {
    private class Reply(url: String, val bytes: ByteArray) : HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getHeaderField(name: String?): String? = null
        override fun getContentLengthLong() = bytes.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun disconnect() = Unit
    }

    private data class Sample(val time: Long, val bytes: ByteArray)

    private fun samples(file: File): Map<String, List<Sample>> {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(file.absolutePath)
            val tracks = (0 until reader.trackCount).map { index ->
                val fmt = reader.getTrackFormat(index)
                assertTrue(fmt.getLong(MediaFormat.KEY_DURATION) in 2_800_000L..3_200_000L)
                reader.selectTrack(index)
                checkNotNull(fmt.getString(MediaFormat.KEY_MIME))
            }
            assertEquals(listOf("audio/mp4a-latm", "video/avc"), tracks.sorted())
            val samples = tracks.associateWith { mutableListOf<Sample>() }
            val block = ByteBuffer.allocate(64 * 1024)
            while (reader.sampleTrackIndex >= 0) {
                val track = samples.getValue(tracks[reader.sampleTrackIndex])
                block.clear()
                val size = reader.readSampleData(block, 0)
                assertTrue(size in 1..block.capacity() && track.size < 1000)
                track += Sample(reader.sampleTime, block.array().copyOf(size))
                if (!reader.advance()) break
            }
            assertTrue(samples.values.all { it.isNotEmpty() })
            return samples
        } finally { reader.release() }
    }

    @Test fun standaloneProgramTablesPreserveEveryVideoAndAudioSample(): Unit = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        val segments = List(3) { i -> inst.context.assets.open("segments/seg-$i.ts").use { it.readBytes() } }
        val base = "https://media.example.org/ts/"
        val source = Source(base + "clip.m3u8", emptyMap(), "m3u8_native")
        val report = StringBuilder("map_packets\tts_bytes\tmp4_bytes\tvideo_samples\taudio_samples\n")
        var control: Map<String, List<Sample>>? = null
        // Each synthetic segment starts with SDT, PAT and PMT, in that order.
        for (count in listOf(0, 2, 3)) ctx.inScratch { dir ->
            val tables = segments.first().copyOfRange((3 - count) * 188, 3 * 188)
            val parts = if (count == 0) segments else segments.map { it.copyOfRange(3 * 188, it.size) }
            val playlist = buildString {
                appendLine("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:1")
                if (count > 0) appendLine("#EXT-X-MAP:URI=\"tables\"")
                for (i in parts.indices) appendLine("#EXTINF:1,\n$i.ts")
                appendLine("#EXT-X-ENDLIST")
            }.toByteArray()
            val replies = parts.indices.associate { base + "$it.ts" to parts[it] } +
                mapOf(source.url to playlist, base + "tables" to tables)
            val client = NativeHlsClient(3) { url, _ -> Reply(url, replies.getValue(url)) }
            val rows = client.expand(source)
            val doc = JSONObject().put("title", "SnapSeal").put("duration", 3)
                .put("formats", JSONArray().put(rows.single()))
            val info = Metadata.read(doc, source.url, true)
            val plan = checkNotNull(info.nativePlan(info.formats.first { !it.audio }, true))
            val worker = NativeTransfer(0, true, core::localFfmpeg, segments = client)
            val output = withTimeout(45_000) { worker.save(plan, dir) {} }
            assertEquals("mp4", output.extension)
            val expected = parts.fold(tables) { all, bytes -> all + bytes }
            assertArrayEquals(expected, dir.resolve("main.hls.ts").readBytes())
            val actual = samples(output)
            val reference = control
            if (reference == null) control = actual else for ((mime, original) in reference) {
                val current = actual.getValue(mime)
                assertEquals(mime, original.map { it.time }, current.map { it.time })
                for (i in original.indices) assertArrayEquals("$mime $i", original[i].bytes, current[i].bytes)
            }
            report.appendLine("$count\t${expected.size}\t${output.length()}\t" +
                "${actual.getValue("video/avc").size}\t${actual.getValue("audio/mp4a-latm").size}")
        }
        File(ctx.cacheDir, "segments-hls-ts-map.tsv").writeText(report.toString())
    }
}
