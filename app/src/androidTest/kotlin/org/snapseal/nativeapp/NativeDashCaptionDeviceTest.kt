package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Timed text is generated in memory. Audio and video come from the
 * existing three-second fixture. No requests reach a network or the library. */
@RunWith(AndroidJUnit4::class)
class NativeDashCaptionDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val root = "https://media.example.org/segments/"
    private val source = Source(root + "clip.mpd", mapOf("Cookie" to "omit", "Authorization" to "omit"), "dash")
    private val uno = """<p begin="0s" end="1.1s">Uno</p>"""
    private val dos = """<p begin="1.6s" end="2.8s">Dos</p>"""
    private val expected = "WEBVTT\n\n00:00:00.000 --> 00:00:01.100\nUno\n\n00:00:01.600 --> 00:00:02.800\nDos\n\n"
    private fun xml(lines: String) = """<tt xmlns="$DASH_TTML_NS"><body><div>$lines</div></body></tt>"""
    private fun words(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply {
        values.forEach { putInt(it) }
    }.array()
    private fun box(type: String, body: ByteArray = byteArrayOf()) =
        words(8 + body.size) + type.toByteArray() + body

    private fun init(codec: String): ByteArray {
        val cfg = if (codec == "stpp") "$DASH_TTML_NS\u0000\u0000\u0000".toByteArray()
            else box("vttC", "WEBVTT".toByteArray())
        val entry = box("stsd", words(0, 1) + box(codec, words(0, 1) + cfg))
        val media = box("mdhd", words(0, 0, 0, 1000, 0, 0)) +
            box("hdlr", words(0, 0) + "subt".toByteArray() + words(0, 0, 0)) +
            box("minf", box("stbl", entry))
        val track = box("trak", box("tkhd", words(7, 0, 0, 1) + ByteArray(68)) + box("mdia", media))
        val defaults = box("mvex", box("trex", words(0, 1, 1, 0, 0, 0)))
        return box("ftyp", "iso6".toByteArray() + words(0)) + box("moov", track + defaults)
    }

    private fun part(codec: String, index: Int): ByteArray {
        val samples = if (codec == "stpp") listOf(1500 to xml(if (index == 1) uno else dos).toByteArray()) else {
            val line = box("vttc", box("payl", (if (index == 1) "Uno" else "Dos").toByteArray()))
            if (index == 1) listOf(1100 to line, 400 to box("vtte"))
            else listOf(100 to box("vtte"), 1200 to line, 200 to box("vtte"))
        }
        val fields = samples.fold(byteArrayOf()) { a, (time, data) -> a + words(time, data.size) }
        val values = box("tfhd", words(0x020000, 1)) + box("tfdt", words(0, 1500 * (index - 1)))
        fun header(offset: Int) = box("moof", box("mfhd", words(0, index)) +
            box("traf", values + box("trun", words(0x301, samples.size, offset) + fields)))
        return header(header(0).size + 8) + box("mdat", samples.fold(byteArrayOf()) { a, (_, data) -> a + data })
    }

    private fun fixture(name: String): ByteArray {
        require(name.matches(Regex("""(?:clip\.mpd|(?:init|frag)-[0-9-]+\.m4s)""")))
        return inst.context.assets.open("segments/$name").use { it.readBytes() }
    }

    private fun document(): String {
        val text = buildString {
            append("""<AdaptationSet lang="es" mimeType="application/ttml+xml">
                <Representation id="es"><BaseURL>lines.xml</BaseURL></Representation></AdaptationSet>""")
            for ((lang, codec) in listOf("en" to "wvtt", "pt" to "stpp")) {
                append("""<AdaptationSet lang="$lang" mimeType="application/mp4" contentType="text" codecs="$codec">
                    <Representation id="$lang"><SegmentTemplate timescale="1000" duration="1500"
                    initialization="$codec-init.mp4" media="$codec-@Number@.m4s"/></Representation>
                    </AdaptationSet>""".replace('@', '$'))
            }
        }
        return String(fixture("clip.mpd")).replace("</Period>", "$text</Period>")
    }

    private class Reply(url: String, val data: ByteArray) : HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getHeaderField(name: String?): String? = null
        override fun getContentLengthLong() = data.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(data)
        override fun disconnect() = Unit
    }

    private fun inspect(output: File): Long {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(output.absolutePath)
            val types = (0 until reader.trackCount).map { reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
            assertTrue("video/avc" in types && "audio/mp4a-latm" in types)
            val index = types.indexOfFirst { it.startsWith("text/") || "subtitle" in it }
            assertTrue(index >= 0)
            reader.selectTrack(index)
            val sample = ByteBuffer.allocate(1024)
            val cues = mutableListOf<Pair<Long, String>>()
            while (reader.sampleTrackIndex == index && cues.size < 10) {
                sample.clear()
                val length = reader.readSampleData(sample, 0)
                if (length < 0) break
                cues.add(reader.sampleTime to String(sample.array(), 0, length))
                if (!reader.advance()) break
            }
            assertTrue(cues.any { "Uno" in it.second })
            val second = cues.single { "Dos" in it.second }.first
            assertTrue(second in 1_500_000L..1_700_000L)
            return second
        } finally { reader.release() }
    }

    @Test fun selectedLanguageReachesMedia3AndTheMuxedFile(): Unit = runBlocking {
        val engine = Engine(ctx, nativeOnly = true)
        assumeTrue(engine.canConvert)
        val mpd = document()
        val rows = NativeDash.parse(source, mpd).map { it.format }
        val media = Metadata.read(JSONObject().put("formats", JSONArray(rows)), source.url, true)
        val video = media.formats.first { !it.audio }
        val captions = media.captionsFor(video)
        assertEquals(setOf("es", "en", "pt"), captions.map { it.language }.toSet())
        val report = StringBuilder("ext\trequests\twebvtt_bytes\tmp4_bytes\tsecond_cue_us\n")
        for (track in captions) ctx.inScratch { dir ->
            val option = checkNotNull(video.withOptions(null, track))
            val plan = checkNotNull(media.nativePlan(option, true))
            val codec = track.ext.removePrefix("dash-")
            val payload = if (codec == "ttml") mapOf("lines.xml" to xml(uno + dos).toByteArray())
                else linkedMapOf("$codec-init.mp4" to init(codec), "$codec-1.m4s" to part(codec, 1),
                    "$codec-2.m4s" to part(codec, 2))
            val requests = Collections.synchronizedList(mutableListOf<String>())
            fun data(url: String, headers: Map<String, String>): ByteArray {
                require(url.startsWith(root) && "Cookie" !in headers && "Authorization" !in headers)
                val name = url.removePrefix(root)
                return payload[name]?.also { requests.add(name) } ?: fixture(name)
            }
            val client = NativeHlsClient { url, headers -> Reply(url, data(url, headers)) }
            val read: suspend (String, Int, Map<String, String>) -> String = { url, _, headers ->
                if (url == source.url) mpd else String(data(url, headers))
            }
            val uri = Uri.parse(track.url)
            val loader = NativeCaptionSource(DataSource.Factory { error("unexpected media request") }, uri) {
                track.manifestVtt(binary = client::subtitleBytes, fetch = read)
            }
            try {
                val size = loader.open(DataSpec.Builder().setUri(uri).build()).toInt()
                val bytes = ByteArray(size)
                assertEquals(size, loader.read(bytes, 0, size))
                assertEquals(expected, String(bytes))
                assertEquals(payload.keys.toList(), requests.toList())
            } finally { loader.close() }
            requests.clear()
            val worker = NativeTransfer(0, false, engine::localFfmpeg, segments = client, readDocument = read)
            val file = withTimeout(45000) { worker.save(plan, dir) {} }
            assertEquals(payload.keys.toList(), requests.toList())
            assertEquals(expected, File(dir, "text.vtt").readText())
            val second = inspect(file)
            report.append("$codec\t${requests.size}\t${expected.toByteArray().size}\t${file.length()}\t$second\n")
        }
        File(ctx.cacheDir, "segments-dash-text.tsv").writeText(report.toString())
    }
}
