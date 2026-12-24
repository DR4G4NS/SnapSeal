package org.snapseal.nativeapp

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic 2 s WebM files, no network. Compare the assembled inputs to the
 * original bytes, then decode the actual output of the app's local remuxer. */
@RunWith(AndroidJUnit4::class)
class NativeDashWebmDeviceTest {
    companion object {
        private val inst get() = InstrumentationRegistry.getInstrumentation()
        private val ctx get() = inst.targetContext
        private val report get() = File(ctx.cacheDir, "segments-dash-webm.tsv")
        private const val WIDTH = 160
        private const val HEIGHT = 96
        private const val BASE = "https://media.example.org/dash/"

        @BeforeClass @JvmStatic fun resetReport() {
            report.writeText("case\tvideo_clusters\tvorbis_clusters\trequests\tinput_bytes\toutput_bytes\t" +
                "video_decoder\tframes\tfirst_us\tlast_us\tpcm_samples\tpositive_crossings\n")
        }
    }

    private class Fixture(val name: String) {
        val bytes = inst.context.assets.open("segments/dash-$name.webm").use { it.readBytes() }
        val parts = webmClusterOffsets(bytes).zipWithNext().mapIndexed { index, (start, end) ->
            "$name-$index.webm" to bytes.copyOfRange(start, end)
        }.toMap()
        val clusters = parts.size - 1
        init { check(clusters >= 2) }
    }

    private class Reply(url: String, val data: ByteArray) : HttpURLConnection(URL(url)) {
        override fun getResponseCode() = 200
        override fun getContentLengthLong() = data.size.toLong()
        override fun getHeaderField(key: String?): String? = null
        override fun getInputStream() = ByteArrayInputStream(data)
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }

    private fun manifest(video: Fixture?, audio: Fixture) = buildString {
        append("""<MPD mediaPresentationDuration="PT2S"><Period>""")
        if (video != null) {
            val name = video.name
            val codec = if (name == "av1") "av01.0.00M.08" else name
            check(2000 % video.clusters == 0)
            append("""<AdaptationSet mimeType="video/webm" codecs="$codec">
                <Representation id="v" width="$WIDTH" height="$HEIGHT" frameRate="8">
                <SegmentTemplate timescale="1000" duration="${2000 / video.clusters}"
                initialization="$name-0.webm" media="$name-@Number@.webm"/>
                </Representation></AdaptationSet>""".replace('@', '$'))
        }
        append("""<AdaptationSet mimeType="audio/webm" codecs="vorbis" lang="es">
            <Representation id="a" audioSamplingRate="48000">
            <SegmentList><Initialization sourceURL="vorbis-0.webm"/>""")
        for (index in 1..audio.clusters) append("""<SegmentURL media="vorbis-$index.webm"/>""")
        append("</SegmentList></Representation></AdaptationSet></Period></MPD>")
    }

    private suspend fun pcm(core: Engine, dir: File, input: File, key: String): ByteArray {
        val wave = core.localFfmpeg(dir, listOf("-i", input.absolutePath, "-map", "0:a:0", "-vn", "-ac", "1",
            "-ar", "48000", "-c:a", "pcm_s16le"), File(dir, "$key.wav")).readBytes()
        val riff = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN)
        var at = 12
        while (at <= wave.size - 8) {
            val size = riff.getInt(at + 4)
            check(size in 0..(wave.size - at - 8))
            if (String(wave, at, 4, Charsets.US_ASCII) == "data") return wave.copyOfRange(at + 8, at + 8 + size)
            at += 8 + size + (size and 1)
        }
        error("WAV data missing")
    }

    private fun positiveCrossings(bytes: ByteArray): Int {
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = pcm.remaining()
        assertTrue("samples=$samples", samples in 95_000..98_000)
        var last = pcm.get()
        var positive = 0
        while (pcm.hasRemaining()) {
            val next = pcm.get()
            if (last <= 0 && next > 0) positive++
            last = next
        }
        val frequency = positive * 48_000.0 / samples
        assertEquals("decoded Vorbis tone", 440.0, frequency, 3.0)
        return positive
    }

    /** Each frame brightens by nine levels. A 16-pixel stripe advances
     * eight pixels per frame. Check both regions in the visible Y plane. */
    private fun inspectFrame(image: Image, index: Int) {
        val crop = image.cropRect
        assertEquals(WIDTH, crop.width())
        assertEquals(HEIGHT, crop.height())
        val plane = image.planes.first()
        val data = plane.buffer
        var stripe = 0
        var background = 0
        for (y in 0 until HEIGHT) {
            val row = data.position() + (crop.top + y) * plane.rowStride + crop.left * plane.pixelStride
            for (x in 0 until WIDTH) {
                val luma = data.get(row + x * plane.pixelStride).toInt() and 255
                if (x in index * 8 until index * 8 + 16) stripe += luma else background += luma
            }
        }
        val level = 32.0 + index * 9
        assertEquals("background frame $index", level, background.toDouble() / ((WIDTH - 16) * HEIGHT), 3.0)
        assertEquals("stripe frame $index", level + 48, stripe.toDouble() / (16 * HEIGHT), 3.0)
    }

    private suspend fun decodeFrames(reader: MediaExtractor, format: MediaFormat, mime: String): Pair<String, List<Long>> {
        val available = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { codec ->
            !codec.isEncoder && mime in codec.supportedTypes && codec.getCapabilitiesForType(mime)
                .videoCapabilities?.isSizeSupported(WIDTH, HEIGHT) == true
        }
        if (mime == "video/av01") assumeTrue("No AV1 decoder for the test resolution", available.isNotEmpty())
        val decoder = available.firstOrNull { it.isSoftwareOnly } ?: available.firstOrNull()
            ?: error("Missing decoder for $mime")
        val codec = MediaCodec.createByCodecName(decoder.name)
        val times = mutableListOf<Long>()
        try {
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var sentEnd = false
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!sentEnd) {
                    val input = codec.dequeueInputBuffer(4000)
                    if (input >= 0) {
                        val buffer = checkNotNull(codec.getInputBuffer(input))
                        buffer.clear()
                        val size = reader.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sentEnd = true
                        } else {
                            codec.queueInputBuffer(input, 0, size, reader.sampleTime, 0)
                            reader.advance()
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 4000)
                if (output < 0) continue
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val index = times.size
                        check(index < 16)
                        checkNotNull(codec.getOutputImage(output)) { "Missing YUV output for $mime" }.use {
                            inspectFrame(it, index)
                        }
                        times += info.presentationTimeUs
                        assertTrue("$mime timestamps $times", abs(times.last() - times.first() - index * 125_000L) <= 2000L)
                    }
                } finally { codec.releaseOutputBuffer(output, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            assertEquals(16, times.size)
            return decoder.name to times
        } finally { codec.release() }
    }

    private suspend fun inspect(file: File, mime: String?): Pair<String, List<Long>> {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(file.absolutePath)
            val formats = (0 until reader.trackCount).map { reader.getTrackFormat(it) }
            val types = formats.map { it.getString(MediaFormat.KEY_MIME) }
            assertEquals(if (mime == null) 1 else 2, types.size)
            val audio = types.indexOf("audio/vorbis")
            assertTrue("Missing Vorbis $types", audio >= 0)
            assertEquals(48_000, formats[audio].getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertEquals(1, formats[audio].getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            if (mime == null) return "-" to emptyList()
            val video = types.indexOf(mime)
            assertTrue("Missing $mime $types", video >= 0)
            reader.selectTrack(video)
            return decodeFrames(reader, formats[video], mime)
        } finally { reader.release() }
    }

    private fun exercise(codec: String? = null, mime: String? = null): Unit = runBlocking {
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        val video = codec?.let { Fixture(it) }
        val audio = Fixture("vorbis")
        val payload = audio.parts + video?.parts.orEmpty()
        val source = Source(BASE + "index.mpd", emptyMap(), "dash")
        val xml = manifest(video, audio)
        val rows = NativeDash.parse(source, xml).map { it.format }
        val metadata = Metadata.read(JSONObject().put("formats", JSONArray(rows)), source.url, true)
        val selection = metadata.formats.single { it.audio == (video == null) && it.conversion.isEmpty() && !it.mp3 }
        val plan = checkNotNull(metadata.nativePlan(selection, true))
        assertEquals(video != null, plan.split)
        val reads = AtomicInteger()
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val client = NativeHlsClient(2) { url, _ ->
            val name = url.removePrefix(BASE)
            requests.add(name)
            Reply(url, payload.getValue(name))
        }
        val worker = NativeTransfer(0, false, core::localFfmpeg, segments = client, readDocument = { url, _, _ ->
            assertEquals(source.url, url)
            reads.incrementAndGet()
            xml
        })
        withTimeout(45_000) {
            ctx.inScratch { dir ->
                val output = worker.save(plan, dir) {}
                assertEquals(1, reads.get())
                assertEquals(payload.keys.sorted(), requests.sorted())
                assertEquals("webm", output.extension)
                if (video != null) assertArrayEquals(video.bytes, File(dir, "video.hls.webm").readBytes())
                val original = File(dir, if (video == null) "main.hls.webm" else "audio.hls.webm")
                assertArrayEquals(audio.bytes, original.readBytes())
                val restored = pcm(core, dir, output, "result")
                assertArrayEquals(pcm(core, dir, original, "reference"), restored)
                val positive = positiveCrossings(restored)
                val (decoder, times) = inspect(output, mime)
                val size = audio.bytes.size + (video?.bytes?.size ?: 0)
                report.appendText("${codec ?: "vorbis"}\t${video?.clusters ?: 0}\t${audio.clusters}\t" +
                    "${requests.size}\t$size\t${output.length()}\t$decoder\t${times.size}\t" +
                    "${times.firstOrNull() ?: -1}\t${times.lastOrNull() ?: -1}\t${restored.size / 2}\t$positive\n")
            }
        }
    }

    @Test fun vorbisAudioOnly() = exercise()
    @Test fun vp8WithVorbis() = exercise("vp8", "video/x-vnd.on2.vp8")
    @Test fun vp9WithVorbis() = exercise("vp9", "video/x-vnd.on2.vp9")
    @Test fun av1WithVorbis() = exercise("av1", "video/av01")
}
