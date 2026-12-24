package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic provider rows enter through Metadata.post. No provider process or network is involved. */
@RunWith(AndroidJUnit4::class)
class NativeAdapterTransferDeviceTest {
    private val root = "https://static.example.org/fixture/"
    private val page = "https://www.example.org/post/clip"
    private val manifest = root + "clip.mpd"
    private val inst get() = InstrumentationRegistry.getInstrumentation()

    private class Reply(
        url: String, val data: ByteArray, val range: String? = null, val declared: Long = data.size.toLong()
    ) : HttpsURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun getResponseCode() = if (range == null) 200 else 206
        override fun getContentType() = "application/octet-stream"
        override fun getHeaderField(name: String?) = when (name) {
            "Content-Range" -> range
            "ETag" -> if (range == null) null else "\"edition-one\""
            else -> null
        }
        override fun getContentLengthLong() = declared
        override fun getInputStream() = ByteArrayInputStream(data)
    }

    private fun names(id: Int) = listOf("init-$id.m4s") + (1..3).map { "frag-$id-$it.m4s" }
    private fun row(id: Int) = JSONObject().apply {
        put("format_id", if (id == 0) "opaque-v" else "opaque-a")
        put("url", manifest)
        put("protocol", "http_dash_segments")
        put("manifest_url", manifest)
        put("fragment_base_url", root)
        put("fragments", JSONArray(names(id).map { JSONObject().put("path", it) }))
        put("ext", if (id == 0) "mp4" else "m4a")
        put("vcodec", if (id == 0) "avc1.64000a" else "none")
        put("acodec", if (id == 0) "none" else "mp4a.40.2")
        if (id == 0) put("height", 64).put("width", 96)
        else put("language", "es").put("audio_channels", 1).put("asr", 32000)
    }

    private fun table(vararg rows: JSONObject) = Metadata.post(
        JSONObject().put("title", "SnapSeal").put("duration", 3).put("formats", JSONArray(rows.toList())), page, true)

    private fun audio(protocol: String, name: String) = table(JSONObject().put("url", root + name)
        .put("protocol", protocol).put("ext", "m4a").put("vcodec", "none").put("acodec", "mp4a.40.2"))

    private fun inspect(file: File, expected: Set<String>): Map<String, Int> {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(file.absolutePath)
            val mimes = (0 until reader.trackCount).map { index ->
                val format = reader.getTrackFormat(index)
                reader.selectTrack(index)
                val duration = format.getLong(MediaFormat.KEY_DURATION)
                assertTrue("duration=$duration", duration in 2_700_000L..3_400_000L)
                checkNotNull(format.getString(MediaFormat.KEY_MIME))
            }
            assertEquals(expected.sorted(), mimes.sorted())
            val counts = IntArray(mimes.size)
            while (reader.sampleTrackIndex >= 0) {
                val index = reader.sampleTrackIndex
                counts[index]++
                assertTrue(counts[index] < 1000)
                if (!reader.advance()) break
            }
            assertTrue(counts.all { it > 0 })
            return mimes.indices.associate { mimes[it] to counts[it] }
        } finally { reader.release() }
    }

    @Test fun selectedDashTracksAndRangedHlsCaptionsShareTheLocalMuxer(): Unit = runBlocking {
        val ctx = inst.targetContext
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        assertFalse(core.compatibility)
        val listed = JSONObject().put("ext", "vtt").put("url", root + "es.m3u8").put("protocol", "m3u8_native")
        val media = Metadata.post(JSONObject().put("title", "Texto").put("duration", 3)
            .put("formats", JSONArray(listOf(row(0), row(1))))
            .put("subtitles", JSONObject().put("es", JSONArray().put(listed))), page, true)
        val video = media.formats.first { !it.audio }
        val caption = media.captionsFor(video).single()
        assertTrue(caption.isManifestTrack)
        val choice = checkNotNull(video.withOptions(media.tracks.single(), caption))
        val plan = checkNotNull(media.nativePlan(choice, true))
        assertEquals("opaque-v+opaque-a", plan.format.selector)
        val chunks = listOf("WEBVTT\n\n", "00:00:00.000 --> 00:00:01.100\nUno\n\n",
            "00:00:01.600 --> 00:00:02.800\nDos\n\n").map { it.toByteArray() }
        val expected = chunks.fold(byteArrayOf()) { bytes, chunk -> bytes + chunk }
        val ranges = chunks.mapIndexed { index, bytes ->
            NativeHlsRange(chunks.take(index).sumOf { it.size.toLong() }, bytes.size.toLong())
        }
        val list = """
            #EXTM3U
            #EXT-X-MAP:URI="text.vtt",BYTERANGE="${ranges[0].length}@0"
            #EXTINF:1.5,
            #EXT-X-BYTERANGE:${ranges[1].length}@${ranges[1].start}
            text.vtt
            #EXTINF:1.5,
            #EXT-X-BYTERANGE:${ranges[2].length}
            text.vtt
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()
        val mediaNames = names(0) + names(1)
        val replies = mediaNames.associateWith { name ->
            inst.context.assets.open("segments/$name").use { it.readBytes() }
        }
        val mpd = inst.context.assets.open("segments/clip.mpd").bufferedReader().use { it.readText() }
            .replace("contentType=\"audio\"", "contentType=\"audio\" lang=\"es\"").toByteArray()
        val requests = ConcurrentLinkedQueue<String>()
        val text = mutableListOf<String>()
        val client = NativeHlsClient(2) { url, headers ->
            require(url.startsWith(root))
            val name = url.removePrefix(root)
            requests += name
            when (name) {
                "clip.mpd" -> Reply(url, mpd)
                "es.m3u8" -> Reply(url, list)
                "text.vtt" -> {
                    val requested = headers.getValue("Range")
                    val i = ranges.indexOfFirst { it.header == requested }
                    text += requested
                    val range = ranges[i]
                    val payload = if (i == 2 && text.size == 3) chunks[i].copyOf(7) else chunks[i]
                    Reply(url, payload, "bytes ${range.start}-${range.end}/${expected.size}", range.length)
                }
                else -> Reply(url, replies.getValue(name))
            }
        }
        ctx.inScratch { dir ->
            val worker = NativeTransfer(0, false, core::localFfmpeg, segments = client)
            val output = withTimeout(45_000L) { worker.save(plan, dir) {} }
            assertEquals((mediaNames + "clip.mpd" + "es.m3u8" + List(4) { "text.vtt" }).sorted(), requests.sorted())
            assertEquals(ranges.map { it.header } + ranges.last().header, text)
            assertArrayEquals(expected, dir.resolve("text.vtt").readBytes())
            val reader = MediaExtractor()
            try {
                reader.setDataSource(output.absolutePath)
                val types = (0 until reader.trackCount).map {
                    reader.selectTrack(it)
                    reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
                }
                val videoIndex = types.indexOf("video/avc")
                val audioIndex = types.indexOf("audio/mp4a-latm")
                val subtitle = types.indexOfFirst { it.startsWith("text/") || "subtitle" in it }
                assertTrue(videoIndex >= 0 && audioIndex >= 0 && subtitle >= 0)
                val counts = IntArray(types.size)
                val cues = mutableListOf<Pair<Long, String>>()
                val buffer = ByteBuffer.allocate(1024)
                while (reader.sampleTrackIndex >= 0) {
                    val id = reader.sampleTrackIndex
                    assertTrue(++counts[id] < 1000)
                    if (id == subtitle) {
                        buffer.clear()
                        val size = reader.readSampleData(buffer, 0)
                        cues += reader.sampleTime to String(buffer.array(), 0, size)
                    }
                    if (!reader.advance()) break
                }
                assertEquals(30, counts[videoIndex])
                assertEquals(95, counts[audioIndex])
                assertTrue(cues.any { "Uno" in it.second })
                val second = cues.single { "Dos" in it.second }.first
                assertTrue(second in 1_500_000L..1_700_000L)
                File(ctx.cacheDir, "transport-caption.tsv").writeText(
                    "requests\tranges\tvtt_bytes\tmp4_bytes\tvideo_samples\taudio_samples\tsecond_cue_us\n" +
                    "${requests.size}\t${text.size}\t${expected.size}\t${output.length()}\t" +
                    "${counts[videoIndex]}\t${counts[audioIndex]}\t$second\n")
            } finally { reader.release() }
        }
    }

    @Test fun completeFragmentedMp4IsIndexedOnceAndOrdinaryFilesAreUnchanged(): Unit = runBlocking {
        val ctx = inst.targetContext
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        val report = StringBuilder("container\tprocessed\tvideo_samples\taudio_samples\tbytes\n")
        ctx.inScratch { dir ->
            val source = (0..1).map { id ->
                dir.resolve("source-$id.mp4").apply {
                    outputStream().use { out ->
                        for (part in names(id)) inst.context.assets.open("segments/$part").use { it.copyTo(out) }
                    }
                }
            }
            val url = root + "media.mp4"
            val media = table(JSONObject().put("format_id", "movie").put("url", url)
                .put("protocol", "https").put("ext", "mp4").put("vcodec", "avc1").put("acodec", "aac"))
            val plan = checkNotNull(media.nativePlan(media.formats.first { !it.audio }, true))
            for (fragments in listOf(true, false)) {
                val mode = if (fragments) "fragmented" else "progressive"
                val temp = File(dir, mode).also { check(it.mkdir()) }
                val args = listOf("-i", source[0].path, "-i", source[1].path,
                    "-map", "0:v:0", "-map", "1:a:0", "-c", "copy", "-movflags",
                    if (fragments) "+empty_moov+frag_keyframe+default_base_moof" else "+faststart")
                val bytes = core.localFfmpeg(dir, args, dir.resolve("fixture-$mode.mp4")).readBytes()
                var processed = 0
                val worker = NativeTransfer(0, false, { base, flags, output ->
                    assertTrue("copy" in flags && "+faststart" in flags)
                    processed++
                    core.localFfmpeg(base, flags, output)
                }, files = NativeFile { uri, _ -> Reply(uri, bytes) })
                val result = worker.save(plan, temp) {}
                assertEquals(if (fragments) 1 else 0, processed)
                if (!fragments) assertArrayEquals(bytes, result.readBytes())
                assertNull(inspectDownload(result, plan.format) { fail("output still contains fragments") })
                val counts = inspect(result, setOf("video/avc", "audio/mp4a-latm"))
                val videos = counts.getValue("video/avc")
                val sounds = counts.getValue("audio/mp4a-latm")
                assertEquals(30, videos)
                assertEquals(95, sounds)
                report.append("$mode\t$processed\t$videos\t$sounds\t${result.length()}\n")
            }
        }
        File(ctx.cacheDir, "file-index.tsv").writeText(report.toString())
    }

    @Test fun progressiveAviAndFlvPreserveTheOriginalFilesWithoutProcessing(): Unit = runBlocking {
        val ctx = inst.targetContext
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        val report = StringBuilder("container\trequests\tinput_bytes\toutput_bytes\tvideo_samples\taudio_samples\n")
        for (ext in listOf("avi", "flv")) ctx.inScratch { dir ->
            val inputs = (0..1).map { id ->
                dir.resolve("track-$id.mp4").apply {
                    outputStream().use { output ->
                        for (name in names(id)) inst.context.assets.open("segments/$name").use { it.copyTo(output) }
                    }
                }
            }
            val args = mutableListOf("-i", inputs[0].path, "-i", inputs[1].path, "-map", "0:v:0",
                "-map", "1:a:0", "-c:v", "copy", "-c:a", "libmp3lame", "-ar", "44100", "-b:a", "96k")
            // The source is 10 fps. A copied MP4 time base otherwise makes
            // the AVI muxer announce 600 fps and insert empty interleaves.
            if (ext == "avi") args += listOf("-r:v", "10", "-bsf:v", "h264_mp4toannexb")
            val bytes = core.localFfmpeg(dir, args, dir.resolve("input.$ext")).readBytes()
            val url = root + "movie.$ext"
            val media = table(JSONObject().put("format_id", "public-video").put("url", url)
                .put("protocol", "https").put("ext", ext).put("vcodec", "h264").put("acodec", "mp3"))
            val plan = checkNotNull(media.nativePlan(media.formats.first { !it.audio }, false))
            var requests = 0
            // The transfer itself has no processor, no adapter and no network.
            val worker = NativeTransfer(0, false, null, files = NativeFile { address, _ ->
                assertEquals(url, address)
                requests++
                Reply(address, bytes)
            })
            val output = withTimeout(45_000L) { worker.save(plan, dir) {} }
            assertEquals(ext, output.extension)
            assertEquals(1, requests)
            assertArrayEquals(bytes, output.readBytes())
            // Use a separate MP4 solely to check both tracks with the platform demuxer.
            val check = core.localFfmpeg(dir, listOf("-fflags", "+genpts", "-i", output.path,
                "-map", "0:v:0", "-map", "0:a:0", "-c:v", "copy", "-c:a", "aac"), dir.resolve("check.mp4"))
            val counts = inspect(check, setOf("video/avc", "audio/mp4a-latm"))
            assertEquals(30, counts.getValue("video/avc"))
            report.appendLine("$ext\t$requests\t${bytes.size}\t${output.length()}\t" +
                "${counts.getValue("video/avc")}\t${counts.getValue("audio/mp4a-latm")}")
        }
        File(ctx.cacheDir, "transport-progressive.tsv").writeText(report.toString())
    }

    @Test fun opaqueDashAndAnonymousAudioReachValidatedOutputs(): Unit = runBlocking {
        val ctx = inst.targetContext
        val core = Engine(ctx, nativeOnly = true)
        assumeTrue(core.canConvert)
        assertFalse(core.compatibility)
        val video = "video/avc"
        val aac = "audio/mp4a-latm"
        val mp3 = "audio/mpeg"
        val replies = (names(0) + names(1)).associateWith {
            inst.context.assets.open("segments/$it").use { input -> input.readBytes() }
        }.toMutableMap()
        val xml = inst.context.assets.open("segments/clip.mpd").bufferedReader().use { it.readText() }
            .replace("contentType=\"audio\"", "contentType=\"audio\" lang=\"es\"")
        replies["audio.m3u8"] = ("#EXTM3U\n#EXT-X-MAP:URI=\"init-1.m4s\"\n" +
            names(1).drop(1).joinToString("") { "#EXTINF:1,\n$it\n" } + "#EXT-X-ENDLIST\n").toByteArray()
        val requests = ConcurrentLinkedQueue<String>()
        fun reply(url: String): Reply {
            val name = url.removePrefix(root)
            requests.add(name)
            return Reply(url, replies.getValue(name))
        }
        val worker = NativeTransfer(0, false, core::localFfmpeg,
            files = NativeFile { url, _ -> reply(url) },
            segments = NativeHlsClient(2) { url, _ -> reply(url) },
            readDocument = { url, _, _ ->
                assertEquals(manifest, url)
                requests.add("clip.mpd")
                xml
            })
        val report = StringBuilder("route\trequests\tbytes\tvideo_samples\taudio_samples\telapsed_ms\n")
        suspend fun runRoute(
            route: String, media: Media, format: Format, expected: List<String>, mimes: Set<String>, ext: String
        ) = ctx.inScratch { dir ->
            requests.clear()
            val plan = checkNotNull(media.nativePlan(format, true))
            val start = SystemClock.elapsedRealtime()
            val output = withTimeout(45_000L) { worker.save(plan, dir) {} }
            val elapsed = SystemClock.elapsedRealtime() - start
            assertEquals(expected.sorted(), requests.sorted())
            assertEquals(ext, output.extension)
            val counts = inspect(output, mimes)
            val frames = counts[video] ?: 0
            val sound = counts[aac] ?: counts.getValue(mp3)
            report.appendLine("$route\t${requests.size}\t${output.length()}\t$frames\t$sound\t$elapsed")
            output.readBytes()
        }
        val dash = table(row(0), row(1))
        val selection = checkNotNull(dash.formats.first { !it.audio }.withOptions(dash.tracks.single(), null))
        runRoute("dash-av", dash, selection, listOf("clip.mpd") + names(0) + names(1), setOf(video, aac), "mp4")
        runRoute("dash-mp3", dash, dash.additional.first { it.mp3 && it.bitrate == 128 },
            listOf("clip.mpd") + names(1), setOf(mp3), "mp3")
        val hls = audio("m3u8_native", "audio.m3u8")
        val original = runRoute("hls-audio", hls, hls.formats.first { !it.mp3 },
            listOf("audio.m3u8") + names(1), setOf(aac), "m4a")
        replies["audio.m4a"] = original
        val direct = audio("https", "audio.m4a")
        val copy = runRoute("https-audio", direct, direct.formats.first { !it.mp3 },
            listOf("audio.m4a"), setOf(aac), "m4a")
        assertArrayEquals(original, copy)
        File(ctx.cacheDir, "transport-adapter.tsv").writeText(report.toString())
    }
}
