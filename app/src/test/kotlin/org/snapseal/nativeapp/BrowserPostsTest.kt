package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserPostsTest {
    private fun parse(page: String, current: String, vararg links: String): BrowserSources {
        val posts = JSONArray(links.mapIndexed { i, url ->
            JSONObject().put("url", url).put("playing", i == 1).put("height", 720)
                .put("seconds", 13).put("title", "Never copy a private feed caption")
        })
        return parseBrowserSources(JSONObject().put("playerPage", current).put("posts", posts).toString(), page)
    }

    @Test fun theEnginesValidateEverySupportedRouteAgain() {
        val samples = listOf(
            "https://www.instagram.com/reel/A_bc123", "https://m.facebook.com/watch?v=123456",
            "https://www.facebook.com/Author/videos/123456", "https://www.tiktok.com/@author/video/123456",
            "https://www.threads.com/@author/post/abcdef", "https://www.threads.net/@author/post/abcdef",
            "https://bsky.app/profile/name.example/post/abc123", "https://www.dailymotion.com/video/xabc123",
            "https://vimeo.com/12345678", "https://www.twitch.tv/videos/6528877",
            "https://www.youtube.com/watch?v=aqz-KE-bpKQ", "https://m.youtube.com/shorts/aqz-KE-bpKQ"
        )
        for (sample in samples) {
            val result = parse(sample, sample, sample)
            assertFalse(sample, result.blocked)
            val item = result.media.single()
            assertTrue(sample, item.fromPost && item.embedded && !item.audio && item.xVideo == null)
            assertEquals(13, item.item.seconds)
            assertFalse(item.item.title.contains("private feed"))
            assertNotNull(item.item.url, embedTarget(item.item.url))
        }
    }

    @Test fun publicTwitchVideoSurvivesItsDesktopToMobileRedirectOnly() {
        val url = "https://m.twitch.tv/videos/6528877"
        val target = checkNotNull(playerPublication("$url?desktop-redirect=true"))
        assertEquals("https://www.twitch.tv/videos/6528877", target.url)
        for (suffix in listOf("false", "true&token=auth", "true&other=true", "true#secret"))
            assertNull(playerPublication("$url?desktop-redirect=$suffix"))
        assertNull(playerPublication("https://m.twitch.tv/login?desktop-redirect=true"))
    }

    @Test fun morePlayersGoThroughTheirOwnValidatedPermalink() {
        val videos = listOf(
            "https://www.kwai.com/@Sample/video/5253880552435825408",
            "https://www.snackvideo.com/%40Sample/video/5200118821521811369",
            "https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEni",
            "https://www.pinterest.com/pin/664281013778109217/",
            "https://www.pinterest.es/pin/example--664281013778109217/",
            "https://vk.com/video123456_322123", "https://vkvideo.ru/clip-123456_123456",
            "https://ok.ru/videoembed/9178551814752", "https://www.reddit.com/r/sample/comments/abcde1/video/",
            "https://archive.org/details/Example.ID", "https://framatube.org/videos/watch/9c9de5e8-0a1e-484a-b099-e80766180a6d",
            "https://www.vidio.com/watch/123567-film", "https://www.bola.com/indonesia/read/8254977/news",
            "https://www.metatube.com/en/videos/546765/Example/", "https://www.ted.com/talks/demo_talk",
            "https://www.icc-cricket.com/videos/demo_clip",
            "https://mthai.com/entertainment/282261.html", "https://video.mthai.com/video/123456",
            "https://www.4shared.com/video/demo-id/Example", "https://funnyordie.com/studio/digital/demo/",
            "https://v.youku.com/v_show/id_XNTg1Mzk2NzcxNg==.html",
            "https://www.iqiyi.com/v_23zebd84g9w.html", "https://play.tudou.com/v_show/id_XNTIwMzUwNTIyNA==.html"
        )
        val songs = listOf("https://artist.bandcamp.com/track/one", "https://www.mixcloud.com/name/episode/",
            "https://www.palcomp3.com.br/grupo/cancao/", "https://soundcloud.com/artist/demo",
            "https://music.youtube.com/watch?v=DbCvuSGfR3Y", "https://www.4shared.com/mp3/demo-id/Example")
        for (url in videos + songs) {
            val result = parse(url, url, url)
            assertFalse(url, result.blocked)
            val clip = result.media.single()
            assertTrue(url, clip.fromPost)
            assertEquals(url, url in songs, clip.audio)
            assertEquals(url, result.publication, clip.item.url)
            assertEquals(url, playerPublication(url)?.key, playerPublication(clip.item.url)?.key)
        }
    }

    @Test fun fileViewersRequireAnExactIdAndNeverReturnPageThumbnails() {
        val page = "https://drive.google.com/file/d/0123456789abcDE/view"
        val fields = listOf("", "?usp=sharing", "?usp=drive_link", "?usp=share_link")
        for (suffix in fields) assertEquals(page, playerPublication(page + suffix)?.url)
        for (other in listOf("$page?authuser=0", "$page?resourcekey=file", "$page#fragment",
            "$page?usp=sharing&id=OtherFile123456", page.replace("0123456789abcDE", "123"),
            "https://drive.google.com/drive/my-drive", "https://docs.google.com/document/d/0123456789abcDE/edit",
            "https://www.hq.vevo.com/account", "https://blog.4shared.com/login/", "https://www.hq.vevo.com/vevo-101?key=private"))
            assertNull(other, playerPublication(other))
        assertTrue(parse(page, page.replace("0123456789abcDE", "OtherFile123456")).blocked)
        val data = JSONObject().put("playerPage", page).put("posts", JSONArray().put(JSONObject().put("url", page)))
            .put("pictures", JSONArray().put(JSONObject().put("url", "https://example.org/avatar.jpg")))
        val result = playerSources(page, data)
        assertTrue(result.pictures.isEmpty())
        assertEquals(page, result.media.single().item.url)
    }

    @Test fun untrustedPostsAndAmbiguousMusicRoutesCannotRedirectTheChooser() {
        for (url in listOf("https://www.bola.com/indonesia/read/123/a?redirect=https://example.net/",
            "https://www.reddit.com/messages/123456/", "https://www.pinterest.com/pin/12345?hash=secret",
            "https://www.kwai.com/@sample%2fprivate/video/123456", "https://www.snackvideo.com/%2540sample/video/123456",
            "https://www.metatube.com/en/videos/123456/redirect", "https://vk.com/video_ext.php?oid=123&id=234&hash=secret",
            "https://www.ted.com/talks/../../account", "https://www.mixcloud.com/widget/iframe/",
            "https://www.palcomp3.com.br/artistas/selecao/", "https://artist.bandcamp.com/album/one",
            "https://mthai.com/account/12345.html", "https://www.4shared.com/account/profile",
            "https://funnyordie.com/studio/login/user", "https://www.iqiyi.com/v_12.html",
            "https://v.youku.com/v_show/id_invalid==.html?key=private", "https://v.youku.com/v_show/id_test%3D.html",
            "https://play.tudou.com/login/123456", "https://music.youtube.com/playlist?list=public",
            "https://www.twitch.tv/username", "https://www.soundcloud.com/user/tracks",
            "https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEni?session=secret")) {
            assertNull(url, playerPublication(url))
        }
        val page = "https://artist.bandcamp.com/track/demo"
        assertTrue(parse(page, page, "https://other.bandcamp.com/track/demo").blocked)
        val clip = "https://www.pinterest.com/pin/1234567"
        assertTrue(parse(clip, clip, "https://www.pinterest.com/pin/2222222").blocked)
    }

    @Test fun theCurrentPostOwnsTheVideoEvenWithAnotherPlayingArticle() {
        val first = "https://www.instagram.com/p/Invite_01"
        val next = "https://www.instagram.com/p/Other_02"
        val page = "https://www.instagram.com/"
        val result = parse(page, first, first, next, first)
        assertEquals(first, result.renderedPage)
        assertEquals(first, result.media.single().item.url)
        assertFalse(result.media.single().playing)
        assertEquals(listOf(next, first), parse(page, "", first, next, first).media.map { it.item.url })
        assertTrue(parse(first, "", next).blocked)
    }

    @Test fun aStalePostMayOnlyReturnToAKnownFeedOnTheSameOrigin() {
        val host = "https://www.instagram.com/"
        val page = host + "p/Invite_01"
        val next = host + "reel/Next_02"
        fun feed(target: String): BrowserSources = parseBrowserSources(JSONObject()
            .put("feedPage", target).put("posts", JSONArray().put(JSONObject().put("url", next)))
            .toString(), page)
        val restored = feed(host)
        assertEquals(host, restored.renderedPage)
        assertEquals(next, restored.media.single().item.url)
        for (bad in listOf(host + "explore?query=private", host + "direct", host + "home#name",
            host + "/", host + "p/Other_02", "https://instagram.com/", "https://www.facebook.com/"))
            assertTrue(bad, feed(bad).blocked)
    }

    @Test fun noForeignSessionLinksPlayerUrlsOrPrivatePages() {
        val page = "https://www.instagram.com/"
        val link = page + "reel/sampleID"
        for (bad in listOf(link + "?sig=test", link + "#token", link + "?other=value",
            "https://example.org/track.mp4", page + "direct/inbox", page + "accounts/login",
            "https://test.instagram.com/reel/abcdef", "https://instagram.com.example.org/p/hello",
            "https://www.tiktok.com/@artist/video/123456", "https://www.instagram.com:9000/p/account",
            "https://name@www.instagram.com/p/video", "blob:https://www.instagram.com/abcdef")) {
            assertTrue(bad, parse(page, "", bad).blocked)
        }
        assertTrue(parse(page + "direct/inbox", link, link).media.isEmpty())
        assertTrue(parse(page, link.replace("www.", "m."), link).blocked)
        assertFalse(observedSite("https://vimeo.com.files.example.com/123"))
        assertFalse(observedSite("https://example.org/https://x.com/home"))
    }
}
