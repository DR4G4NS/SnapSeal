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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Encode the test APK's three-second audio sample locally, split the result
 * at real frame or Cluster boundaries and exercise the full transport path. */
@RunWith(AndroidJUnit4::class)
class NativeSegmentAudioTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val root = "https://audio.example.org/"
    private val requests = AtomicInteger()

    private fun client(files: Map<String, ByteArray>) = NativeHlsClient(3) { url, _ ->
        val bytes = files.getValue(url.removePrefix(root))
        requests.incrementAndGet()
        object : HttpURLConnection(URL(url)) {
            override fun getResponseCode() = 200
            override fun getContentLengthLong() = bytes.size.toLong()
            override fun getHeaderField(name: String?): String? = null
            override fun getInputStream() = ByteArrayInputStream(bytes)
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
        }
    }

    private suspend fun encode(core: Engine, dir: File, suffix: String, extra: List<String>): ByteArray {
        val input = File(dir, "source.m4a")
        input.outputStream().use { out ->
            val names = listOf("init-1.m4s") + (1..3).map { "frag-1-$it.m4s" }
            for (name in names) inst.context.assets.open("segments/$name").use { it.copyTo(out) }
        }
        return core.localFfmpeg(dir, listOf("-i", input.absolutePath, "-map", "0:a:0", "-vn") + extra,
            File(dir, "encoded.$suffix")).readBytes()
    }

    private fun inspect(output: File, mime: String, parts: Int, expected: Int) {
        assertEquals(expected, requests.get())
        val reader = MediaExtractor()
        try {
            reader.setDataSource(output.absolutePath)
            assertEquals(1, reader.trackCount)
            val format = reader.getTrackFormat(0)
            assertEquals(mime, format.getString(MediaFormat.KEY_MIME))
            val duration = format.getLong(MediaFormat.KEY_DURATION)
            assertTrue("duration=$duration", duration in 2_700_000L..3_400_000L)
            reader.selectTrack(0)
            var last = 0L
            var frames = 0
            while (reader.sampleTime >= 0 && frames < 500) {
                last = reader.sampleTime
                frames++
                if (!reader.advance()) break
            }
            assertTrue("last=$last frames=$frames", last in 2_650_000L..3_400_000L && frames in 80..200)
            File(ctx.cacheDir, "segments-packed-${output.extension}.tsv").writeText(
                "mime\tbytes\tparts\trequests\tmicros\tlast_us\tframes\n" +
                    "$mime\t${output.length()}\t$parts\t$expected\t$duration\t$last\t$frames\n")
        } finally { reader.release() }
    }

    private fun timestamp(ticks: Long): ByteArray {
        val payload = "com.apple.streaming.transportStreamTimestamp\u0000".toByteArray() +
            ByteBuffer.allocate(8).putLong(ticks).array()
        val frame = "PRIV".toByteArray() + byteArrayOf(0, 0, 0, payload.size.toByte(), 0, 0) + payload
        return "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0, frame.size.toByte()) + frame
    }

    private suspend fun pcm(core: Engine, dir: File, input: File, name: String): ByteArray {
        val wave = core.localFfmpeg(dir, listOf("-i", input.path, "-map", "0:a:0", "-map_metadata", "-1",
            "-ac", "1", "-ar", "48000", "-c:a", "pcm_s16le"), File(dir, "$name.wav")).readBytes()
        val marker = String(wave, 0, minOf(wave.size, 4096), Charsets.ISO_8859_1).indexOf("data")
        check(marker >= 12 && marker + 8 < wave.size)
        return wave.copyOfRange(marker + 8, wave.size)
    }

    @Test fun packedDolbyAudioPreservesDecodedSamplesAfterRemux(): Unit = runBlocking {
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        val result = File(ctx.cacheDir, "segments-packed-dolby.tsv")
        result.writeText("codec\tframes\tparts\trequests\tinput_bytes\tm4a_bytes\tpcm_bytes\n")
        for (codec in listOf("ac3", "eac3")) ctx.inScratch { dir ->
            requests.set(0)
            // The small test assets are mono at 64 kb/s and 48 kHz. Each
            // frame holds 1536 samples in exactly 256 bytes.
            val data = inst.context.assets.open("segments/packed.$codec").use { it.readBytes() }
            val frames = data.size / 256
            check(data.size % 256 == 0 && frames >= 30)
            val split = frames / 2
            val parts = listOf(0, split, frames).zipWithNext()
            val chunks = parts.mapIndexed { i, (from, to) ->
                "$i.$codec" to timestamp(from * 2880L) + data.copyOfRange(from * 256, to * 256)
            }.toMap()
            val list = buildString {
                appendLine("#EXTM3U")
                parts.forEachIndexed { index, (from, to) ->
                    appendLine("#EXTINF:${(to - from) * 0.032},")
                    appendLine("$index.$codec")
                }
                appendLine("#EXT-X-ENDLIST")
            }
            val source = Source(root + "index.m3u8", emptyMap(), "m3u8_native")
            val track = NativeStream("hls-a-1", source, "m4a", audio = true)
            val plan = NativePlan(Clip(source.url, "Audio"), Format("M4A", track.id, true), track, null, null, "")
            val transfer = NativeTransfer(0, false, core::localFfmpeg, segments = client(chunks +
                ("index.m3u8" to list.toByteArray())))
            val output = withTimeout(45_000) { transfer.save(plan, dir) {} }
            assertEquals("m4a", output.extension)
            assertEquals(3, requests.get())
            val raw = File(dir, "source.$codec").apply { writeBytes(data) }
            val original = pcm(core, dir, raw, "before")
            val restored = pcm(core, dir, output, "after")
            assertEquals(frames * 1536 * 2, original.size)
            assertArrayEquals(codec, original, restored)
            result.appendText("$codec\t$frames\t${parts.size}\t${requests.get()}\t${data.size}\t" +
                "${output.length()}\t${restored.size}\n")
        }
    }

    @Test fun packedMp3WithTimestampTagsIsRemuxedAsMp3(): Unit = runBlocking {
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        ctx.inScratch { dir ->
            val bytes = encode(core, dir, "mp3", listOf("-c:a", "libmp3lame", "-ar", "44100",
                "-b:a", "128k", "-write_xing", "0", "-id3v2_version", "0", "-write_id3v1", "0"))
            // The fixture encoder emits MPEG-1 Layer III, 128 kb/s, 44.1 kHz.
            val offsets = mutableListOf(0)
            while (offsets.last() < bytes.size) {
                val at = offsets.last()
                assertEquals(255, bytes[at].toInt() and 255)
                assertEquals(0xfa, bytes[at + 1].toInt() and 0xfe)
                assertEquals(0x90, bytes[at + 2].toInt() and 0xfc)
                offsets += at + 417 + ((bytes[at + 2].toInt() ushr 1) and 1)
            }
            assertEquals(bytes.size, offsets.last())
            assertTrue(offsets.size > 90)
            val chunks = (0..2).associate { i ->
                val from = offsets.lastIndex * i / 3
                val to = offsets.lastIndex * (i + 1) / 3
                "$i.mp3" to timestamp(from * 1152L * 90_000 / 44_100) + bytes.copyOfRange(offsets[from], offsets[to])
            }
            val playlist = "#EXTM3U\n" + chunks.keys.joinToString("") { "#EXTINF:1,\n$it\n" } + "#EXT-X-ENDLIST\n"
            val source = Source(root + "index.m3u8", emptyMap(), "m3u8_native")
            val track = NativeStream("hls-a-1", source, "mp3", audio = true)
            val plan = NativePlan(Clip(source.url, "Audio"), Format("MP3", track.id, true), track, null, null, "")
            val transfer = NativeTransfer(0, false, core::localFfmpeg, segments = client(chunks +
                ("index.m3u8" to playlist.toByteArray())))
            val output = withTimeout(45_000) { transfer.save(plan, dir) {} }
            assertEquals("mp3", output.extension)
            inspect(output, "audio/mpeg", chunks.size, chunks.size + 1)
        }
    }

    @Test fun dashWebmWithRealOpusClustersKeepsAllAudio(): Unit = runBlocking {
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        ctx.inScratch { dir ->
            val bytes = encode(core, dir, "webm", listOf("-c:a", "libopus", "-b:a", "64k", "-ar", "48000",
                "-cluster_time_limit", "800"))
            val offsets = webmClusterOffsets(bytes)
            assertTrue(offsets.size >= 5)
            val chunks = offsets.zipWithNext().mapIndexed { index, (from, to) ->
                "$index.webm" to bytes.copyOfRange(from, to)
            }.toMap()
            val parts = (1 until chunks.size).joinToString("") { """<SegmentURL media="$it.webm"/>""" }
            val xml = """<MPD><Period><AdaptationSet mimeType="audio/webm" codecs="opus" lang="es">
                <Representation id="a"><SegmentList><Initialization sourceURL="0.webm"/>$parts</SegmentList>
                </Representation></AdaptationSet></Period></MPD>"""
            val source = Source(root + "index.mpd", emptyMap(), "dash")
            val track = NativeStream("dash-0-a", source, "webm", audio = true)
            val plan = NativePlan(Clip(source.url, "Audio"), Format("WEBM", track.id, true), track, null, null, "")
            val reads = AtomicInteger()
            val transfer = NativeTransfer(0, false, core::localFfmpeg, readDocument = { url, _, _ ->
                assertEquals(source.url, url)
                reads.incrementAndGet()
                xml
            }, segments = client(chunks))
            val output = withTimeout(45_000) { transfer.save(plan, dir) {} }
            assertEquals(1, reads.get())
            assertArrayEquals(bytes, File(dir, "main.hls.webm").readBytes())
            assertEquals("webm", output.extension)
            inspect(output, "audio/opus", chunks.size, chunks.size)
        }
    }
}

/** Split the small, seekable WebM fixtures at element boundaries. A raw byte
 * search would also find Cluster IDs inside the seek table. */
internal fun webmClusterOffsets(data: ByteArray): List<Int> {
    val file = ByteBuffer.wrap(data)
    fun number(id: Boolean): Int {
        val first = file.get().toInt() and 255
        val width = first.countLeadingZeroBits() - 23
        check(width in 1..8)
        var n = if (id) first else first and (255 ushr width)
        repeat(width - 1) { n = (n shl 8) or (file.get().toInt() and 255) }
        return n
    }
    val offsets = mutableListOf(0)
    while (file.hasRemaining()) {
        val at = file.position()
        val id = number(true)
        val length = number(false)
        if (id == 0x18538067) continue
        if (id == 0x1f43b675) offsets += at
        check(length in 0..file.remaining())
        file.position(file.position() + length)
    }
    return offsets + data.size
}
