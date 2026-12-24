package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic pages and injected, local resolver replies. */
class NativePlayerRouteTest {
    private val article = "https://mthai.com/news/123456.html"
    private val vimeo = "https://vimeo.com/12345678"
    private val vimeoFrame = "https://player.vimeo.com/video/12345678"
    private val twitch = "https://www.twitch.tv/videos/12345678"
    private val twitchFrame = "https://player.twitch.tv/?video=v12345678&parent=media.example"
    private val clip = "https://clips.twitch.tv/SampleClip"
    private val clipFrame = "https://clips.twitch.tv/embed?clip=SampleClip&parent=media.example"
    private val clipFile = "https://clips.twitchcdn.net/test/sample.mp4"
    private val resolver = NativeResolver(false, false)

    private fun html(url: String, content: String = "") = """<html><head>
        <link rel="canonical" href="$url">
        <meta property="og:type" content="video.other">
        <meta property="og:title" content="Public test"></head><body>$content</body></html>"""

    private fun frame(vararg links: String) = NativeEmbed.inspect(article,
        links.joinToString("") { """<iframe src="$it"></iframe>""" })

    private fun details(address: String) = requireNotNull(NativeBroadcast.inspect(address, html(address)))

    @Test fun missingOrMismatchedBroadcastDoesNotSuggestAPlayer() = runBlocking {
        for (status in listOf(404, 410)) {
            var requests = 0
            val missing = NativeBroadcast.read(vimeo) { _, _, _, _ ->
                requests++
                throw NativeHttpError(status)
            }
            assertNull(resolver.broadcast(vimeo, 0, missing))
            assertEquals(1, requests)
        }
        val foreign = """<script type="application/ld+json">{"@type":"VideoObject",
            "url":"https://vimeo.com/87654321","name":"Another video"}</script>"""
        for (body in listOf("<title>Error</title>", html(twitch), html(vimeo, foreign),
            html(vimeo, """<main data-video-id="87654321"><video></video></main>"""))) {
            assertNull(resolver.broadcast(vimeo, 0, NativeBroadcast.inspect(vimeo, body)))
        }
        for (reply in listOf(details(twitch), details(vimeo).put("title", ""),
            details(vimeo).put("official_player", "https://example.org/player"),
            details(vimeo).put("id", "87654321"), JSONObject().put("formats", JSONArray()))) {
            assertNull(resolver.broadcast(vimeo, 0, reply))
        }
    }

    @Test fun confirmedBroadcastOffersOnlyItsCanonicalPageOrItsAuthorizedFormat() = runBlocking {
        val result = runCatching { resolver.broadcast(vimeoFrame, 0, details(vimeo)) }
        assertEquals(listOf(vimeo), (result.exceptionOrNull() as PublicPlayers).links)
        val body = """<article data-clip-slug="SampleClip">
            <a download href="$clipFile" data-height="720">Download</a></article>"""
        val data = NativeBroadcast.inspect(clip, html(clip, body))
        val media = requireNotNull(resolver.broadcast(clipFrame, 0, data))
        assertEquals("native-broadcast", media.clip.pageSource)
        assertEquals(clipFile, media.nativePlan(media.formats.single(), false)?.primary?.source?.url)
        assertEquals(720, media.variants.single().height)
    }

    @Test fun officialFrameFormsAreDeduplicatedByProviderKindAndPublication() {
        val channel = "https://player.twitch.tv/?channel=TestChannel&parent=media.example"
        val page = requireNotNull(frame("$vimeoFrame?autoplay=1", vimeoFrame, twitchFrame, twitch, clipFrame, channel))
        assertTrue(page.players.all { it.service == EmbedService.BROADCAST })
        assertEquals(listOf(vimeoFrame, twitch, clip, "https://www.twitch.tv/testchannel"),
            page.players.map { it.url })
        for (url in listOf("$vimeoFrame?h=private", "$vimeoFrame?token=test", "$vimeo/secret",
            "$twitchFrame&channel=other", "$clipFrame&clip=OtherClip",
            "https://player.vimeo.com.evil.invalid/video/12345678", "https://www.twitch.tv/settings",
            "https://www.reddit.com/comments/abc123/", "https://clips.twitch.tv/embed?parent=media.example")) {
            assertNull(url, frame(url))
        }
    }

    @Test fun frameWithoutMediaMustHaveItsOwnConfirmedPublicIdentity() = runBlocking {
        val page = requireNotNull(frame(vimeoFrame, twitchFrame))
        val offered = mutableListOf<String>()
        val read = mutableListOf<String>()
        assertNull(NativeEmbed.resolve(page, false, { offered.addAll(it) }) { target, _ ->
            read += target.url
            NativeBroadcast.inspect(target.url, html(target.url))
        })
        assertEquals(listOf(vimeoFrame, twitch), read)
        assertEquals(listOf(vimeo, twitch), offered)
        offered.clear()
        assertNull(NativeEmbed.resolve(page, false, { offered.addAll(it) }) { target, _ ->
            if (target.url == vimeoFrame) details(twitch) else null
        })
        assertTrue(offered.isEmpty())
    }

    @Test fun onlyExplicitClipDownloadResolvesAndKeepsTheArticlePosition() = runBlocking {
        val page = requireNotNull(frame(vimeoFrame, clipFrame))
        val controls = """<article data-clip-id="SampleClip">
            <button data-download-url="$clipFile">Download</button></article>"""
        val data = requireNotNull(NativeEmbed.resolve(page, true, { fail("Unexpected player offer") }) { target, strict ->
            assertTrue(strict)
            NativeBroadcast.inspect(target.url, html(target.url, if (target.url == clip) controls else ""))
        })
        val media = requireNotNull(resolver.normalize(article, data, "native-embed", 2))
        assertEquals(article, media.clip.url)
        assertEquals(2, media.clip.itemIndex)
        assertEquals(clipFile, media.nativePlan(media.formats.single(), false)?.primary?.source?.url)
    }

    @Test fun blockedFramesDoNotSuggestEarlierPlayersOrRetry() = runBlocking {
        val page = requireNotNull(frame(twitchFrame, vimeoFrame))
        val calls = mutableListOf<String>()
        val result = runCatching {
            NativeEmbed.resolve(page, false, { fail("A blocked player cannot trigger the callback") }) { target, _ ->
                calls += target.url
                NativeBroadcast.read(target.url) { url, _, _, _ ->
                    if (target.url == vimeoFrame) throw NativeHttpError(403)
                    html(url)
                }
            }
        }
        assertTrue(result.exceptionOrNull() is ProtectedMedia)
        assertEquals(listOf(twitch, vimeoFrame), calls)
    }
}
