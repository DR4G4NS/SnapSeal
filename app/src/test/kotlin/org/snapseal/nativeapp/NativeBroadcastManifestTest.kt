package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeBroadcastManifestTest {
    private val vod = "https://www.twitch.tv/videos/123456"
    private val clip = "https://clips.twitch.tv/FlowerTest"
    private val vimeo = "https://vimeo.com/89120"
    private val reddit = "https://www.reddit.com/comments/abcd123/"
    private val location = "https://media.twitchcdn.net/vod/123456/"
    private val master = "${location}film.m3u8"
    private val mpd = "https://vod.vimeocdn.com/movie/combined.mpd"

    private fun doc(url: String, body: String) =
        """<html><head><link rel="canonical" href="$url">
           <meta property="og:title" content="Example"><meta property="og:type" content="video.other">
           </head><body>$body</body></html>"""
    private fun inspect(url: String, body: String) = checkNotNull(NativeBroadcast.inspect(url, doc(url, body)))
    private fun rows(url: String, body: String): List<JSONObject> =
        checkNotNull(NativeBroadcast.verified(url, inspect(url, body))).getJSONArray("formats").items()
    private fun recording(link: String = master) = """<main data-video-id="123456" data-downloadable="true">
        <a download href="$link">Download</a></main>"""

    @Test fun aPastBroadcastRequiresBothTheExplicitActionAndMatchingRecording() {
        val row = rows(vod, recording()).single()
        assertEquals("m3u8_native", row.text("protocol"))
        assertEquals("mp4", row.text("ext"))
        assertEquals(master, row.text("url"))
        for (unusable in listOf(recording().replace("data-downloadable", "data-playable"),
            recording().replace("a download", "a"), recording().replace("a download href", "video src"),
            recording().replace("<main ", "<main data-live=true "), recording(master.replace("123456", "99999")),
            recording(master.replace("media.", "clips.")), recording("$master?signature=unavailable")))
            assertTrue(unusable, rows(vod, unusable).isEmpty())
    }

    @Test fun officialVodSchemaCanOnlyConfirmItsOwnExplicitFile() {
        val schema = """<script type="application/ld+json">
            {"@type":"VideoObject","url":"$vod","name":"Test","allowDownload":true,
             "potentialAction":{"@type":"DownloadAction","object":"$vod",
             "target":"${location}movie.mp4"}}</script>"""
        assertEquals("https", rows(vod, schema).single().text("protocol"))
        assertTrue(rows(vod, schema.replace("DownloadAction", "WatchAction")).isEmpty())
        assertTrue(rows(vod, schema.replace("allowDownload", "allowWatch")).isEmpty())
        assertTrue(rows(vod, schema.replace("movie.mp4", "preview.m3u8")).isEmpty())
    }

    @Test fun declarativeTracksMustMatchTheMimeOriginAndEntry() {
        val root = """<main data-video-id="89120" data-download-enabled="true">
            <video><source type="application/dash+xml" src="$mpd"></video></main>"""
        val video = rows(vimeo, root).single()
        assertEquals("dash", video.text("protocol"))
        assertTrue(rows(vimeo, root.replace("application/dash+xml", "video/mp4")).isEmpty())
        assertTrue(rows(vimeo, root.replace("vod.vimeocdn.com", "vimeocdn.com.invalid")).isEmpty())
        assertTrue(rows(vimeo, root.replace("data-download-enabled", "data-play-enabled")).isEmpty())
        assertThrows(ProtectedMedia::class.java) {
            rows(vimeo, root.replace("<video>", "<video controlslist=nodownload>"))
        }
        val post = """<article data-post-id="abcd123"><a href="https://v.redd.it/public/file.m3u8"
            download type="application/vnd.apple.mpegurl">Save</a></article>"""
        assertEquals("m3u8_native", rows(reddit, post).single().text("protocol"))
        assertTrue(rows(reddit, post.replace("download type", "type")).isEmpty())
        val short = """<main data-clip-id="FlowerTest"><a href="https://clips.twitchcdn.net/test/entry.m3u8"
            download type="application/x-mpegurl">Save</a></main>"""
        assertEquals("m3u8_native", rows(clip, short).single().text("protocol"))
    }

    @Test fun changingTheTransportIdOrFileAfterValidationCannotReuseTheOffer() {
        for ((field, value) in listOf("format_id" to "unknown", "url" to master.replace("film", "other"),
            "protocol" to "https", "ext" to "m3u8")) {
            val record = inspect(vod, recording())
            record.getJSONArray("formats").getJSONObject(0).put(field, value)
            assertNull(field, NativeBroadcast.verified(vod, record))
        }
    }

    @Test fun hlsAndDashActionsEnterTheKotlinPipelineWithoutAnExternalProcess() = runBlocking {
        for ((url, format, body) in listOf(Triple(vod, "m3u8_native", recording()),
            Triple(vimeo, "dash", """<main data-video-id="89120"><a download href="$mpd"></a></main>"""))) {
            var calls = 0
            val source = NativeManifests { manifest ->
                calls++
                assertEquals(format, manifest.protocol)
                assertEquals(if (format == "dash") mpd else master, manifest.url)
                listOf(360, 720).map { height ->
                    JSONObject().put("protocol", format).put("ext", "mp4").put("height", height)
                        .put("url", manifest.url).put("format_id", "sample-$height")
                        .put("vcodec", "avc1").put("acodec", "mp4a")
                }
            }
            val parsed = NativeResolver(true, false, manifests = source).broadcast(url, 0, inspect(url, body))
            val offer = checkNotNull(parsed)
            assertEquals(1, calls)
            assertEquals("native-broadcast", offer.clip.pageSource)
            val choices = offer.formats.filterNot { it.audio }
            assertEquals(2, choices.size)
            for (choice in choices) {
                val plan = checkNotNull(offer.nativePlan(choice, true))
                assertEquals(format, plan.primary.source.protocol)
            }
        }
    }
}
