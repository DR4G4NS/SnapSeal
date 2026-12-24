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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Three seconds of synthetic video and audio, served entirely from instrumentation assets.
 * Exercises the installed Kotlin readers, local FFmpeg, the validators and Android's demuxer. */
@RunWith(AndroidJUnit4::class)
class NativeSegmentsTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val base = "https://media.example.org/fixture/"
    private val xml = """<transcript><text start="0.2" dur="1.2">SnapSeal</text></transcript>"""
    private val vtt by lazy { checkNotNull(NativeTimedText.toVtt(xml)) }

    private fun fixture(url: String): ByteArray {
        require(url.startsWith(base))
        val name = url.removePrefix(base)
        require(name.matches(Regex("[a-z0-9-]+[.](mpd|m4s|m3u8|ts)")))
        return inst.context.assets.open("segments/$name").use { it.readBytes() }
    }

    private class Reply(url: String, val bytes: ByteArray) : HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getHeaderField(key: String?): String? = null
        override fun getContentLengthLong() = bytes.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun disconnect() = Unit
    }

    @Test fun loaderConvertsXmlForOnlyTheSelectedCaption() {
        val uri = Uri.parse("https://www.youtube.com/api/timedtext?lang=es")
        val loader = NativeCaptionSource(DataSource.Factory { error("unexpected media call") }, uri) { vtt }
        val bytes = ByteArray(600)
        val spec = DataSpec.Builder().setUri(uri).build()
        try {
            assertEquals(vtt.toByteArray().size.toLong(), loader.open(spec))
            val size = loader.read(bytes, 0, bytes.size)
            assertEquals(vtt, String(bytes, 0, size))
            assertEquals(uri, loader.uri)
            assertTrue(vtt.contains("00:00:00.200 --> 00:00:01.400"))
        } finally { loader.close() }
        assertNull(loader.uri)
    }

    // Service-specific synthetic documents feed the same three-second
    // pattern. Neither a service nor an external media server is contacted.
    private fun sampleMarkup(site: String, url: String): String {
        val files = """[{"format":"hls","videoUrl":"$url"}]"""
        val content = when (site) {
            "Beeg" -> """<script type="application/ld+json">{"@type":"VideoObject","name":"Flores",
                "encoding":[{"contentUrl":"$url","encodingFormat":"application/x-mpegURL"}]}</script>"""
            "EPorner" -> """<script type="application/json">{"sources":{"hls":{"src":"$url"}}}</script>"""
            "Erome" -> """<div class="media-group"><video><source data-src="$url"></video></div>"""
            "SpankBang" -> """<script>var stream_data = {"m3u8":["$url"]};</script>"""
            "XHamster" -> """<script>window.initials={"xplayerSettings":{"sources":{"hls":[{"url":"$url"}]}}};</script>"""
            "XNXX", "XVideos" -> """<script type="application/json">{"video":{"id":"AB123","hls_url":"$url"}}</script>"""
            "Pornhub" -> """<script>var flashvars_123={"mediaDefinitions":$files};</script>"""
            "Redtube" -> """<script>let mediaDefinition=$files;</script>"""
            "YouPorn" -> """<script>window.playerVars={"mediaDefinitions":$files};</script>"""
            "Tube8" -> """<script>const playervars={"mediaDefinitions":$files};</script>"""
            "Thumbzilla" -> """<script>var mediaDefinitions=$files;</script>"""
            else -> error("Missing sample for $site")
        }
        return """<html><head><title>Flores</title></head><body>$content</body></html>"""
    }

    @Test fun allManualVideoFormatsReachThePrivateTemporaryFileWithNoNetwork(): Unit = runBlocking {
        val engine = Engine(ctx, nativeOnly = true)
        assumeTrue(engine.canConvert)
        assertFalse(engine.compatibility)
        assertEquals(NativeMature.homes.keys, manualVideoPaths.keys)
        val output = File(ctx.cacheDir, "manual-video-files.tsv")
        output.writeText("site\tformats\tsegments\tbytes\tvideo_us\taudio_us\n")
        val playlist = base + "clip.m3u8"
        val before = ctx.app.queue.items.value
        for ((site, path) in manualVideoPaths) {
            val page = NativeMature.homes.getValue(site) + path
            assertFalse(shareablePage(page))
            val doc = checkNotNull(NativeMature.parse(page, sampleMarkup(site, playlist))) { site }
            val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
            val client = NativeHlsClient { url, _ ->
                calls += url.substringAfterLast('/')
                Reply(url, fixture(url))
            }
            val manifests = NativeManifests { source ->
                assertEquals(site, playlist, source.url)
                client.expand(source)
            }
            val media = checkNotNull(NativeResolver(true, false, manifests = manifests)
                .normalize(page, doc, "native-web", 0)) { site }
            val choice = media.formats.first { !it.audio }
            val plan = checkNotNull(media.nativePlan(choice, true)) { site }
            assertEquals(site, page, plan.clip.url)
            assertEquals(site, "native-web", choice.pageSource)
            assertTrue(site, plan.primary.hls)
            assertEquals(site, playlist, plan.primary.source.url)
            val worker = NativeTransfer(0, false, engine::localFfmpeg, segments = client)
            ctx.inScratch { dir ->
                val file = withTimeout(20_000L) { worker.save(plan, dir) {} }
                val parts = calls.filter { it.endsWith(".ts") }.sorted()
                assertEquals(site, listOf("seg-0.ts", "seg-1.ts", "seg-2.ts"), parts)
                val reader = MediaExtractor()
                try {
                    reader.setDataSource(file.path)
                    val tracks = List(reader.trackCount) { reader.getTrackFormat(it) }
                    fun duration(type: String): Long {
                        val track = tracks.single { it.getString(MediaFormat.KEY_MIME) == type }
                        return track.getLong(MediaFormat.KEY_DURATION).also {
                            assertTrue("$site $type $it", it in 2_750_000L..3_300_000L)
                        }
                    }
                    output.appendText(listOf(site, media.formats.size, parts.size, file.length(),
                        duration("video/avc"), duration("audio/mp4a-latm")).joinToString("\t") + "\n")
                } finally {
                    reader.release()
                }
            }
        }
        assertEquals(before, ctx.app.queue.items.value)
    }

    @Test fun convertHlsToAverageRateMp3(): Unit = runBlocking {
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        val client = NativeHlsClient { url, _ -> Reply(url, fixture(url)) }
        val source = Source(base + "clip.m3u8", emptyMap(), "m3u8_native")
        val rows = client.expand(source)
        val doc = JSONObject().put("title", "SnapSeal").put("duration", 3)
            .put("formats", JSONArray().apply { rows.forEach { put(it) } })
        val info = Metadata.read(doc, "https://www.youtube.com/watch?v=abcdefghijk", true)
        val choice = info.additional.single { it.mp3 && it.bitrate == 70 }
        val plan = checkNotNull(info.nativePlan(choice, true))
        val worker = NativeTransfer(0, true, core::localFfmpeg, segments = client)
        ctx.inScratch { dir ->
            val output = withTimeout(45000) { worker.save(plan, dir) {} }
            assertEquals("mp3", output.extension)
            val reader = MediaExtractor()
            try {
                reader.setDataSource(output.absolutePath)
                assertEquals(1, reader.trackCount)
                val track = reader.getTrackFormat(0)
                val time = track.getLong(MediaFormat.KEY_DURATION)
                assertEquals("audio/mpeg", track.getString(MediaFormat.KEY_MIME))
                assertTrue("duration=$time", time in 2_750_000L..3_300_000L)
                File(ctx.cacheDir, "segments-mp3.tsv").writeText("codec\tbytes\tmicros\nmp3\t${output.length()}\t$time\n")
            } finally { reader.release() }
        }
    }

    private val master = """#EXTM3U
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="captions",LANGUAGE="es",NAME="Español",URI="es.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="captions",LANGUAGE="en",NAME="English",URI="en.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=150000,RESOLUTION=96x64,SUBTITLES="captions"
        clip.m3u8
    """.trimIndent()

    private fun readText(url: String) = when (url) {
        base + "es.m3u8" -> "#EXTM3U\n#EXTINF:1.5,\none.vtt\n#EXTINF:1.5,\ntwo.vtt\n#EXT-X-ENDLIST"
        base + "one.vtt" -> "WEBVTT\n\n00:00:00.000 --> 00:00:01.100\nUno\n\n"
        base + "two.vtt" -> "WEBVTT\n\n00:00:01.600 --> 00:00:02.800\nDos\n\n"
        else -> error("Unexpected subtitle request")
    }

    @Test fun loaderCombinesTheSelectedTextPlaylistAndReportsErrorsAsIo() {
        val doc = JSONObject().put("formats", JSONArray().apply {
            parseNativeHls(master, base + "master.m3u8").formats(emptyMap()).forEach { put(it) }
        })
        val selected = Metadata.read(doc, base, true).subtitles.single { it.language == "es" }
        val uri = Uri.parse(selected.url)
        val factory = DataSource.Factory { error("unexpected media call") }
        val loader = NativeCaptionSource(factory, uri) { selected.manifestVtt { url, _, _ -> readText(url) } }
        val spec = DataSpec.Builder().setUri(uri).build()
        try {
            val bytes = ByteArray(loader.open(spec).toInt())
            assertEquals(bytes.size, loader.read(bytes, 0, bytes.size))
            val text = String(bytes)
            assertTrue("Uno" in text && "Dos" in text && "00:00:01.600" in text)
            assertEquals(uri, loader.uri)
        } finally { loader.close() }
        val denied = NativeCaptionSource(factory, uri) { throw ProtectedMedia() }
        try {
            val error = runCatching { denied.open(spec) }.exceptionOrNull()
            assertTrue(error is java.io.IOException && error.cause is ProtectedMedia)
        } finally { denied.close() }
    }

    @Test fun hlsSubtitlesPlaylistToMp4() = exercise("m3u8", sidecar = true)

    @Test fun hlsTransportStreamToMp4() = exercise("m3u8")
    @Test fun dashWithSeparateAudioAndCaptions() = exercise("mpd")

    @Test fun dashRetainsChosenTracksWhenAnotherManifestUsesTheSameIds() = exercise("mpd", true)

    private fun exercise(ext: String, scoped: Boolean = false, sidecar: Boolean = false): Unit = runBlocking {
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        assertFalse(core.compatibility)
        val dash = ext == "mpd"
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val client = NativeHlsClient { url, _ ->
            requests += url.substringAfterLast('/')
            Reply(url, fixture(url))
        }
        val source = Source(base + "clip.$ext", emptyMap(), if (dash) "dash" else "m3u8_native")
        val rows = if (sidecar) parseNativeHls(master, base + "master.m3u8").formats(emptyMap())
        else if (scoped) {
            val manifests = NativeManifests { input ->
                val alt = input.url != source.url
                NativeDash.parse(input, String(fixture(source.url))).map { track ->
                    track.format.apply { if (alt && optInt("height") > 0) put("height", 32) }
                }
            }
            manifests.expand(listOf("alternate.mpd", "clip.mpd").map {
                JSONObject().put("url", base + it).put("protocol", "dash")
            })
        } else if (dash) NativeDash.parse(source, String(fixture(source.url))).map { it.format }
            else client.expand(source)
        val doc = JSONObject().put("title", "SnapSeal").put("duration", 3)
            .put("formats", JSONArray().apply { rows.forEach { put(it) } })
            .put("chapters", JSONArray()
                .put(JSONObject().put("title", "A").put("start_time", 0))
                .put(JSONObject().put("title", "B").put("start_time", 1.4)))
        if (!sidecar) doc.put("subtitles", JSONObject().put("es", JSONArray().put(
                JSONObject().put("ext", "vtt").put("url", base + "test.vtt"))))
        val info = Metadata.read(doc, source.url, true)
        val video = info.formats.first { !it.audio }
        val text = info.captionsFor(video).single { it.language == "es" }
        assertEquals(sidecar, text.isManifestTrack)
        val selected = video.withOptions(null, text)!!
        if (scoped) {
            assertEquals(2, info.formats.count { !it.audio })
            assertNotNull(manifestScope(selected.selector))
        }
        val plan = checkNotNull(info.nativePlan(selected, true))
        assertEquals(dash, plan.split)
        if (scoped) {
            assertEquals(source.url, plan.primary.source.url)
            assertEquals(source.url, plan.second?.source?.url)
        }
        val worker = NativeTransfer(0, true, core::localFfmpeg, segments = client,
            readDocument = { url, _, _ ->
                if (sidecar) { requests += url.substringAfterLast('/'); readText(url) }
                else if (url == base + "test.vtt") vtt else {
                    requests += url.substringAfterLast('/')
                    String(fixture(url))
                }
            })
        val phases = mutableListOf<TransferProgress>()
        ctx.inScratch { dir ->
            val output = withTimeout(45000) { worker.save(plan, dir) { phases += it } }
            assertEquals("mp4", output.extension)
            if (sidecar) assertEquals(listOf("es.m3u8", "one.vtt", "two.vtt"),
                requests.filter { it.endsWith(".vtt") || it == "es.m3u8" })
            assertEquals(1, phases.count { it.finishing })
            assertTrue(phases.last().finishing)
            assertTrue(phases.zipWithNext().all { (a,b) -> a.downloadedBytes <= b.downloadedBytes })
            if (dash) assertEquals(listOf("clip.mpd"), requests.filter { it.endsWith(".mpd") })
            assertEquals(if (dash) 8 else 3, requests.count { it.endsWith(".ts") || it.endsWith(".m4s") })
            val reader = MediaExtractor()
            try {
                reader.setDataSource(output.absolutePath)
                val tracks = (0 until reader.trackCount).map { reader.getTrackFormat(it) }
                val mimes = tracks.map { it.getString(MediaFormat.KEY_MIME).orEmpty() }
                File(ctx.cacheDir, if (sidecar) "segments-text.tsv" else "segments-$ext.tsv").writeText("format\tbytes\tinputs\ttracks\n" +
                    "$ext\t${output.length()}\t${requests.size}\t${mimes.joinToString(",")}\n")
                assertTrue("Missing video $mimes", "video/avc" in mimes)
                assertTrue("Missing audio $mimes", "audio/mp4a-latm" in mimes)
                assertTrue("Missing caption $mimes", mimes.any { it.startsWith("text/") || "subtitle" in it })
                if (sidecar) {
                    val index = mimes.indexOfFirst { it.startsWith("text/") || "subtitle" in it }
                    reader.selectTrack(index)
                    val sample = java.nio.ByteBuffer.allocate(1024)
                    val cues = mutableListOf<Pair<Long, String>>()
                    while (reader.sampleTrackIndex == index && cues.size < 10) {
                        sample.clear()
                        val size = reader.readSampleData(sample, 0)
                        if (size < 0) break
                        cues += reader.sampleTime to String(sample.array(), 0, size)
                        if (!reader.advance()) break
                    }
                    assertTrue("First $cues", cues.any { "Uno" in it.second })
                    assertTrue("Second $cues", cues.any { it.first in 1_500_000L..1_700_000L && "Dos" in it.second })
                }
                for (kind in listOf("video/", "audio/")) {
                    val track = tracks[mimes.indexOfFirst { it.startsWith(kind) }]
                    assertTrue(track.getLong(MediaFormat.KEY_DURATION) in 2_800_000L..3_200_000L)
                }
            } finally { reader.release() }
        }
    }
}
