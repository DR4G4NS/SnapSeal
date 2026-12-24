package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Inert reconstructions of the link shapes observed in public_media.json. No network or files. */
class NativeSocialPublicTest {
    private val vk = "https://vk.com/video276849682_170681728"
    private val video = "https://vkvideo.ru/video276849682_170681728"
    private val x = "https://x.com/SpaceX/status/2077785645645209727"
    private val id = x.substringAfterLast('/')
    private val vkFilm = "https://v.vkuser.net/assets/flower.720.mp4"
    private val xFilm = "https://video.twimg.com/example/vid/1280x720/flower.mp4"
    private val image = "https://pbs.twimg.com/media/flower.jpg"
    private val hls = "https://video.twimg.com/example/playlist.m3u8"
    private val frame = """<iframe class="vv_inline_video" src="https://www.youtube.com/embed/Abcde_12345"></iframe>"""
    private fun html(url: String, body: String) =
        """<html><head><title>Public demo</title><link rel="canonical" href="$url"></head><body>$body</body></html>"""
    private fun parse(url: String, body: String, canonical: String = url) =
        NativeSocial.parse(url, html(canonical, body))
    private fun formats(data: JSONObject?) = checkNotNull(data).getJSONArray("formats").items()
    private fun denied(action: () -> Unit) {
        try { action(); fail("Expected an access restriction") } catch (_: ProtectedMedia) { }
    }

    @Test fun vkKeepsTheVideoIdentityAndRejectsTheSignInHostBeforeConnecting() {
        val original = checkNotNull(socialPost(vk))
        assertTrue(original.acceptRedirect(video))
        assertTrue(original.acceptRedirect("https://m.vk.com/video276849682_170681728?from=feed"))
        assertFalse(original.acceptRedirect("https://vkvideo.ru/video276849682_170681720"))
        assertFalse(original.acceptRedirect("https://vkvideo.ru/video999_170681728"))
        assertFalse(original.acceptRedirect("https://vkvideo.ru.invalid/video276849682_170681728"))
        denied { original.acceptRedirect("https://login.vk.ru/") }
        denied { original.acceptRedirect("https://login.vk.com/next") }
        denied { original.acceptRedirect("https://vkvideo.ru/consent") }
        assertFalse(NativeSocial.supports("https://vk.com/video_ext.php?oid=1&id=2&id=3"))
        assertFalse(NativeSocial.supports("https://vk.com/video_ext.php?oid=1&id=2&access_key=private"))
    }

    @Test fun visibleVkSourcesRequireTheExactPostAndUseOnlyItsCdn() {
        val tag = """<video data-owner-id="276849682" data-video-id="170681728">
            <source src="$vkFilm" type="video/mp4">
            <source src="https://v.vkuser.net/assets/list.m3u8" type="application/x-mpegURL">
            <source src="https://other.invalid/video.mp4">
            <source src="$vkFilm?access_key=private"></video>"""
        val rows = formats(parse(vk, tag, video))
        assertEquals(2, rows.size)
        assertEquals(720, rows.first().getInt("height"))
        assertEquals("m3u8_native", rows.last().getString("protocol"))
        assertNull(parse(vk, tag.replace("276849682", "000000000"), video))
        assertNull(parse(vk, tag, video.replace("276849682", "000000000")))
        assertNull(parse(vk, """<aside>$tag</aside>""", video))
        assertNull(parse(vk, tag + tag, video))
        assertNull(NativeSocial.parse(vk, tag))
        denied { parse(vk, tag.replace("<video ", "<video controlslist=\"nodownload\" ")) }
        denied { parse(vk, """<div data-login-required="true"></div>$tag""") }
    }

    @Test fun vkDelegatesOnlyAnUnambiguousPublicYoutubeFrameAndKeepsRestrictedMode() = runBlocking {
        val original = checkNotNull(socialPost(vk))
        var calls = 0
        val result = NativeSocial.resolve(original, html(video, frame), true) { url, restricted ->
            calls++
            assertTrue(restricted)
            assertEquals("https://www.youtube.com/watch?v=Abcde_12345", url)
            JSONObject().put("title", "Public demo").put("formats", JSONArray())
        }
        assertEquals(vk, result!!.getString("webpage_url"))
        for (raw in listOf(frame, html(video, frame + frame),
            html(video, frame.replace("vv_inline_video", "unrelated")),
            html(video, frame.replace("www.youtube.com", "other.invalid")),
            html(video, frame.replace("Abcde_12345", "Abcde_12345?token=private")),
            html(video, """<div class="related">$frame</div>"""))) {
            assertNull(NativeSocial.resolve(original, raw, false) { _, _ -> calls++; null })
        }
        try {
            NativeSocial.resolve(original, html(video, """<input type="password">$frame"""), true) { _, _ ->
                calls++; null
            }
            fail("Did not stop at sign-in")
        } catch (_: ProtectedMedia) { }
        assertEquals(1, calls)
    }

    @Test fun missingPublicXPostIsAnEmptyDocumentNotAReasonToQueryAnApi() = runBlocking {
        val shell = """<html><head><title>X</title></head><body><div id="react-root"></div>
            <script>window.styles={}</script><script>window.colors={}</script>
            <script>window.layout={}</script></body></html>"""
        val item = checkNotNull(socialPost(x))
        assertNull(NativeSocial.resolve(item, shell, false) { _, _ -> error("Unexpected network delegate") })
        assertNull(NativeSocial.parse(x, shell))
        assertNull(parse(x, """<video src="$image"></video>"""))
        assertNull(parse(x, """<video src="$xFilm"></video>""", x.replace(id, "99999999999")))
        val video = """<article data-tweet-id="$id"><video><source src="$xFilm" label="720p"></video></article>"""
        assertEquals(720, formats(parse(x, video)).single().getInt("height"))
        assertNull(parse(x, video.replace(id, "99999999999")))
    }

    @Test fun xVideoSuffixSelectsTheOriginalAttachmentWithoutRestoringAnotherItem() {
        val details = """{"rest_id":"$id","legacy":{"full_text":"Public sample","mediaDetails":[
            {"type":"photo","media_url_https":"$image"},
            {"type":"video","video_info":{"duration_millis":22000,"variants":[
                {"content_type":"video/mp4","url":"$xFilm","bitrate":1900000}]}}]}}"""
        val script = """<script>window.__INITIAL_STATE__ = {"post":$details};</script>"""
        val url = "$x/video/2"
        val data = checkNotNull(parse(url, script, x))
        val row = data.getJSONArray("entries").items().single()
        assertEquals(2, row.getInt("playlist_index"))
        assertEquals(22, row.getInt("duration"))
        assertEquals(xFilm, formats(row).single().getString("url"))
        assertEquals(2, Metadata.post(data, url, false).clip.itemIndex)
        val fallback = """<meta property="og:video" content="$xFilm">"""
        assertNull(parse("$x/video/1", script + fallback, x))
        assertNull(parse("$x/video/3", script + fallback, x))
        assertFalse(NativeSocial.supports("$x/video/0"))
        assertFalse(NativeSocial.supports("$x/video/5"))
        assertTrue(NativeSocial.supports("$x/photo/1"))
        assertNull(parse("$x/photo/2", script + fallback, x))
        assertFalse(NativeSocial.supports("$x/photo/5"))
        val selected = checkNotNull(socialPost(url))
        assertTrue(selected.acceptRedirect("https://twitter.com/i/web/status/$id"))
        assertFalse(selected.acceptRedirect("$x/video/1"))
    }

    @Test fun xCardsAndTwitterStreamRequireDirectPublicMediaOnTheVideoHost() {
        val card = """<script type="application/json">{"tweet":{"rest_id":"$id","card":{"legacy":{
            "binding_values":[
                {"key":"player_hls_url","value":{"string_value":"$hls"}},
                {"key":"player_stream_url","value":{"string_value":"$xFilm"}},
                {"key":"content_duration_seconds","value":{"string_value":"31"}}
            ]}}}}</script>"""
        val data = checkNotNull(parse(x, card))
        assertEquals(31, data.getInt("duration"))
        assertEquals(setOf("m3u8_native", "https"), formats(data).map { it.getString("protocol") }.toSet())
        assertNull(parse(x, card.replace(id, "33333333")))
        assertNull(parse(x, card.replace("video.twimg.com", "pbs.twimg.com")))
        val stream = """<meta name="twitter:player:stream" content="$xFilm">
              <meta name="twitter:player:stream:content_type" content="video/mp4">"""
        assertEquals(xFilm, formats(parse(x, stream)).single().getString("url"))
        assertNull(parse(x, stream.replace("video/mp4", "text/html")))
        assertNull(parse(x, stream.replace("video.twimg.com", "video.twimg.com.invalid")))
        assertNull(parse(x, stream.replace(xFilm, "$xFilm?access_token=test")))
    }

    @Test fun protectionInTheMatchedPostOrAccountOverridesAPublicPreview() {
        val preview = """<meta property="og:video" content="$xFilm">"""
        for (body in listOf(
            """"legacy":{"possibly_sensitive":true}""",
            """"legacy":{"withheld":true}""",
            """"__typename":"TweetUnavailable"""",
            """"core":{"user_results":{"result":{"legacy":{"protected":true}}}}""",
            """"card":{"legacy":{"allowDownload":false}}""",
            """"interstitial":{"required":true}"""
        )) {
            val state = """<script type="application/json">{"tweet":{"rest_id":"$id",$body}}</script>"""
            denied { parse(x, preview + state) }
            assertNotNull(parse(x, preview + state.replace(id, "000000")))
        }
    }
}
