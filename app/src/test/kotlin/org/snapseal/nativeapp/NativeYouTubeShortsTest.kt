package org.snapseal.nativeapp

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.snapseal.nativeapp.NativeYouTube.Purpose

class NativeYouTubeShortsTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val short = "https://www.youtube.com/shorts/$id"
    private val page = checkNotNull(NativeYouTube.page(short))
    private val file = "https://media.googlevideo.com/video/example.mp4?a=1%2B2"
    private val direct = JSONObject().put("itag", 18).put("mimeType", "video/mp4")
        .put("height", 640).put("width", 360).put("qualityLabel", "360p").put("contentLength", "24680")
        .put("url", file)

    private fun html(data: JSONObject) = """
        <script>var ytInitialPlayerResponse={
          "videoDetails":{"videoId":"$id","title":"Short","lengthSeconds":"10",
            "shortDescription":"0:00 Inicio\n0:05 Fin"},
          "playabilityStatus":{"status":"OK"},"streamingData":$data,
          "captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[{
            "languageCode":"es","baseUrl":"https://www.youtube.com/api/timedtext?v=$id&fmt=vtt"
          }]}}
        };</script>
    """.trimIndent()

    @Test fun verticalQualityAndEstimatedBytesAgreeWithThePublishedTable() {
        val other = JSONObject().put("mimeType", "video/mp4").put("itag", 135)
            .put("height", 1080).put("width", 608).put("qualityLabel", "480p60 HDR")
            .put("contentLength", "35000").put("url", "https://media.googlevideo.com/video/second.mp4")
        val streams = JSONObject().put("formats", JSONArray().put(direct).put(other))
        var numbers: YouTubePreview? = null
        val data = checkNotNull(NativeYouTube.parseDocument(page, html(streams).reader(), false, Purpose.PLAYBACK) {
            numbers = it
        })
        assertEquals(mapOf(360 to 24680L, 480 to 35000L), numbers?.videoBytes)
        val rows = data.getJSONArray("formats").items()
        assertEquals(listOf("360p", "480p"), rows.map { it.text("qualityLabel") })
        assertEquals(listOf(640, 1080), rows.map { it.optInt("height") })
        val media = Metadata.read(data, short, true)
        assertEquals(listOf("480p · MP4", "360p · MP4"), media.formats.filterNot { it.audio }.map { it.label })
        val selection = media.formats.single { it.selector == "18" }
        val plan = checkNotNull(media.nativePlan(selection, true))
        assertEquals(file, plan.primary.source.url)
        assertEquals(360, plan.primary.height)
        assertEquals(24680L, plan.estimatedBytes)
    }

    @Test fun malformedLabelsFallBackToDimensionsAndNeverCreateImpossibleQualities() {
        val row = JSONObject().put("width", 720).put("height", 1280)
        assertEquals(720, row.youtubeQuality())
        for (label in listOf("1080p/720p", "144p;garbage", "0480p", "99999p", "2160p", "x".repeat(1000)))
            assertEquals(720, row.put("qualityLabel", label).youtubeQuality())
        assertEquals(480, row.put("qualityLabel", "480p60").youtubeQuality())
        assertEquals(1080, JSONObject().put("qualityLabel", "1080p").youtubeQuality())
        assertNull(JSONObject().put("width", 720).youtubeQuality())
    }

    @Test fun theAdapterAndTheNativePreviewAgreeAcrossQueuePersistenceAndBatchLimits() {
        fun row(id: Int, width: Int, height: Int, note: String) =
            JSONObject().put("format_id", id.toString()).put("protocol", "https").put("ext", "mp4")
                .put("url", "https://media.googlevideo.com/example/$id.mp4")
                .put("acodec", "mp4a").put("vcodec", "avc1").put("width", width).put("height", height)
                .put("format_note", note)
        val low = row(18, 360, 640, "360p")
        val middle = row(35, 608, 1080, "480p60, stereo")
        val high = row(22, 720, 1280, "")
        val table = JSONObject().put("title", "Short").put("extractor", "youtube")
            .put("formats", JSONArray().put(low).put(middle).put(high))
        val media = Metadata.read(table, short, true)
        assertEquals(listOf(720, 480, 360), media.variants.map { it.height })
        assertEquals(listOf(640, 1080, 1280), listOf(low, middle, high).map { it.optInt("height") })
        val expected = QualityPreference.VIDEO_480
        val option = checkNotNull(expected.request(YouTubePreview(0, 0, mapOf(480 to 35000L)), "es"))
        val task = Transfer(java.util.UUID.randomUUID().toString(), "Short", short, option, automaticName = true)
        val chosen = Transfer.decode(task.encode()).resolveQuality(media).format
        assertEquals("480p · MP4", chosen.label)
        assertEquals("35", chosen.selector)
        assertEquals(480, media.nativePlan(chosen, true)?.primary?.height)
        val limits = batchFormats(true)
        fun limit(height: Int) = media.nativePlan(limits.single { it.label == "Hasta ${height}p" }, true)
        assertEquals("18", limit(360)?.primary?.id)
        assertEquals("35", limit(480)?.primary?.id)
        assertEquals("22", limit(720)?.primary?.id)
        assertNull(limit(240))
        val missing = Metadata.read(table.put("formats", JSONArray().put(low).put(high)), short, true)
        assertThrows(IllegalStateException::class.java) { task.resolveQuality(missing) }
    }

    @Test fun portraitNormalizationBelongsToYouTubeOnlyAndPreservesLandscapeRows() {
        val stream = JSONObject().put("url", file).put("format_id", "18").put("ext", "mp4")
            .put("acodec", "mp4a").put("vcodec", "avc1")
            .put("height", 640).put("width", 360).put("format_note", "360p")
        val table = JSONObject().put("title", "Video").put("formats", JSONArray().put(stream))
        fun selected(url: String) = Metadata.read(table, url, false).formats.single().label
        assertEquals("640p · MP4", selected("https://example.org/post"))
        assertEquals("360p · MP4", selected(short))
        table.put("extractor", "Generic")
        assertEquals("640p · MP4", selected(short))
        table.put("extractor", "youtube")
        stream.put("height", 720).put("width", 1280)
        assertEquals("720p · MP4", selected(short))
    }

    @Test fun aPlayableShortStopsReadingBeforeTheNextFeedButKeepsPlayerMetadata() {
        val streams = JSONObject().put("formats", JSONArray().put(direct))
        val related = """{"compactVideoRenderer":{"videoId":"22222222222","title":{"simpleText":"Next"}}}"""
        val next = """<script>var ytInitialData={"contents":{"twoColumnWatchNextResults":{"secondaryResults":{"secondaryResults":{"results":[$related]}}}}};</script>"""
        val player = html(streams)
        val tail = """<script>var menu="${"x".repeat(520_000)}";</script>"""
        val document = player + tail + next
        val source = document.byteInputStream()
        val reader = PageBytes(source, 128_000, EmptyCoroutineContext).bufferedReader()
        val data = checkNotNull(NativeYouTube.parseDocument(page, reader, false, Purpose.PLAYBACK))
        assertTrue(source.available() > 400_000)
        assertEquals(file, data.getJSONArray("formats").items().single().text("url"))
        assertTrue(data.getJSONObject("subtitles").has("es"))
        assertEquals(2, data.getJSONArray("chapters").length())
        assertEquals(0, data.getJSONArray("related_videos").length())
        val details = checkNotNull(NativeYouTube.inspect(short, document))
        assertEquals(1, details.getJSONArray("related_videos").length())
        val before = checkNotNull(NativeYouTube.parseDocument(page, (next + player).reader(), false, Purpose.PLAYBACK))
        assertEquals(1, before.getJSONArray("related_videos").length())
    }

    @Test fun aStaticManifestCanCompleteSoundOnlyOrSilentDirectOffers() = runBlocking {
        val dash = "https://manifest.googlevideo.com/api/manifest/dash/recording"
        val single = JSONObject().put("itag", 140).put("mimeType", "audio/mp4")
            .put("url", "https://media.googlevideo.com/video/audio.m4a")
        for (row in listOf(single, direct)) {
            val streams = JSONObject().put("adaptiveFormats", JSONArray().put(row)).put("dashManifestUrl", dash)
            val data = checkNotNull(NativeYouTube.inspect(short, html(streams)))
            val rows = data.getJSONArray("formats").items()
            assertEquals(listOf("https", "dash"), rows.map { it.text("protocol") })
            var calls = 0
            val resolver = NativeResolver(true, false, manifests = NativeManifests { source ->
                calls++
                assertEquals(dash, source.url)
                listOf(JSONObject().put("format_id", "dash-video").put("protocol", "https")
                    .put("url", file).put("ext", "mp4").put("height", 720)
                    .put("vcodec", "avc1").put("acodec", "mp4a"))
            })
            val media = checkNotNull(resolver.normalize(short, data, "native-youtube", 0))
            assertEquals(1, calls)
            assertTrue(media.formats.any { it.label == "720p · MP4" })
            assertTrue(media.formats.none { '+' in it.selector })
        }
        val complete = JSONObject().put("adaptiveFormats", JSONArray().put(single).put(direct))
            .put("dashManifestUrl", dash)
        val rows = NativeYouTube.inspect(short, html(complete))!!.getJSONArray("formats").items()
        assertEquals(listOf("https", "https"), rows.map { it.text("protocol") })
    }

    @Test fun anUnqualifiedManifestCannotLiftAnExplicitlyProtectedTable() {
        val rows = JSONArray().put(direct.put("drmFamilies", JSONArray().put("example")))
        val streams = JSONObject().put("formats", rows)
            .put("hlsManifestUrl", "https://manifest.googlevideo.com/master.m3u8")
            .put("dashManifestUrl", "https://manifest.googlevideo.com/main.mpd")
        val data = checkNotNull(NativeYouTube.inspect(short, html(streams)))
        assertTrue(data.optBoolean("has_drm"))
        assertEquals(0, data.getJSONArray("formats").length())
        assertThrows(ProtectedMedia::class.java) {
            NativeYouTube.parseDocument(page, html(streams).reader(), false, Purpose.PLAYBACK) {
                fail("Unexpected preview")
            }
        }
    }
}
