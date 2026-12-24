package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeEmbedNewsTest {
    private val bola = "https://www.bola.com/asia/read/123456/story"
    private val thai = "https://mthai.com/news/123456.html"
    private val tudou = "https://play.tudou.com/v_show/id_Example890==.html"
    private val vidio = "https://www.vidio.com/embed/654321-public-video"
    private val youtube = "https://www.youtube.com/watch?v=ABCDEFGHIJK"
    private val other = "https://www.youtube.com/watch?v=LMNOPQRSTUV"
    private fun heading(url: String = bola) = """<link rel="canonical" href="$url"><title>Article</title>"""
    private fun frame(url: String) = """<iframe src="$url"></iframe>"""
    private fun record(id: String = "654321", address: String = vidio) =
        """{"video_id":$id,"video_type":"embed","video_url":"$address","video_title":"Match"}"""
    private fun script(links: String = """"video_1":${record()}""") = """<script type="text/javascript">
        window.kmklabs = window.kmklabs || {};
        window.kmklabs.gtm = {"articleId":"123456","videos":{$links},"isRecommendation":false};
        window.kmklabs.article = {"id":123456,"isAdvertorial":false,"verifyAge":false};
        </script>"""
    private fun bulletin(body: String) = NativeEmbed.inspect(bola, heading() + body)

    @Test fun bolaBindsTheEmbeddedGalleryToItsOwnCanonicalArticleInNumberedOrder() {
        val second = vidio.replace("654321", "765432")
        val html = script(""""video_2":${record("765432", second)},"video_1":${record()}""")
        val page = checkNotNull(bulletin(html))
        assertEquals(listOf(vidio, second), page.players.map { it.url })
        assertTrue(page.players.all { it.service == EmbedService.VIDIO })
        assertNull(page.direct)
        assertNull(NativeEmbed.inspect(bola, html))
        val visible = """<article data-article-id="123456">${frame(second)}</article>"""
        assertEquals(second, bulletin(html + visible)?.players?.single()?.url)
        val watch = vidio.replace("/embed/", "/watch/")
        val ld = """<script type="application/ld+json">{"@type":"VideoObject","embedUrl":"$vidio",
            "contentUrl":"$watch"}</script>"""
        assertEquals(watch, bulletin(script() + ld)?.players?.single()?.url)
    }

    @Test fun aMismatchedOrHiddenScriptCannotSendAnArticleToAnUnrelatedPlayer() {
        val html = script()
        for (candidate in listOf(html.replace(""""id":123456""", """"id":234567"""),
                html.replace(""""articleId":"123456"""", """"articleId":"333444""""),
                html.replace(""""video_id":654321""", """"video_id":456123"""), html.replace("video_1", "video_2"),
                html.replace(vidio, "$vidio?token=x"), html.replace(vidio, youtube),
                html.replace(""""isAdvertorial":false""", """"isAdvertorial":true"""),
                html.replace(""""isRecommendation":false""", """"isRecommendation":true"""),
                html.replace(""""video_type":"embed"""", """"video_type":"ad""""),
                "<aside>$html</aside>", html.replace("<script", "<script src='/external'"),
                html.replace("window.kmklabs.gtm", "another.gtm"),
                html.replace("window.kmklabs.gtm", "if (ready) window.kmklabs.gtm"))) {
            assertNull(candidate, bulletin(candidate))
        }
        assertThrows(ProtectedMedia::class.java) { bulletin(html.replace(""""verifyAge":false""", """"verifyAge":true""")) }
        assertThrows(ProtectedMedia::class.java) { bulletin(html.replace(""""video_type":""", """"needLogin":true,"video_type":""")) }
    }

    @Test fun structuredPlayersFromANeighbouringArticleCannotBecomeDownloads() {
        val otherPage = bola.replace("123456", "345678")
        val body = """<script type="application/ld+json">{"@type":"NewsArticle",
            "mainEntityOfPage":{"@type":"WebPage","@id":"$otherPage"},
            "video":{"@type":"VideoObject","embedUrl":"$vidio","contentUrl":"https://media.example.org/f.mp4"}}
            </script>"""
        assertNull(bulletin(body))
        assertEquals(vidio, bulletin(body.replace(otherPage, bola))?.players?.single()?.url)
        val single = """<script type="application/ld+json">{"@type":"VideoObject",
            "mainEntityOfPage":"$otherPage","contentUrl":"https://media.example.org/f.mp4"}</script>"""
        assertNull(bulletin(single))
    }

    @Test fun mthaiSkipsOtherWordPressPostsAndAnyDetachedPlayer() {
        val selected = """<article id="post-123456">${frame(youtube)}</article>"""
        val related = """<article id="post-456789">${frame(other)}</article>"""
        val html = heading(thai) + related + selected + frame(other)
        assertEquals(youtube, NativeEmbed.inspect(thai, html)?.players?.single()?.url)
        assertNull(NativeEmbed.inspect(thai, html.replace(selected, "")))
        assertNull(NativeEmbed.inspect(thai, html + selected))
    }

    private fun tubeDoc() = checkNotNull(NativeEmbed.inspect(thai, heading(thai) + frame(youtube)))
    private fun source() = JSONObject().put("title", "Story").put("webpage_url", youtube)
        .put("id", "ABCDEFGHIJK").put("extractor", "youtube")
        .put("formats", JSONArray().put(JSONObject().put("url", "https://media.example.org/clip.mp4")
            .put("protocol", "https").put("ext", "mp4")))

    @Test fun checkedPublicPlayersAreOfferedOnlyForTheExactYouTubePublication() = runBlocking {
        val calls = mutableListOf<String>()
        val offers = mutableListOf<String>()
        val doc = tubeDoc()
        assertNull(NativeEmbed.resolve(doc, true, { offers.addAll(it) }) { frame, restricted ->
            assertTrue(restricted)
            calls.add(frame.url)
            throw PublicPlayers(listOf(frame.url))
        })
        assertEquals(listOf(youtube), calls)
        assertEquals(calls, offers)
        offers.clear()
        assertNull(NativeEmbed.resolve(doc, true, { offers.addAll(it) }) { _, _ -> throw PublicPlayers(listOf(other)) })
        assertTrue(offers.isEmpty())
        for (reply in listOf(source().put("webpage_url", other), source().put("id", "LMNOPQRSTUV"),
                source().put("formats", JSONArray()), source().put("extractor", "other"))) {
            assertNull(NativeEmbed.resolve(doc, false, { error("Unconfirmed player") }) { _, _ -> reply })
        }
        val response = checkNotNull(NativeEmbed.resolve(doc, false) { _, _ -> source() })
        assertEquals(thai, response.text("webpage_url"))
        assertNotNull(response.manualEmbedId())
    }

    @Test fun anAccessBarrierOrALaterPlayableSelectionCancelsPendingPlayerOffers() = runBlocking {
        val doc = checkNotNull(NativeEmbed.inspect(thai, heading(thai) + frame(other) + frame(youtube)))
        val result = runCatching {
            NativeEmbed.resolve(doc, false, { error("Denied") }) { frame, _ ->
                if (frame.url == other) throw PublicPlayers(listOf(other))
                throw ProtectedMedia()
            }
        }
        assertTrue(result.exceptionOrNull() is ProtectedMedia)
        val item = checkNotNull(NativeEmbed.resolve(doc, false, { error("A file took precedence") }) { frame, _ ->
            if (frame.url == other) throw PublicPlayers(listOf(other))
            source()
        })
        assertEquals(2, item.getJSONArray("entries").items().single().getInt("playlist_index"))
    }

    @Test fun everyNewsOrRegionalArticleUsesOneBoundedRequestAndChecksRedirects() = runBlocking {
        for (url in listOf(thai, bola, tudou)) {
            var requests = 0
            val result = NativeEmbed.article(url) { raw, limit, headers, allow ->
                requests++
                assertEquals(url, raw)
                assertEquals(4_000_000, limit)
                assertEquals(setOf("Accept", "Accept-Language"), headers.keys)
                assertTrue(allow(url))
                assertFalse(allow(url.replace("123456","000111").replace("Example890","Example999")))
                assertFalse(allow("https://example.org/another"))
                assertThrows(ProtectedMedia::class.java) { allow("https://example.org/login") }
                "<html></html>"
            }
            assertNull(result)
            assertEquals(1, requests)
        }
    }

    @Test fun missingAccessDeniedAndConnectionFailuresDoNotTriggerAnotherRequest() = runBlocking {
        for (url in listOf(thai, tudou)) for (issue in
            listOf(401, 403, 404, 410, 429, 451, 500).map { NativeHttpError(it) } +
                listOf(CancellationException(), IOException())) {
            var count = 0
            val result = runCatching { NativeEmbed.article(url) { _, _, _, _ -> count++; throw issue } }
            assertEquals(1, count)
            when ((issue as? NativeHttpError)?.status) {
                401, 403, 451 -> assertTrue(result.exceptionOrNull() is ProtectedMedia)
                404, 410 -> assertNull(result.getOrThrow())
                else -> assertSame(issue, result.exceptionOrNull())
            }
        }
    }
}
