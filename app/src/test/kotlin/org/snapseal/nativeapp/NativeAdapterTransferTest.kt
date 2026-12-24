package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Adapter-shaped rows, local clear audiovisual fixture and in-memory HTTP responses only. */
class NativeAdapterTransferTest {
    @get:Rule val files = TemporaryFolder()
    private val root = "https://static.example.org/vod/"
    private val page = "https://www.example.org/post/123"
    private val manifest = root + "clip.mpd?edition=one"
    private val xml = segmentFixture("clip.mpd").decodeToString()

    private class Reply(address: String, private val data: ByteArray, private val declared: Long = data.size.toLong()) :
        HttpsURLConnection(URL(address)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun getResponseCode() = 200
        override fun getContentType() = "application/octet-stream"
        override fun getHeaderField(name: String?): String? = null
        override fun getContentLengthLong() = declared
        override fun getInputStream() = ByteArrayInputStream(data)
    }

    private fun names(id: Int) = listOf("init-$id.m4s") + (1..3).map { "frag-$id-$it.m4s" }
    private fun track(id: Int) = names(id).fold(byteArrayOf()) { bytes, file -> bytes + segmentFixture(file) }
    private fun row(id: Int) = JSONObject().apply {
        put("format_id", if (id == 0) "provider-v" else "provider-a")
        put("protocol", "http_dash_segments")
        put("url", root + "representation-$id")
        put("fragment_base_url", root)
        put("manifest_url", manifest)
        put("ext", if (id == 0) "mp4" else "m4a")
        put("vcodec", if (id == 0) "avc1.64000a" else "none")
        put("acodec", if (id == 0) "none" else "mp4a.40.2")
        put("http_headers", JSONObject().put("Accept", "*/*"))
        if (id == 0) put("width", 96).put("height", 64).put("fps", 10.0)
        else put("asr", 32000).put("audio_channels", 1).put("abr", 24)
        put("fragments", JSONArray(names(id).map { name ->
            if (id == 0) JSONObject().put("path", name) else JSONObject().put("url", root + name)
        }))
    }
    private fun table(vararg rows: JSONObject) = Metadata.post(
        JSONObject().put("title", "Local").put("duration", 3).put("formats", JSONArray(rows.toList())), page, true)
    private fun Media.videoPlan() = nativePlan(formats.first { !it.audio }, true)
    private class AtMux : Exception()

    @Test fun aSharedMpdMustBeCompleteBeforeEitherTrackStarts(): Unit = runBlocking {
        val plan = checkNotNull(table(row(0), row(1)).videoPlan())
        val requests = mutableListOf<String>()
        val client = NativeHlsClient(2, { _, _ -> error("No media before validation") }, { url, headers ->
            requests += url
            assertEquals(mapOf("Accept" to "*/*"), headers)
            val bytes = xml.toByteArray()
            if (requests.size == 1) Reply(url, bytes, bytes.size + 1L) else throw NativeHttpError(403)
        })
        val worker = NativeTransfer(0, false, null, segments = client)
        val failure = runCatching { worker.save(plan, files.root) {} }.exceptionOrNull()
        assertEquals(403, (failure as? NativeHttpError)?.status)
        assertEquals(listOf(manifest, manifest), requests)
        assertTrue(files.root.listFiles()!!.isEmpty())
    }

    @Test fun twoOpaqueSelectorsUseOneSnapshotAndReuseOnlyValidatedInputs(): Unit = runBlocking {
        val video = row(0)
        val media = table(video, row(1))
        val plan = checkNotNull(media.videoPlan())
        assertEquals("provider-v+provider-a", plan.format.selector)
        assertEquals("provider-v", plan.primary.id)
        assertEquals(manifest, plan.primary.source.url)
        assertEquals(plan.primary.source, plan.second?.source)
        assertNull(media.nativePlan(plan.format, false))
        // The job must have no dependency on mutable provider objects.
        video.getJSONArray("fragments").getJSONObject(0).put("path", "changed")
        val requests = ConcurrentLinkedQueue<String>()
        var documents = 0
        val client = NativeHlsClient(2) { url, headers ->
            val file = url.removePrefix(root)
            assertTrue(file in names(0) + names(1))
            assertEquals(mapOf("Accept" to "*/*"), headers)
            requests.add(file)
            Reply(url, segmentFixture(file))
        }
        val worker = NativeTransfer(0, false, { dir, args, output ->
            assertEquals("mp4", output.extension)
            assertEquals(listOf("-i", dir.resolve("video.hls.mp4").absolutePath,
                "-i", dir.resolve("audio.hls.mp4").absolutePath), args.take(4))
            assertTrue(args.none { "https:" in it })
            assertArrayEquals(track(0), File(args[1]).readBytes())
            assertArrayEquals(track(1), File(args[3]).readBytes())
            throw AtMux()
        }, readDocument = { url, _, headers ->
            assertEquals(manifest, url)
            assertEquals(mapOf("Accept" to "*/*"), headers)
            documents++
            xml
        }, segments = client)
        repeat(2) {
            val result = runCatching { worker.save(plan, files.root) {} }.exceptionOrNull()
            if (result !is AtMux) throw AssertionError("Expected remux", result)
            assertEquals(it + 1, documents)
            assertEquals((names(0) + names(1)).sorted(), requests.sorted())
        }
        for (file in files.root.listFiles()!!.filter { it.extension == "state" }) {
            assertFalse("https:" in file.readText(Charsets.ISO_8859_1))
        }
    }

    @Test fun conversionOfSegmentedAudioRequestsNoVideo(): Unit = runBlocking {
        val media = table(row(0), row(1))
        val choice = media.additional.first { it.mp3 && it.bitrate == 128 }
        val plan = checkNotNull(media.nativePlan(choice, true))
        assertEquals("provider-a", plan.primary.id)
        assertFalse(plan.split)
        val requests = mutableListOf<String>()
        var reads = 0
        val worker = NativeTransfer(0, false, { _, args, output ->
            assertEquals("mp3", output.extension)
            assertTrue("128k" in args && "libmp3lame" in args)
            assertArrayEquals(track(1), File(args[1]).readBytes())
            throw AtMux()
        }, segments = NativeHlsClient { url, _ ->
            val name = url.removePrefix(root)
            requests += name
            Reply(url, segmentFixture(name))
        }, readDocument = { url, _, _ -> assertEquals(manifest, url); reads++; xml })
        val result = runCatching { worker.save(plan, files.root) {} }.exceptionOrNull()
        if (result !is AtMux) throw AssertionError("Expected audio conversion", result)
        assertEquals(1, reads)
        assertEquals(names(1), requests)
    }

    @Test fun mismatchInEitherRepresentationStopsBothBeforeAnySegment(): Unit = runBlocking {
        val plan = checkNotNull(table(row(0), row(1)).videoPlan())
        val changed = listOf(
            xml.replace("type=\"static\"", "type=\"dynamic\""),
            xml.replace("width=\"96\"", "width=\"160\""),
            xml.replace("height=\"64\"", "height=\"120\""),
            xml.replace("frameRate=\"10/1\"", "frameRate=\"5/1\""),
            xml.replace("mp4a.40.2", "mp4a.40.5"),
            xml.replace("audioSamplingRate=\"32000\"", "audioSamplingRate=\"24000\""),
            xml.replace("value=\"1\"", "value=\"2\""),
            xml.replace("frag-", "other-")
        )
        for (document in changed + xml.replace("<ProgramInformation>", "<ContentProtection/><ProgramInformation>")) {
            assertNotEquals(xml, document)
            val worker = NativeTransfer(0, false, null, readDocument = { _, _, _ -> document },
                segments = NativeHlsClient { _, _ -> error("Unexpected media request") })
            val result = runCatching { worker.save(plan, files.root) {} }.exceptionOrNull()
            if ("ContentProtection" in document) assertTrue(result is ProtectedMedia)
            else assertTrue("Expected refusal, got $result", result is IOException)
            assertTrue(files.root.listFiles()!!.isEmpty())
        }
        val source = plan.primary.source
        val tracks = NativeDash.parse(source, xml)
        assertTrue(runCatching { plan.primary.bindDashOffer(tracks + tracks) }.exceptionOrNull() is IOException)
    }

    @Test fun incompleteInstructionsNeverBecomeProgressiveOrGuessADashTrack() {
        val missing = row(0).apply { remove("manifest_url") }
        val ranged = row(0).apply { getJSONArray("fragments").getJSONObject(0).put("range", "0-23") }
        val credential = row(0).apply { getJSONObject("http_headers").put("Authorization", "unused") }
        val blocked = row(0).apply { getJSONArray("fragments").getJSONObject(0).put("path", "https://localhost/x") }
        val alternatives = listOf(missing, ranged, credential, blocked, row(0).put("fragments", JSONArray()),
            row(0).put("manifest_url", "http://static.example.org/media.mpd"),
            row(0).put("manifest_url", "https://127.0.0.1/index.mpd"), row(0).put("is_live", true),
            row(0).put("extra_param_to_segment_url", "unsupported"))
        for (video in alternatives) assertNull(table(video, row(1)).videoPlan())
        assertNull(table(row(0), row(1).put("manifest_url", root + "other.mpd")).videoPlan())
        assertNull(table(row(0), row(1).put("protocol", "https")).videoPlan())
        assertTrue(runCatching { table(row(0).put("has_drm", true)) }.exceptionOrNull() is ProtectedMedia)
    }

    @Test fun refreshedAdapterIdCannotChangeDisplayedQualityOrEntry() {
        val media = table(row(0), row(1))
        val choice = media.formats.first { !it.audio }
        val lower = table(row(0).put("height", 32), row(1))
        assertNull(lower.nativePlan(choice, true))
        assertNull(media.nativePlan(choice.copy(selector = "provider-v"), true))
        assertNull(media.nativePlan(choice.copy(selector = "provider-v+provider-v"), true))
        val solo = table(row(0).apply { remove("format_id") })
        val stale = solo.formats.first().copy(label = "1080p · MP4")
        assertNull(solo.nativePlan(stale, true))
        assertNull(media.copy(clip = media.clip.copy(itemIndex = 1)).nativePlan(choice.copy(playlistIndex = 2), true))
        assertNull(media.nativePlan(choice.copy(selector = "bv-removed"), true))
        assertNull(media.nativePlan(Format("MP3", "removed", true, mp3 = true), true))
    }

    @Test fun webmSelectionMatchesEncodedDimensionsLanguageAndEveryAddressInOrder() {
        val document = """
            <MPD mediaPresentationDuration="PT3S"><Period>
                <AdaptationSet mimeType="video/webm" codecs="vp9" frameRate="10">
                    <SegmentTemplate initialization="init-0.m4s" media="frag-0-@Number@.m4s" duration="1"/>
                    <Representation id="visual" width="64" height="96"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/webm" codecs="opus" lang="es" audioSamplingRate="32000">
                    <AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="1"/>
                    <SegmentTemplate initialization="init-1.m4s" media="frag-1-@Number@.m4s" duration="1"/>
                    <Representation id="sound"/>
                </AdaptationSet>
            </Period></MPD>
        """.trimIndent().replace('@', '$').replace(".m4s", ".chk")
        fun webm(id: Int) = JSONObject(row(id).toString().replace(".m4s", ".chk")).put("ext", "webm")
        val video = webm(0).put("vcodec", "vp9").put("width", 64).put("height", 96)
        val audio = webm(1).put("acodec", "opus").put("language", "es")
        val plan = checkNotNull(table(video, audio).videoPlan())
        val snapshot = NativeDash.parse(plan.primary.source, document)
        // The UI's portrait quality can use the short edge.
        assertEquals("dash-0-visual", plan.primary.copy(height = 64).bindDashOffer(snapshot).id)
        assertEquals("dash-1-sound", plan.second!!.bindDashOffer(snapshot).id)
        val wrongLanguage = NativeDash.parse(plan.primary.source, document.replace("lang=\"es\"", "lang=\"en\""))
        assertTrue(runCatching { plan.second!!.bindDashOffer(wrongLanguage) }.exceptionOrNull() is IOException)
        val fragments = video.getJSONArray("fragments")
        val old = fragments.getJSONObject(1)
        fragments.put(1, fragments.getJSONObject(2)).put(2, old)
        val reordered = checkNotNull(table(video, audio).videoPlan())
        assertTrue(runCatching { reordered.primary.bindDashOffer(snapshot) }.exceptionOrNull() is IOException)
    }

    @Test fun restrictionFollowsEveryDashAndHlsTargetWithoutReachingUnrelatedHosts(): Unit = runBlocking {
        val youtube = "https://www.youtube.com/synthetic/"
        val addresses = names(1).mapIndexed { i, name -> (if (i % 2 == 0) root else youtube) + name }
        val mpd = """
            <MPD mediaPresentationDuration="PT3S"><Period>
                <AdaptationSet mimeType="audio/mp4" codecs="mp4a.40.2" audioSamplingRate="32000">
                    <AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="1"/>
                    <Representation id="main"><SegmentList duration="1">
                        <Initialization sourceURL="${addresses.first()}"/>
                        ${addresses.drop(1).joinToString("") { """<SegmentURL media="$it"/>""" }}
                    </SegmentList></Representation>
                </AdaptationSet>
            </Period></MPD>
        """.trimIndent()
        val hls = "#EXTM3U\n#EXT-X-MAP:URI=\"${addresses.first()}\"\n" +
            addresses.drop(1).joinToString("") { "#EXTINF:1,\n$it\n" } + "#EXT-X-ENDLIST"
        val dash = table(row(1).put("manifest_url", youtube + "index.mpd")
            .put("fragments", JSONArray(addresses.map { JSONObject().put("url", it) })))
        for (media in listOf(dash, anonymous("m3u8_native", "audio.m3u8"))) for (mode in listOf(true, false)) {
            val calls = mutableListOf<String>()
            fun checkTarget(url: String, headers: Map<String, String>) {
                assertEquals(if (mode && url.startsWith(youtube)) "Strict" else null, headers["YouTube-Restrict"])
                calls += url
            }
            val worker = NativeTransfer(0, false, { _, _, _ -> throw AtMux() }, restricted = mode,
                readDocument = { url, _, headers -> checkTarget(url, headers); mpd },
                segments = NativeHlsClient { url, headers ->
                    checkTarget(url, headers)
                    Reply(url, if (url.endsWith(".m3u8")) hls.toByteArray()
                        else segmentFixture(url.substringAfterLast('/')))
                })
            val selection = checkNotNull(media.nativePlan(media.formats.first { !it.mp3 }, true))
            val result = runCatching { worker.save(selection, files.newFolder()) {} }.exceptionOrNull()
            if (result !is AtMux) throw AssertionError("Expected all four fragments", result)
            assertEquals(listOf(selection.primary.source.url) + addresses, calls)
        }
    }

    private fun anonymous(protocol: String, name: String) = table(JSONObject().put("protocol", protocol)
        .put("url", root + name).put("ext", "m4a").put("acodec", "mp4a.40.2").put("vcodec", "none"))

    @Test fun progressiveAviAndFlvRequireContainerHeadersAndNeverTreatTheSuffixAsProof() {
        val avi = "RIFF....AVI LIST....hdrlavih".toByteArray()
        val flv = byteArrayOf(70, 76, 86, 1, 5, 0, 0, 0, 9, 0, 0, 0, 0, 18, 0, 0, 8, 0, 0, 0, 0, 0, 0, 0)
        for ((ext, bytes) in listOf("avi" to avi, "flv" to flv)) {
            val media = table(JSONObject().put("protocol", "https").put("url", root + "item.$ext")
                .put("format_id", "movie").put("ext", ext).put("vcodec", "h264").put("acodec", "mp3"))
            val plan = checkNotNull(media.nativePlan(media.formats.first { !it.audio }, false))
            assertTrue(plan.primary.direct)
            assertEquals(plan.primary.playableKind, identifyMedia(bytes, ext))
            assertNull(identifyMedia(bytes.copyOf(18), ext))
            assertNull(identifyMedia("<html>bad response</html>".toByteArray(), ext))
        }
        assertNull(identifyMedia(avi.clone().apply { this[20] = 0 }))
        for (index in listOf(3, 4, 5, 8, 9, 13, 23))
            assertNull("offset $index", identifyMedia(flv.clone().apply { this[index] = -1 }))
        assertEquals(NativeKind("flv", true), identifyMedia(flv.clone().apply { this[4] = 4 }))
    }

    @Test fun anonymousAudioFileUsesTheDisplayedSelectorWithoutRequiringConversion(): Unit = runBlocking {
        val media = anonymous("https", "audio.m4a")
        val raw = media.formats.first { !it.mp3 }
        assertEquals("bestaudio", raw.selector)
        val plan = checkNotNull(media.nativePlan(raw, false))
        assertTrue(plan.primary.direct)
        val audio = track(1)
        var requests = 0
        val worker = NativeTransfer(0, false, null, files = NativeFile { url, _ ->
            assertEquals(root + "audio.m4a", url)
            requests++
            Reply(url, audio)
        })
        val output = worker.save(plan, files.root) {}
        assertEquals(1, requests)
        assertEquals("m4a", output.extension)
        assertArrayEquals(audio, output.readBytes())
        assertEquals(raw.selector, media.nativePlan(media.formats.first { it.mp3 }, true)?.primary?.id)
    }

    @Test fun anonymousHlsAudioUsesMapAndTheSameLocalM4aMuxer(): Unit = runBlocking {
        val media = anonymous("m3u8_native", "audio.m3u8")
        val raw = media.formats.first { !it.mp3 }
        assertNull(media.nativePlan(raw, false))
        val plan = checkNotNull(media.nativePlan(raw, true))
        val list = "#EXTM3U\n#EXT-X-MAP:URI=\"init-1.m4s\"\n" +
            names(1).drop(1).joinToString("") { "#EXTINF:1,\n$it\n" } + "#EXT-X-ENDLIST\n"
        val requests = mutableListOf<String>()
        val client = NativeHlsClient { url, _ ->
            val name = url.removePrefix(root)
            requests += name
            Reply(url, if (name == "audio.m3u8") list.toByteArray() else segmentFixture(name))
        }
        val worker = NativeTransfer(0, false, { _, args, output ->
            assertEquals("m4a", output.extension)
            assertTrue("copy" in args && "0:a:0" in args)
            assertArrayEquals(track(1), File(args[1]).readBytes())
            throw AtMux()
        }, segments = client)
        val result = runCatching { worker.save(plan, files.root) {} }.exceptionOrNull()
        if (result !is AtMux) throw AssertionError("Expected HLS remux", result)
        assertEquals(listOf("audio.m3u8") + names(1), requests)
    }
}
