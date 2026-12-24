package org.snapseal.nativeapp

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Local transport doubles pass every hop through the same guard as NativeWeb. */
class NativeSocialSharingTest {
    private val instagram = "https://www.instagram.com/reel/Post_123/"
    private val facebook = "https://m.facebook.com/watch/?v=56789"
    private val tiktok = "https://www.tiktok.com/@creator/video/56789"

    private fun page(url: String, version: String = "a"): String {
        val post = checkNotNull(socialPost(url))
        val body = when (post.site) {
            SocialSite.INSTAGRAM ->
                """{"shortcode":"${post.id}","video_url":"https://media.cdninstagram.com/$version.mp4"}"""
            SocialSite.FACEBOOK ->
                """{"id":"${post.id}","playable_url":"https://media.fbcdn.net/$version.mp4"}"""
            SocialSite.TIKTOK ->
                """{"itemStruct":{"id":"${post.id}","video":{"playAddr":"https://media.tiktokcdn.com/$version.mp4"}}}"""
            else -> error("Unexpected fixture")
        }
        return """<head><link rel="canonical" href="$url"><meta property="og:url" content="$url"></head>
            <body><script type="application/json">$body</script></body>"""
    }

    private suspend fun read(
        link: String, hops: List<String>, html: String = page(hops.last()), pictures: PostPictures? = null
    ): JSONObject? {
        var calls = 0
        val result = NativeSocial.read(link, false, pictures) { url, limit, headers, allow ->
            calls++
            assertEquals(link.substringBefore('#'), url)
            assertEquals(setOf("Accept", "Accept-Language"), headers.keys)
            assertEquals(4_000_000, limit)
            assertTrue(allow(url))
            for (hop in hops) assertTrue(allow(hop))
            html
        }
        assertEquals(1, calls)
        return result
    }

    @Test fun instagramShareTokensCannotBeMistakenForTheAuthorOrTheShortcode() = runBlocking {
        for (share in listOf(
            "https://www.instagram.com/share/reel/Ref_123/?igsh=sample",
            "https://instagram.com/share/p/Ref_123/",
            "https://m.instagram.com/share/reels/Ref_123/",
            "https://www.instagram.com/share/Ref_123/"
        )) {
            assertNull(socialPost(share))
            assertEquals(SocialSite.INSTAGRAM, socialAlias(share))
            val item = checkNotNull(read(share, listOf(instagram)))
            assertEquals("Post_123", item.text("id"))
            assertEquals(instagram, item.text("webpage_url"))
            assertEquals("https://media.cdninstagram.com/a.mp4", item.getJSONArray("formats").items().single().text("url"))
        }
        assertNotNull(read("https://m.instagram.com/video/Post_123/", listOf(instagram)))
        assertNull(read("https://instagram.com/share/reel/Ref_123/", listOf(instagram),
            page(instagram.replace("Post_123", "Ref_123"))))
    }

    @Test fun facebookLinksKeepTheVideoAcrossWatchReelAndPermalink() = runBlocking {
        val reel = "https://www.facebook.com/reel/56789/"
        for (share in listOf(
            "https://m.fb.watch/Share_123/",
            "https://www.facebook.com/share/v/Share_12345/?mibextid=sample",
            "https://www.facebook.com/share/r/Share_12345/",
            "https://m.facebook.com/share/p/Share_12345/",
            "https://www.facebook.com/share/Share_12345/",
            "https://www.facebook.com/v/Share_12345/",
            "https://www.fb.com/share/r/Share_12345/"
        )) {
            val item = checkNotNull(read(share, listOf(facebook, reel, "https://www.facebook.com/creator/videos/56789/")))
            assertEquals("56789", item.text("id"))
            assertEquals("https://media.fbcdn.net/a.mp4", item.getJSONArray("formats").items().single().text("url"))
        }
        assertNotNull(read(reel, listOf("https://www.facebook.com/video.php?v=56789", facebook)))
    }

    @Test fun mobileTiktokDestinationsKeepTheirNumericIdentityAndKind() = runBlocking {
        val mobile = "https://m.tiktok.com/v/56789.html"
        val share = "https://m.tiktok.com/i18n/share/video/56789/"
        for (url in listOf(mobile, share, "https://www.tiktok.com/share/video/56789.html",
                "https://www.tiktok.com/share/video/56789/")) {
            assertEquals("56789", socialPost(url)?.id)
            assertNotNull(read(url, listOf(tiktok)))
        }
        val item = checkNotNull(read("https://vm.tiktok.com/Share_123/", listOf(
            "https://m.tiktok.com/t/Share_123/", mobile, share, tiktok)))
        assertEquals("56789", item.text("id"))
        assertEquals("https://media.tiktokcdn.com/a.mp4", item.getJSONArray("formats").items().single().text("url"))
        val selected = checkNotNull(socialPost(tiktok))
        assertFalse(selected.acceptRedirect(tiktok.replace("video", "photo")))
        assertFalse(selected.acceptRedirect(tiktok.replace("creator", "another")))
        assertFalse(selected.acceptRedirect(mobile.replace("56789", "56788")))
    }

    @Test fun ambiguousLinksAndNonPostPathsAreRejectedBeforeSendingAnyRequest() {
        for (url in listOf(
            "https://www.instagram.com/share/reel/", "https://www.instagram.com/share/reel/Ref_123/more",
            "https://www.instagram.com/share/reel/Ref_123/?next=other",
            "https://www.instagram.com/reels/audio/", "https://www.instagram.com/reels/audio/56789/",
            "https://www.instagram.com/reel%2FPost_123/", "https://www.instagram.com/p/Post_123/?url=other",
            "https://www.facebook.com/share/g/Share_12345/", "https://www.facebook.com/v/mobile_center/",
            "https://m.facebook.com/reel/56789/?v=77777", "$facebook&v=56789", "$facebook&%76=77777",
            "https://www.tiktok.com/@/video/56789", "https://m.tiktok.com/v/56789.html/other",
            "https://m.tiktok.com/i18n/share/video/unknown/", "https://m.tiktok.com/t/Share_123/?access_token=test"
        )) assertFalse(url, NativeSocial.supports(url))
    }

    @Test fun shareRedirectsStopAtAnotherTokenPostSiteOrAccessGate() = runBlocking {
        val share = "https://www.facebook.com/share/r/Share_12345/"
        for (hops in listOf(
            listOf("https://www.facebook.com/share/r/Other_12345/"),
            listOf(tiktok), listOf("http://www.facebook.com/reel/56789/"),
            listOf("https://m.facebook.com/reel/56789/?next=other"),
            listOf(facebook, facebook.replace("56789", "11111")),
            listOf(facebook, "https://www.facebook.com/share/r/Share_12345/")
        )) assertTrue(runCatching { read(share, hops, page(facebook)) }.exceptionOrNull() is SocialLinkError)
        val blocked = "https://m.facebook.com/login/?next=watch"
        assertTrue(runCatching { read(share, listOf(blocked), page(facebook)) }.exceptionOrNull() is ProtectedMedia)
        val refusal = NativeHttpError(403)
        var calls = 0
        val failure = runCatching {
            NativeSocial.read(share, false, null) { url, _, _, allow ->
                calls++
                assertTrue(allow(url))
                throw refusal
            }
        }.exceptionOrNull()
        assertSame(refusal, failure)
        assertEquals(1, calls)
    }

    @Test fun anAliasCanServeItsOwnDocumentWhenBothHeadDeclarationsNameTheSamePost() = runBlocking {
        val resolver = NativeResolver(true, false)
        for ((share, canonical, openGraph) in listOf(
            Triple("https://fb.watch/Share_123/", facebook, "https://www.facebook.com/reel/56789/"),
            Triple("https://instagram.com/share/reel/Ref_123/", instagram, "https://m.instagram.com/p/Post_123/"),
            Triple("https://vt.tiktok.com/Share_123/", tiktok, "https://m.tiktok.com/v/56789.html")
        )) {
            val html = page(canonical).replace("content=\"$canonical\"", "content=\"$openGraph\"")
            val item = checkNotNull(read(share, emptyList(), html))
            assertEquals(canonical, item.text("webpage_url"))
            val route = checkNotNull(socialSelection(share, item, ""))
            val media = checkNotNull(resolver.normalize(share, item, route, 0))
            val format = media.formats.single { !it.audio }
            val selected = checkNotNull(media.nativePlan(format, true))
            assertEquals(item.getJSONArray("formats").items().single().text("url"), selected.primary.source.url)
            val redirect = checkNotNull(read(share, listOf(canonical)))
            assertEquals(route, socialSelection(share, redirect, route))
        }
    }

    @Test fun anAliasNeverUsesOneUnverifiedDeclarationOrFollowsAnHtmlRedirect() = runBlocking {
        val share = "https://www.facebook.com/share/v/Share_12345/"
        val valid = page(facebook)
        val canonical = """<link rel="canonical" href="$facebook">"""
        val graph = """<meta property="og:url" content="$facebook">"""
        for (html in listOf(
            valid.replace(canonical, ""), valid.replace(graph, ""),
            valid.replace(graph, graph + graph), valid.replace(canonical, canonical + canonical),
            valid.replace(graph, graph.replace("56789", "88888")),
            valid.replace(graph, graph.replace(facebook, tiktok)),
            valid.replace(graph, graph.replace(facebook, "/reel/56789/")),
            valid.replace(graph, graph.replace("https://", "http://")),
            valid.replace(graph, graph.replace("56789", "56789&v=11111")),
            valid.replace(graph, graph.replace("56789", "56789&access_token=test")),
            valid.replace("<head>", """<head><meta http-equiv="refresh" content="0;url=$facebook">"""),
            valid.replace("<head>", """<head><base href="$facebook">"""),
            valid.replace(graph, "<template>$graph</template>"),
            valid.replace(graph, "").replace("<body>", "<body>$graph"),
            page(tiktok), page(instagram)
        )) {
            val failure = runCatching { read(share, emptyList(), html) }.exceptionOrNull()
            assertTrue(failure is SocialLinkError)
        }
        for (html in listOf(
            """<html><body><form><input type="password"></form></body></html>""",
            valid.replace("<head>", "<head><title>Access denied</title>"),
            valid.replace("\"playable_url\"", "\"is_private\":true,\"playable_url\""),
            valid.replace(graph, graph.replace(facebook, "https://www.facebook.com/login.php"))
        )) assertTrue(runCatching { read(share, emptyList(), html) }.exceptionOrNull() is ProtectedMedia)
    }

    @Test fun anOwnerObtainedThroughAMobilePermalinkSurvivesFurtherHops() = runBlocking {
        val mobile = "https://m.tiktok.com/v/56789.html"
        val share = "https://vm.tiktok.com/Share_123/"
        val other = tiktok.replace("creator", "another")
        val known = checkNotNull(read(share, listOf(mobile, tiktok)))
        assertEquals(tiktok, known.text("webpage_url"))
        assertTrue(runCatching { read(share, listOf(mobile, tiktok, other)) }.exceptionOrNull() is SocialLinkError)
        assertNull(read(share, listOf(mobile, tiktok), page(other)))
        assertNull(read(mobile, listOf(tiktok), page(other)))
        assertNull(NativeSocial.parse(mobile, page(tiktok).replace("content=\"$tiktok\"", "content=\"$other\"")))
        val ig = "https://www.instagram.com/creator/reel/Post_123/"
        val alias = "https://www.instagram.com/share/p/Ref_123/"
        assertNull(read(alias, listOf(instagram, ig), page(ig.replace("creator", "another"))))
    }

    @Test fun aQueuedAliasCannotSwitchToAnotherPostWithTheSameFormatAfterRefresh() = runBlocking {
        val share = "https://www.facebook.com/share/v/Share_12345/"
        val resolver = NativeResolver(true, false)
        suspend fun resolve(target: String, key: String, version: String): Media? {
            val info = checkNotNull(read(share, listOf(target), page(target, version)))
            val route = socialSelection(share, info, key) ?: return null
            return resolver.normalize(share, info, route, 0)
        }
        val original = checkNotNull(resolve(facebook, "", "a"))
        val route = original.clip.pageSource
        assertTrue(Regex("native-social-[a-f0-9]{16}").matches(route))
        assertEquals(route, decodeClip(original.clip.encodeClip()).pageSource)
        assertTrue((original.formats + original.additional).all { it.pageSource == route })
        val option = original.formats.single { !it.audio }
        val job = Transfer(UUID.randomUUID().toString(), "Sample", share, option)
        val saved = Transfer.decode(job.encode()).format
        assertEquals(route, saved.pageSource)
        val refreshed = checkNotNull(resolve("https://www.facebook.com/reel/56789/?ref=feed", route, "b"))
        assertEquals("https://media.fbcdn.net/b.mp4", refreshed.nativePlan(saved, true)?.primary?.source?.url)
        val changed = facebook.replace("56789", "77777")
        assertNull(resolve(changed, route, "b"))
        val other = checkNotNull(resolve(changed, "", "b"))
        assertEquals(option.selector, other.formats.single { !it.audio }.selector)
        assertNull(other.nativePlan(saved, true))
        assertEquals("native-social", resolve(facebook, "native-social", "b")?.clip?.pageSource)
        assertNull(resolve(facebook, "native-social-invalid", "b"))
        val direct = checkNotNull(NativeSocial.parse(facebook, page(facebook)))
        assertEquals("native-social", socialSelection(facebook, direct, ""))
        assertNull(socialSelection(facebook, direct, route))
    }
}
