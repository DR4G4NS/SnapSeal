package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic pages only. No fixture or assertion contains a real stream URL. */
class NativeYouTubeTest {
    private val id = "a1B2c3D4e5_"
    private val page = "https://www.youtube.com/watch?v=$id"
    private val channel = "UCabcdefghijklmnopqrstuv"

    private fun path(vararg keys: String, value: Any): JSONObject {
        var child = value
        for (key in keys.reversed()) child = JSONObject().put(key, child)
        return child as JSONObject
    }

    private fun title(text: String) = JSONObject().put("simpleText", text)
    private fun pictures() = JSONObject().put("thumbnails", JSONArray().put(JSONObject()
        .put("width", 640).put("url", "https://i.ytimg.com/vi/$id/photo.jpg")))

    private fun publicPlayer(): JSONObject {
        val detail = JSONObject().put("videoId", id).put("title", "Música {una, \"dos\"} [ensayo]")
            .put("lengthSeconds", "135").put("viewCount", "4058").put("author", "Grupo")
            .put("channelId", channel).put("thumbnail", pictures())
            .put("shortDescription", "0:00 Entrada\n1:25 Coro\n3:12 Fuera")
        return JSONObject().put("videoDetails", detail).put("playabilityStatus", JSONObject().put("status", "OK"))
            .put("microformat", JSONObject().put("playerMicroformatRenderer", JSONObject()
                .put("isFamilySafe", true).put("publishDate", "2025-04-19T15:28:01Z")))
    }

    private fun document(response: JSONObject, extra: JSONObject? = null): String = buildString {
        append("<html><head><script>var ytInitialPlayerResponse = ").append(response)
        append(";var ignored = {message: 'unrelated'};</script>")
        if (extra != null) append("<script>window[\"ytInitialData\"] = ").append(extra).append(";</script>")
        append("</head></html>")
    }

    private fun stream(itag: Int, type: String, name: String = "$itag") = JSONObject()
        .put("itag", itag).put("mimeType", type).put("url", "https://sample.googlevideo.com/media/$name")

    @Test fun recognizesOnlyValidPublicVideoLinksAndRedirects() = runBlocking {
        val pages = listOf(page, "https://youtube.com/watch?list=demo&v=$id",
            "https://m.youtube.com/shorts/$id", "https://youtu.be/$id?t=45",
            "https://www.youtube.com/live/$id", "https://music.youtube.com/watch?v=$id",
            "https://www.youtube-nocookie.com/embed/$id")
        for (url in pages) assertTrue(url, NativeYouTube.supports(url))
        for (bad in listOf("http://youtube.com/watch?v=$id", "https://youtube.com.evil.example/watch?v=$id",
                "https://user@youtube.com/watch?v=$id", "https://youtube.com:9999/watch?v=$id",
                "https://youtube.com/playlist?list=demo", "https://youtube.com/@example", "$page&v=$id",
                "https://youtube.com/shorts/$id/trailing", "https://youtu.be/bad", "$page&access_token=x")) {
            assertFalse(bad, NativeYouTube.supports(bad))
        }
        var count = 0
        val data = NativeYouTube.read("https://youtu.be/$id?feature=share", true) { url, limit, headers, allow ->
            count++
            assertEquals(page, url)
            assertTrue(limit in 1..4_000_000)
            assertEquals("Strict", headers["YouTube-Restrict"])
            assertTrue(allow(page))
            assertFalse(allow("https://www.youtube.com/watch?v=00000000000"))
            assertFalse(allow("https://accounts.google.com/"))
            document(publicPlayer())
        }
        assertEquals(1, count)
        assertEquals(id, data?.text("id"))
    }

    @Test fun strictPagesRequireFamilySafePublicMetadata() = runBlocking {
        val unsafe = publicPlayer()
        unsafe.ytAt("microformat", "playerMicroformatRenderer")!!.put("isFamilySafe", false)
        assertNull(NativeYouTube.read(page, true) { _, _, _, _ -> document(unsafe) })
        assertNotNull(NativeYouTube.read(page, false) { _, _, headers, _ ->
            assertFalse(headers.containsKey("YouTube-Restrict"))
            document(unsafe)
        })
        val privatePage = publicPlayer()
        privatePage.getJSONObject("videoDetails").put("isPrivate", true)
        assertNull(NativeYouTube.inspect(page, document(privatePage)))
        val gated = publicPlayer()
        gated.getJSONObject("playabilityStatus").put("status", "LOGIN_REQUIRED")
        assertNull(NativeYouTube.inspect(page, document(gated)))
        assertNull(NativeYouTube.inspect("https://youtu.be/00000000000", document(publicPlayer())))
    }

    @Test fun directAndSeparateStreamsReachTheExistingMetadataReader() {
        val mux = stream(18, "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"").put("height", 360)
            .put("width", 640).put("fps", 30).put("contentLength", "12000")
            .put("url", "https://sample.googlevideo.com/media/movie?a=abc%2Bdef&order=2")
        val visual = stream(137, "video/mp4; codecs=\"avc1.640028\"").put("height", 1080)
            .put("contentLength", "48000")
        fun audio(code: String, default: Boolean) =
            stream(140, "audio/mp4; codecs=\"mp4a.40.2\"", code).put("contentLength", "8000")
                .put("averageBitrate", 128000).put("audioChannels", 2).put("audioSampleRate", "48000")
                .put("audioTrack", JSONObject().put("id", "$code.0").put("audioIsDefault", default))
        val streamData = JSONObject().put("formats", JSONArray().put(mux)).put("adaptiveFormats",
            JSONArray().put(visual).put(audio("es", false)).put(audio("en", true)))
        val raw = NativeYouTube.inspect(page, document(publicPlayer().put("streamingData", streamData)))!!
        val formats = raw.getJSONArray("formats").items().associateBy { it.text("format_id") }
        assertEquals(setOf("18", "137", "140", "140-es.0"), formats.keys)
        assertEquals(mux.text("url"), formats.getValue("18").text("url"))
        assertEquals("none", formats.getValue("137").text("acodec"))
        assertEquals("m4a", formats.getValue("140").text("ext"))
        assertEquals(128, formats.getValue("140").optInt("abr"))
        assertEquals("https", formats.getValue("140").text("protocol"))
        val parsed = Metadata.read(checkNotNull(NativeYouTube.playable(raw)), page, ffmpeg = true)
        assertEquals("Música {una, \"dos\"} [ensayo]", parsed.clip.title)
        assertEquals("https://www.youtube.com/channel/$channel", parsed.clip.channelUrl)
        assertEquals("20250419", parsed.clip.published)
        assertEquals(4058L, parsed.clip.views)
        assertEquals(135, parsed.clip.seconds)
        assertEquals("https://i.ytimg.com/vi/$id/photo.jpg", parsed.clip.cover)
        assertEquals(mux.text("url"), parsed.streams.single().url)
        assertEquals(56000L, parsed.formats.first { it.selector == "137+140" }.bytes)
        assertEquals(listOf("en", "es"), parsed.tracks.map { it.language })
        assertEquals(listOf(0L, 85000L), parsed.chapters.map { it.startMs })
    }

    @Test fun unusableDescriptorsNeverBecomePlayableOrLeakIntoTheResult() {
        val rows = JSONArray()
            .put(JSONObject().put("itag", 18).put("signatureCipher", "not-a-public-source"))
            .put(stream(19, "video/mp4").put("cipher", "not-a-public-source"))
            .put(stream(20, "video/mp4").put("url", "http://r1.googlevideo.com/media/video"))
            .put(stream(21, "video/mp4").put("url", "https://googlevideo.com.impostor.example/file"))
            .put(stream(22, "video/mp4").put("url", "https://r1.googlevideo.com/file?cookie=private"))
            .put(stream(23, "text/html")).put(stream(24, "video/mp4").put("drmFamilies", JSONArray().put("test")))
        val metadata = NativeYouTube.inspect(page, document(publicPlayer()
            .put("streamingData", JSONObject().put("formats", rows)).put("trackingParams", "tracking-field")))!!
        assertEquals(0, metadata.getJSONArray("formats").length())
        assertNull(NativeYouTube.playable(metadata))
        assertEquals(id, metadata.text("id"))
        assertFalse(metadata.toString().contains("not-a-public-source"))
        assertFalse(metadata.toString().contains("tracking-field"))
    }

    @Test fun drmOnlyAndMixedOffersAreDifferent() {
        val protected = stream(137, "video/mp4").put("licenseInfos", JSONArray().put(JSONObject()))
        val rows = JSONArray().put(protected)
        val player = publicPlayer().put("streamingData", JSONObject().put("adaptiveFormats", rows))
        val denied = NativeYouTube.inspect(page, document(player))!!
        assertTrue(denied.optBoolean("has_drm"))
        assertThrows(ProtectedMedia::class.java) { NativeYouTube.playable(denied) }
        rows.put(stream(251, "audio/webm; codecs=\"opus\"").put("isDrc", true))
        val mixed = NativeYouTube.inspect(page, document(player))!!
        assertEquals("251", NativeYouTube.playable(mixed)?.getJSONArray("formats")?.getJSONObject(0)?.text("format_id"))
        assertEquals(1, mixed.getJSONArray("formats").length())
    }

    @Test fun aCurrentLiveStreamNeedsTheDirectHlsManifest() {
        val streams = JSONObject().put("formats", JSONArray().put(stream(18, "video/mp4")))
        val player = publicPlayer().put("streamingData", streams)
        player.getJSONObject("videoDetails").put("isLive", true)
        assertNull(NativeYouTube.playable(NativeYouTube.inspect(page, document(player))))
        val manifest = "https://manifest.googlevideo.com/api/manifest/hls_playlist/public.m3u8"
        streams.put("hlsManifestUrl", manifest)
        val raw = NativeYouTube.inspect(page, document(player))!!
        assertTrue(raw.optBoolean("is_live"))
        val row = raw.getJSONArray("formats").getJSONObject(0)
        assertEquals("m3u8_native", row.text("protocol"))
        assertEquals(manifest, row.text("url"))
        assertFalse(raw.has("chapters"))
    }

    @Test fun captionsChaptersAndRelatedCardsAreAvailableWithoutAStream() {
        val captions = JSONArray()
        fun caption(code: String, url: String, kind: String = "") = JSONObject().put("languageCode", code)
            .put("baseUrl", url).put("name", title("Texto $code")).put("kind", kind)
        val base = "https://www.youtube.com/api/timedtext?v=$id"
        captions.put(caption("fr", "$base&lang=fr&fmt=vtt"))
        captions.put(caption("es", "$base&lang=es", "asr"))
        captions.put(caption("en", "https://example.org/api/timedtext?v=$id"))
        captions.put(caption("de", "https://www.youtube.com/api/timedtext?v=11111111111"))
        captions.put(caption("it", "$base&v=$id"))
        val player = publicPlayer().put("captions", path("playerCaptionsTracklistRenderer", "captionTracks",
            value = captions))
        fun segment(name: String, ms: Long) = JSONObject().put("chapterRenderer",
            JSONObject().put("title", title(name)).put("timeRangeStartMillis", ms))
        val chapterRows = JSONArray().put(segment("Siguiente", 1500)).put(segment("Introducción", 0))
            .put(segment("Repetido", 1500)).put(segment("Fin", 135000))
        val markers = JSONArray().put(path("value", "chapters", value = chapterRows))
        val extra = path("playerOverlays", "playerOverlayRenderer", "decoratedPlayerBarRenderer",
            "decoratedPlayerBarRenderer", "playerBar", "multiMarkersPlayerBarRenderer", "markersMap", value = markers)
        val old = JSONObject().put("compactVideoRenderer", JSONObject().put("videoId", "11111111111")
            .put("title", title("Anterior")).put("lengthText", title("1:02:03")))
        val card = JSONObject().put("contentId", "22222222222").put("contentType", "LOCKUP_CONTENT_TYPE_VIDEO")
            .put("metadata", path("lockupMetadataViewModel", "title", "content", value = "Nuevo"))
        val section = JSONArray().put(old).put(JSONObject().put("lockupViewModel", card)).put(old)
            .put(JSONObject().put("compactVideoRenderer", JSONObject().put("videoId", id).put("title", title("Actual"))))
        extra.put("contents", path("twoColumnWatchNextResults", "secondaryResults", "secondaryResults",
            "results", value = JSONArray().put(path("itemSectionRenderer", "contents", value = section))))
        val output = NativeYouTube.inspect(page, document(player, extra))!!
        assertNull(NativeYouTube.playable(output))
        val manual = output.getJSONObject("subtitles")
        assertFalse(manual.has("en"))
        assertFalse(manual.has("de"))
        assertFalse(manual.has("it"))
        assertEquals("vtt", manual.getJSONArray("fr").getJSONObject(0).text("ext"))
        val asr = output.getJSONObject("automatic_captions").getJSONArray("es").getJSONObject(0)
        assertEquals("xml", asr.text("ext"))
        assertEquals("$base&lang=es", asr.text("url"))
        val chapters = output.getJSONArray("chapters").items()
        assertEquals(listOf("Introducción", "Siguiente"), chapters.map { it.text("title") })
        assertEquals(1.5, chapters[1].getDouble("start_time"), 0.0001)
        val related = output.getJSONArray("related_videos").items()
        assertEquals(listOf("Anterior", "Nuevo"), related.map { it.text("title") })
        assertEquals(3723, related.first().optInt("duration"))
        assertEquals("https://www.youtube.com/watch?v=22222222222", related.last().text("url"))
    }

    @Test fun publicMusicCardsCannotCreateAStreamOrSubstituteAnotherVideo() = runBlocking {
        val music = "https://music.youtube.com/watch?v=$id"
        val html = """<head><meta property="og:type" content="video.other">
            <meta property="og:url" content="$music">
            <meta property="og:title" content="Audio &amp; vídeo">
            <meta property="og:description" content="Una muestra">
            <meta property="og:image" content="https://i.ytimg.com/vi/$id/cover.jpg">
            <meta property="og:video" content="https://sample.googlevideo.com/fake"></head>"""
        val card = NativeYouTube.inspect(music, html)!!
        assertEquals("Audio & vídeo", card.text("title"))
        assertEquals("Una muestra", card.text("description"))
        assertTrue(card.text("thumbnail").endsWith("cover.jpg"))
        assertNull(NativeYouTube.playable(card))
        assertNull(NativeYouTube.inspect(page, html.replace(id, "11111111111")))
        assertNull(NativeYouTube.read(music, true) { _, _, _, _ -> html })
    }

    @Test fun supportsBothLiteralPlayerAssignmentsAndTheJsonConfiguration() {
        val body = publicPlayer().toString()
        val short = "https://youtube.com/shorts/$id"
        val music = "https://music.youtube.com/watch?v=$id"
        val direct = NativeYouTube.inspect(short, "<script>window.ytInitialPlayerResponse = $body;</script>")
        assertEquals("https://www.youtube.com/shorts/$id", direct?.text("webpage_url"))
        val config = path("args", "player_response", value = body)
        val info = NativeYouTube.inspect(music, "<script>ytplayer.config = $config;</script>")
        assertEquals(music, info?.text("webpage_url"))
        assertNull(NativeYouTube.inspect(page, "<script>var ytInitialPlayerResponse = {broken;</script>"))
        assertNull(NativeYouTube.inspect(page, "<script>var ytInitialPlayerResponse = arbitraryCode();</script>"))
        assertNull(NativeYouTube.inspect(page, "X".repeat(4_000_001)))
    }
}
