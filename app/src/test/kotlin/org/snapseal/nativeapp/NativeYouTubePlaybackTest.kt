package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeYouTubePlaybackTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val page = NativeYouTubeDocumentSamples.WATCH
    private val dash = "https://manifest.googlevideo.com/api/manifest/dash/example"
    private val hls = "https://manifest.googlevideo.com/example/master.m3u8"
    private val direct = "https://static.googlevideo.com/media/example.mp4?x=1%20a&y=2"

    private fun info(streams: JSONObject, live: Boolean = false): String {
        val video = JSONObject().put("videoId", id).put("title", "Video")
            .put("lengthSeconds", 120).put("isLive", live)
        val payload = JSONObject().put("videoDetails", video).put("streamingData", streams)
            .put("playabilityStatus", JSONObject().put("status", "OK"))
        val next = """{"compactVideoRenderer":{"videoId":"22222222222","title":{"simpleText":"Related"}}}"""
        return """<script>var ytInitialPlayerResponse = $payload;</script>
            <script>var ytInitialData = {"contents":{"twoColumnWatchNextResults":{"secondaryResults":{"secondaryResults":{"results":[$next]}}}}};</script>"""
    }

    private suspend fun resolve(html: String): JSONObject? {
        var calls = 0
        val result = NativeYouTube.read(page, true, NativeYouTube.Purpose.PLAYBACK) { target, _, headers, allow ->
            calls++
            assertEquals(page, target)
            assertTrue(allow(page))
            assertFalse(allow("https://accounts.google.com/"))
            assertEquals(setOf("Accept", "YouTube-Restrict"), headers.keys)
            assertEquals("Strict", headers["YouTube-Restrict"])
            html
        }
        assertEquals(1, calls)
        return result
    }

    @Test fun descriptorsWithoutUrlsAreInformationalOnly() = runBlocking {
        val rows = JSONArray()
        repeat(40) { rows.put(JSONObject().put("itag", 100 + it).put("height", 480).put("mimeType", "video/mp4")) }
        val streams = JSONObject().put("adaptiveFormats", rows)
            .put("serverAbrStreamingUrl", "https://service.googlevideo.com/transport")
        val html = info(streams)
        assertNull(resolve(html))
        val details = NativeYouTube.inspect(page, html)!!
        assertEquals("Video", details.text("title"))
        assertEquals(1, details.getJSONArray("related_videos").length())
        assertEquals(0, details.getJSONArray("formats").length())
        assertFalse(details.optBoolean("has_drm"))
    }

    @Test fun directMediaKeepsCompleteMetadataAndIgnoresOptionalDash() = runBlocking {
        val format = JSONObject().put("itag", 18).put("url", direct)
            .put("mimeType", """video/mp4; codecs="avc1.42001E, mp4a.40.2"""")
        val streams = JSONObject().put("formats", JSONArray().put(format)).put("dashManifestUrl", dash)
        val html = info(streams)
        val result = resolve(html)!!
        val row = result.optJSONArray("formats").items().single()
        assertEquals(direct, row.text("url"))
        assertEquals("18", row.text("format_id"))
        assertEquals("Related", result.getJSONArray("related_videos").items().single().text("title"))
        val details = checkNotNull(NativeYouTube.inspect(page, html))
        assertEquals(details.text("title"), result.text("title"))
        assertEquals(details.optLong("duration"), result.optLong("duration"))
        assertEquals(details.getJSONArray("formats").toString(), result.getJSONArray("formats").toString())
    }

    @Test fun onlyAnExplicitVodDashManifestIsOfferedForStaticValidation() = runBlocking {
        for (url in listOf(dash, "https://www.youtube.com/api/manifest/dash/example",
                "https://manifest.googlevideo.com/public/main.mpd")) {
            val streams = JSONObject().put("dashManifestUrl", url)
            val row = resolve(info(streams))!!.optJSONArray("formats").items().single()
            assertEquals("dash", row.text("protocol"))
            assertEquals(url, row.text("url"))
            assertNull(resolve(info(streams, live = true)))
            streams.put("hlsManifestUrl", hls)
            assertEquals(hls, resolve(info(streams))!!.optJSONArray("formats").items().single().text("url"))
        }
    }

    @Test fun metadataAndProtectionCannotBeTurnedIntoADashMediaUrl() = runBlocking {
        for (url in listOf("https://example.org/media.mpd", "https://manifest.googlevideo.com/transport",
                "http://manifest.googlevideo.com/public.mpd", "$dash?access_token=private", "$dash#other")) {
            assertNull(resolve(info(JSONObject().put("dashManifestUrl", url))))
        }
        val row = JSONObject().put("itag", 137).put("hasDrm", true).put("url", direct)
        val blocked = JSONObject().put("adaptiveFormats", JSONArray().put(row)).put("dashManifestUrl", dash)
        val failure = runCatching { resolve(info(blocked)) }.exceptionOrNull()
        assertTrue(failure is ProtectedMedia)
    }

    @Test fun openGraphRemainsAvailableToDetailsWithoutBecomingPlayable() = runBlocking {
        val html = """<head><meta property="og:type" content="video.other"><meta property="og:url" content="$page">
            <meta property="og:title" content="Open Graph"><meta property="og:video" content="$direct"></head>"""
        assertNull(resolve(html))
        assertEquals("Open Graph", NativeYouTube.inspect(page, html)?.text("title"))
    }
}
