package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Independent synthetic HTML. The only CDN names here are constants inside test strings. */
class NativeSocialTest {
    private val ig = "https://www.instagram.com/p/Item_1/"
    private val fb = "https://www.facebook.com/Example/videos/56789/"
    private val tt = "https://www.tiktok.com/@sample/video/56789"
    private val x = "https://x.com/Example/status/56789"
    private val bluesky = "https://bsky.app/profile/example.invalid/post/abc987"
    private val pin = "https://www.pinterest.com/pin/56789/"
    private val vk = "https://vk.com/video-123_456"
    private val ok = "https://ok.ru/videoembed/56789"
    private val kwai = "https://www.kwai.com/@sample/video/56789"
    private val snack = "https://www.snackvideo.com/%40sample/video/56789"

    private fun script(body: String) = """<script type="application/json">$body</script>"""
    private fun doc(url: String, body: String) =
        """<html><head><title>Ejemplo local</title><meta property="og:url" content="$url"></head><body>$body</body></html>"""
    private fun parse(url: String, body: String) = NativeSocial.parse(url, doc(url, body))
    private fun formats(data: JSONObject?) = checkNotNull(data).optJSONArray("formats").items()
    private fun restricted(run: () -> Unit) {
        try { run(); fail("The public parser did not stop") } catch (_: ProtectedMedia) { }
    }

    @Test fun onlyExactPermalinksBelongToTheSocialParser() {
        val links = listOf(ig, fb, tt, x, bluesky, pin, vk, ok, kwai, snack,
            "https://www.instagram.com/reel/AbC_123/", "https://instagram.com/brand/p/AbC-123/",
            "https://m.facebook.com/watch/?v=56789", "https://www.facebook.com/reel/56789/",
            "https://twitter.com/Example/status/56789", "https://vkvideo.ru/clip-123_456",
            "https://vk.com/video_ext.php?oid=-123&id=456", "https://www.pinterest.es/pin/obra--56789/")
        for (url in links) assertTrue(url, NativeSocial.supports(url))
        for (url in listOf("https://instagram.com/", "https://www.tiktok.com/@sample", "https://x.com/home",
            "https://www.facebook.com/Example", "https://example.invalid/reel/56789/",
            "https://x.com.other.invalid/Example/status/56789", "https://www.instagram.com:444/p/Item_1/",
            "http://facebook.com/watch?v=56789", "https://www.threads.net/@example/post/Item_1",
            "$tt?token=hidden", "$pin?password=test", "$vk?access_key=demo", "$x#access_token=demo")) {
            assertFalse(url, NativeSocial.supports(url))
        }
    }

    @Test fun redirectsStayOnTheSamePostAndSignInStopsResolution() {
        val post = checkNotNull(socialPost(vk))
        assertTrue(post.acceptRedirect("https://vkvideo.ru/video-123_456"))
        assertFalse(post.acceptRedirect("https://vkvideo.ru/video-123_444"))
        assertFalse(post.acceptRedirect("https://other.invalid/video-123_456"))
        restricted { post.acceptRedirect("https://vk.com/login?next=page") }
        val b = checkNotNull(socialPost(bluesky))
        assertFalse(b.acceptRedirect(bluesky.replace("example.invalid", "others.invalid")))
    }

    @Test fun instagramKeepsTheOriginalCarouselPositionsForMetadataAndSelection() {
        val body = script("""{"require":[{"data":{"xig_polaris_media":{"if_not_gated_logged_out":{
            "code":"Item_1","caption":{"text":"Paisaje"},"user":{"username":"museo"},
            "carousel_media":[
             {"media_type":2,"video_duration":8.4,"original_width":1280,"original_height":720,
              "video_versions":[{"type":101,"url":"https://v.cdninstagram.com/first.mp4?oe=one"}]},
             {"media_type":1,"display_url":"https://i.cdninstagram.com/still.jpg"},
             {"media_type":2,"video_versions":[{"type":101,"url":"https://v.fbcdn.net/last.mp4"}]}
            ]}}}}]}""")
        val data = checkNotNull(parse(ig, body))
        val result = Metadata.post(data, ig, false)
        assertEquals(3, data.getInt("playlist_count"))
        assertEquals(listOf(1, 3), result.parts.map { it.clip.itemIndex })
        assertEquals("museo", result.clip.author)
        assertTrue(result.clip.title.startsWith("Paisaje"))
        assertEquals(8, result.clip.seconds)
        val last = Metadata.post(data, ig, false, requested = 3)
        assertTrue(last.formats.all { it.playlistIndex == 3 })
        assertTrue(last.streams.any { "last.mp4" in it.url })
        val first = data.getJSONArray("entries").getJSONObject(0)
        assertEquals(720, formats(first).single().getInt("height"))
        val renewed = checkNotNull(parse(ig, body.replace("oe=one", "oe=next")))
        val next = renewed.getJSONArray("entries").getJSONObject(0)
        assertEquals(formats(first).single().getString("format_id"), formats(next).single().getString("format_id"))
        assertNotEquals(formats(first).single().getString("url"), formats(next).single().getString("url"))
    }

    @Test fun instagramGraphIgnoresRecommendationsAndCredentialUrls() {
        val body = script("""{"suggestions":[{"shortcode":"Item_1","video_url":"https://v.fbcdn.net/wrong.mp4"}],
            "post":{"shortcode":"Item_1","edge_sidecar_to_children":{"edges":[
              {"node":{"is_video":true,"video_url":"https://v.fbcdn.net/a.mp4?access_token=private"}},
              {"node":{"is_video":true,"video_url":"https://v.fbcdn.net/b.mp4"}}
            ]}}}""")
        val part = checkNotNull(parse(ig, body)).getJSONArray("entries").getJSONObject(0)
        assertEquals(2, part.getInt("playlist_index"))
        assertEquals("https://v.fbcdn.net/b.mp4", formats(part).single().getString("url"))
        assertNull(parse(ig, body.replace("Item_1", "Other_2")))
    }

    @Test fun facebookUsesTheMatchingPlayersPublicUrlsWithoutInventingHeights() {
        val body = script("""{"story":{"attachments":[
            {"media":{"id":"45678","playable_url":"https://v.fbcdn.net/other.mp4"}},
            {"media":{"id":"56789","playable_duration_in_ms":24100,"height":1080,
            "videoDeliveryLegacyFields":{"browser_native_hd_url":"https://v.fbcdn.net/high.mp4",
            "browser_native_sd_url":"https://v.fbcdn.net/low.mp4"}}}]}}""")
        val data = checkNotNull(parse(fb, body))
        val rows = formats(data)
        assertEquals(2, rows.size)
        assertEquals(24, data.getInt("duration"))
        assertTrue(rows.first().getString("format_id").endsWith("-hd"))
        assertFalse(rows.any { it.has("height") || it.has("http_headers") || "other.mp4" in it.getString("url") })
        assertEquals("https://v.fbcdn.net/high.mp4", Metadata.post(data, fb, false).streams.first().url)
    }

    @Test fun tiktokDeduplicatesMirrorsAndPreservesTheDeclaredCodec() {
        val body = script("""{"__DEFAULT_SCOPE__":{"webapp.video-detail":{"statusCode":0,"itemInfo":{"itemStruct":{
            "id":"56789","desc":"Exposición pública","author":{"uniqueId":"sample"},"video":{"duration":12,
            "playAddr":"https://v16.tiktok.com/media/noext",
            "downloadAddr":"https://other.invalid/redirect.mp4","bitrateInfo":[
              {"QualityType":7,"Bitrate":111000,"CodecType":"h264","PlayAddr":{
              "Height":640,"Width":360,"DataSize":12345,"UrlList":["https://v16.tiktok.com/media/noext",
              "https://v17.tiktok.com/media/second"]}},
              {"Bitrate":300000,"PlayAddr":{"Height":720,"UrlList":["https://v16.tiktokcdn.com/movie.mp4"]}}
             ]}}}}}}""")
        val data = checkNotNull(parse(tt, body))
        val items = formats(data)
        assertEquals("sample", data.getString("uploader"))
        assertEquals(2, items.size)
        assertEquals(111, items.first().getInt("tbr"))
        assertEquals("h264", items.first().getString("vcodec"))
        assertEquals(12345L, items.first().getLong("filesize"))
        assertTrue(items.all { it.getString("protocol") == "https" })
        assertFalse(items.any { "v17" in it.getString("url") })
        restricted { parse(tt, body.replace("\"id\":", "\"privateItem\":true,\"id\":")) }
    }

    @Test fun xSelectsOnlyTheTweetAndIgnoresPreviewImagesAndOtherHosts() {
        val body = script("""{"tweet":{"rest_id":"56789","legacy":{"full_text":"Exposición",
            "extended_entities":{"media":[{"type":"photo"},{"type":"video","video_info":{
            "duration_millis":23000,"variants":[
            {"content_type":"video/mp4","url":"https://video.twimg.com/vid/1280x720/a.mp4","bitrate":1111000},
            {"content_type":"application/x-mpegURL","url":"https://video.twimg.com/vid/list.m3u8"},
            {"content_type":"video/mp4","url":"https://pbs.twimg.com/not-video.mp4"},
            {"content_type":"image/png","url":"https://video.twimg.com/img.png"}]}}]}}}}""")
        val data = checkNotNull(parse(x, body)).getJSONArray("entries").getJSONObject(0)
        assertEquals(2, data.getInt("playlist_index"))
        assertEquals(23, data.getInt("duration"))
        val variants = formats(data)
        assertEquals(2, variants.size)
        assertEquals(720, variants.first().getInt("height"))
        assertEquals("m3u8_native", variants.last().getString("protocol"))
        assertNull(parse(x, body.replace("56789", "77777")))
        assertNull(parse(x, "<script>fetch('/unavailable')</script>"))
    }

    @Test fun pinterestUsesSelectedPinAndKeepsStoryOrder() {
        val sources = """{"video_list":{
            "V_720P":{"url":"https://v1.pinimg.com/movie.mp4","duration":57000,"height":720},
            "V_HLSV4":{"url":"https://v1.pinimg.com/list.m3u8"}}}"""
        fun state(details: String) = script("""{"initialReduxState":{"pins":{
            "12345":{"id":"12345","videos":{"video_list":{"V_720P":{"url":"https://v1.pinimg.com/other.mp4"}}}},
            "56789":{"id":"56789","title":"Dibujo","privacy":"public",$details}
        }}}}""")
        val simple = state(""""videos":$sources""")
        val pinData = checkNotNull(parse(pin, simple))
        assertEquals(57, pinData.getInt("duration"))
        val items = formats(pinData)
        assertEquals(2, items.size)
        assertTrue(items.none { "other.mp4" in it.getString("url") })
        assertTrue(items.any { "m3u8_native" == it.getString("protocol") })
        val story = state(""""story_pin_data":{"pages":[{"blocks":[{}]},{"blocks":[{"video":$sources}]}]}""")
        val part = checkNotNull(parse(pin, story)).getJSONArray("entries").getJSONObject(0)
        assertEquals(2, part.getInt("playlist_index"))
        restricted { parse(pin, simple.replace("\"public\"", "\"private\"")) }
    }

    @Test fun blueskyAcceptsCanonicalVideoObjectAndValidOpenGraphOnly() {
        val body = """<script type="application/ld+json">{"@type":"WebPage","mainEntity":{
            "author":{"name":"Laboratorio"},"video":{"@type":"VideoObject","duration":"PT1M4S",
            "contentUrl":"https://video.bsky.app/watch/post/playlist.m3u8",
            "thumbnailUrl":["https://cdn.bsky.app/media/still.jpg"]}}}</script>"""
        val data = checkNotNull(parse(bluesky, body))
        assertEquals("Laboratorio", data.getString("uploader"))
        assertEquals(64, data.getInt("duration"))
        assertEquals("m3u8_native", formats(data).single().getString("protocol"))
        assertNull(NativeSocial.parse(bluesky, body))
        assertNull(NativeSocial.parse(bluesky, doc(bluesky.replace("abc987", "wrong_id"), body)))
        val og = """<meta property="og:video:secure_url" content="https://video.bsky.app/clip.mp4">"""
        assertEquals("https", formats(parse(bluesky, og)).single().getString("protocol"))
        for (host in listOf("cdn.bsky.app", "video.bsky.app.evil.invalid", "127.0.0.1", "example.invalid"))
            assertNull(parse(bluesky, og.replace("video.bsky.app", host)))
        for (file in listOf("login/clip.mp4", "item.mpd", "photo.jpg", "malware.apk", "a.mp4?token=test"))
            assertNull(parse(bluesky, og.replace("clip.mp4", file)))
    }

    @Test fun kwaiAndSnackReadASinglePublicLiteralWithoutRunningScript() {
        fun nuxt(record: String) = """<script>window.__NUXT__=(function(){return {$record}})()</script>"""
        val row = """photoId:"56789",contentUrl:"https:\u002F\u002Fv.kwai.net\u002Fmovie.mp4""""
        for (url in listOf(kwai, snack)) {
            val item = formats(parse(url, nuxt(row))).single()
            assertEquals("https://v.kwai.net/movie.mp4", item.getString("url"))
            assertNull(parse(url, nuxt("$row+suffix")))
            assertNull(parse(url, nuxt(row.replace("56789", "77777"))))
            assertNull(parse(url, nuxt(row + "," + row.replace("movie", "another"))))
            restricted { parse(url, nuxt("$row,noDownload:true")) }
        }
        val data = script("""{"main":{"photoId":56789,"duration":22000,
            "mainMvUrls":[{"url":"https://v.kwai.net/clip.mp4"}]}}""")
        assertEquals(22, checkNotNull(parse(kwai, data)).getInt("duration"))
    }

    @Test fun okReadsEmbeddedMetadataButStopsOnDownloadDisabled() {
        val metadata = JSONObject("""{"movie":{"id":"56789","title":"La montaña","duration":"133"},
          "videos":[{"name":"hd","url":"https://v.mycdn.me/movie.mp4"}],
          "hlsManifestUrl":"https://v.mycdn.me/video.m3u8"}""")
        fun player(value: Any): String {
            val options = JSONObject().put("flashvars", JSONObject().put("metadata", value))
            val escaped = options.toString().replace("\"", "&quot;")
            return """<div data-movie-id="56789" data-options="$escaped"></div>"""
        }
        for (payload in listOf(metadata, metadata.toString())) {
            val data = checkNotNull(parse(ok, player(payload)))
            assertEquals(133, data.getInt("duration"))
            assertEquals(2, formats(data).size)
        }
        restricted { parse(ok, player(metadata.put("noDownload", true))) }
    }

    @Test fun vkRequiresTheDeclaredOwnerAndMediaId() {
        val body = """<script>var playerParams={"params":[{"oid":-123,"vid":456,
           "url360":"https://v.vkuser.net/movie.mp4","hls":"https://v.vkuser.net/index.m3u8"}]};</script>"""
        val items = formats(parse(vk, body))
        assertEquals(2, items.size)
        assertEquals(360, items.first().getInt("height"))
        assertNull(parse(vk, body.replace("-123", "-222")))
        assertNull(parse(vk, body.replace("456", "333")))
        restricted { parse(vk, body.replace("\"vid\":", "\"drm\":true,\"vid\":")) }
    }

    @Test fun accessRequirementsOverrideOtherwiseUsableMetadata() {
        val og = """<meta property="og:video" content="https://v.cdninstagram.com/movie.mp4">"""
        for (blocked in listOf(
            """<video controlslist="noRemotePlayback NoDownload"></video>""",
            """<input type="password">""",
            """<form action="/captcha"></form>""",
            """<meta itemprop="isAccessibleForFree" content="false">""",
            """<script type="application/ld+json">{"@type":"VideoObject","isAccessibleForFree":false}</script>""",
            script("""{"code":"Item_1","video_versions":[],"owner":{"is_private":true}}"""),
            script("""{"code":"Item_1","video_versions":[{"url":"https://v.cdninstagram.com/a.mp4","drm":{"kind":"protected"}}]}""")
        )) restricted { parse(ig, og + blocked) }
        val fbData = script("""{"id":"56789","videoDeliveryLegacyFields":{"allow_download":false,
            "browser_native_sd_url":"https://v.fbcdn.net/clip.mp4"}}""")
        restricted { parse(fb, fbData) }
    }

    @Test fun previewNeverOverridesAnExplicitPrivateRecordWithoutMedia() {
        val og = """<meta property="og:video" content="https://v.fbcdn.net/movie.mp4">"""
        val blocked = script("""{"post":{"code":"Item_1","owner":{"is_private":true}}}""")
        restricted { parse(ig, og + blocked) }
        // A different post and a related recommendation must not decide access to this post.
        val unrelated = blocked.replace("Item_1", "Other_2")
        assertEquals(1, formats(parse(ig, unrelated + og)).size)
        assertEquals(1, formats(parse(ig, blocked.replace("post", "suggestions") + og)).size)
        val quote = script("""{"itemStruct":{"id":"56789","author":{"privateAccount":true}}}""")
        restricted { parse(tt, quote + og.replace("fbcdn.net", "tiktokcdn.com")) }
        val public = script("""{"itemStruct":{"id":"56789","video":{"playAddr":"https://www.tiktok.com/watch"}}}""")
        assertNull(parse(tt, public))
        assertFalse(NativeSocial.supports("$vk?%61ccess_key=test"))
    }

    @Test fun malformedAndOversizedDocumentsDoNotExecuteOrLoadExternalData() {
        assertNull(parse(ig, script("""{"code":"Item_1","video_versions":[""")))
        assertNull(parse(ig, """<script src="https://example.invalid/other.js"></script>"""))
        assertNull(parse(ig, script("[".repeat(65) + "Item_1" + "]".repeat(65))))
        assertNull(socialJson("[".repeat(65) + "]".repeat(65)))
        assertNull(NativeSocial.parse(ig, "<" + " ".repeat(4_000_000)))
    }
}
