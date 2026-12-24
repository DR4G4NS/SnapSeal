package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeInternationalFrameTest {
    private val id = "3xyc4567abc"
    private val frame = "https://em.iq.com/player.html?id=$id"
    private val episode = "https://www.iq.com/play/public-test-$id"
    private val article = "https://mthai.com/news/123456.html"
    private val film = "https://media.iq.com/open/test.mp4"
    private val data = """<div id="root"></div>
        <script>const spaLangCode = 'en'; const spamodCode = 'us';
        const spaData = {"decodeId":123456789,"resInfo":{"qipuId":"123456789","qipuIdStr":"$id",
            "playLocSuffix":"public-test-$id?lang=en_us","name":"Public test","len":129,
            "publishTime":"2026-01-01","shareAllowed":true,"drm":"","vipType":"","isExclusive":0,
            "posterPic":"http://pic3.iqiyipic.com/image/test.jpg","vipInfo":{}}}</script>"""
    private val target = checkNotNull(embedTarget(frame))

    private fun page(url: String) = """<link rel="canonical" href="$url"><title>Open</title>"""
    private fun outer(src: String = frame) = checkNotNull(NativeEmbed.inspect(article,
        page(article) + """<article id="post-123456"><iframe src="$src"></iframe></article>"""))

    @Test fun iqWidgetRequiresTheExactPublicHostAndOneStableEpisodeId() {
        assertEquals(EmbedService.REGIONAL, target.service)
        assertEquals("iq.com/$id", target.key)
        assertEquals(frame, target.url)
        assertEquals(target.key, embedTarget(episode)?.key)
        for (wrong in listOf("$frame&id=$id", "$frame#different", "$frame&lang=en","$frame?extra",
                "$frame&token=sample", frame.replace("em.iq.com", "em.iq.com.example"),
                frame.replace("https:", "http:"), frame.replace("player", "api"), frame.replace(id, "lettersaaa"),
                frame.replace("id=", "other="), frame.replace("player.html", "player%2F.html"))) {
            assertNull(wrong, embedTarget(wrong))
            assertNull(wrong, embedArticle(wrong))
        }
    }

    @Test fun checkedWidgetMetadataProvidesThePublicPlayerWithoutLoadingTheArtwork() = runBlocking {
        val item = checkNotNull(NativeEmbed.inspect(frame, data))
        assertEquals("Public test", item.title)
        assertTrue(item.poster.isEmpty())
        assertNull(item.direct)
        val offered = mutableListOf<String>()
        assertNull(NativeEmbed.resolve(item, false, { offered.addAll(it) }) { _, _ -> error("Unexpected lookup") })
        assertEquals(listOf(frame), offered)
        val secure = checkNotNull(NativeEmbed.inspect(frame, data.replace("http:", "https:")))
        assertEquals("https://pic3.iqiyipic.com/image/test.jpg", secure.poster)
        val player = checkNotNull(NativeEmbed.inspect(frame, data + """<video src="$film"></video>"""))
        assertEquals(129, player.direct?.getInt("duration"))
        assertEquals(film, player.direct?.getJSONArray("formats")?.items()?.single()?.text("url"))
    }

    @Test fun aPublisherCanSpecifyItsWatchPageOnlyForTheSameEpisodeAsTheIframe() {
        fun targets(official: String): List<String>? {
            val html = page(article) + """<article id="post-123456"><iframe src="$frame"></iframe></article>
                <script type="application/ld+json">{"@type":"VideoObject",
                "embedUrl":"$frame","contentUrl":"$official"}</script>"""
            return NativeEmbed.inspect(article, html)?.players?.map { it.url }
        }
        assertEquals(listOf(episode), targets(episode))
        assertEquals(listOf(frame), targets(episode.replace(id,"3xyc4567fff")))
        assertEquals(listOf(frame), targets("https://www.iqiyi.com/v_$id.html"))
    }

    @Test fun incompleteOrCrossEpisodeWidgetsCannotAuthorizeAVideo() {
        for (body in listOf(data.replace("id=\"root\"", "id=\"other\""), data.replaceFirst("123456789","987654321"),
                data.replaceFirst(id,"3xyc4567fff"), data.replace("public-test-$id","public-test-3xyc4567fff"),
                data.replace("public-test-$id","https://example.org/test-$id"),
                data.replace("2026-01-01",""), data.replace("Public test",""), data + data,
                data.replace("const spaData","other.spaData"), data.replace("const spaData", "if (state) const spaData"),
                data.replace("<script>", "<script src='/player.js'>"))) {
            assertNull(NativeEmbed.inspect(frame, body + """<video src="$film"></video>"""))
        }
    }

    @Test fun drmPrivateOrPaidWidgetsDoNotOfferTheFrameEvenWithAFile() {
        for ((key, replacement) in listOf(""""drm":""""" to """"drm":"protected"""",
                """"vipType":""""" to """"vipType":"subscription"""",
                """"isExclusive":0""" to """"isExclusive":1""", """"shareAllowed":true""" to """"shareAllowed":false""",
                """"vipInfo":{}""" to """"vipInfo":{"requiresSubscription":true}""")) {
            assertThrows(key, ProtectedMedia::class.java) {
                NativeEmbed.inspect(frame, data.replace(key, replacement) + """<video src="$film"></video>""")
            }
        }
    }

    @Test fun onlyOneRegionalPlayerIsConsultedAndTheArticleRemainsTheDownloadPage() = runBlocking {
        var calls = 0
        val notices = mutableListOf<String>()
        val item = outer()
        val result = NativeEmbed.resolve(item, false, { notices.addAll(it) }) { route, _ ->
            regionalPlayer(route) { url ->
                calls++
                assertEquals(frame, url)
                NativeEmbed.inspect(frame, data)
            }
        }
        assertEquals(1, calls)
        assertNull(result)
        assertEquals(listOf(frame), notices)
        val ready = checkNotNull(NativeEmbed.resolve(item, false, { error("Player instead of a file") }) { route, _ ->
            regionalPlayer(route) { NativeEmbed.inspect(frame, data + """<video src="$film"></video>""") }
        })
        assertEquals(article, ready.text("webpage_url"))
        assertEquals(film, ready.getJSONArray("formats").items().single().text("url"))
        assertNotNull(ready.manualEmbedId())
    }

    @Test fun forgedOrNestedRepliesAreNeverPlayable() = runBlocking {
        val widget = checkNotNull(NativeEmbed.inspect(frame, data))
        assertNull(regionalPlayer(target.copy(key = "other")) { error("Unexpected read") })
        assertNull(regionalPlayer(target) { widget.copy(players = listOf(target)) })
        assertNull(regionalPlayer(target) { widget.copy(page = checkNotNull(embedArticle(episode))) })
        assertNull(regionalPlayer(target) { widget.copy(officialPlayer = episode) })
        val reply = checkNotNull(NativeEmbed.inspect(frame, data + """<video src="$film"></video>""")?.direct)
        reply.getJSONArray("formats").getJSONObject(0).put("url", "https://example.org/movie.mp4")
        assertNull(NativeEmbed.resolve(outer(), false, { error("Wrong player") }) { _, _ -> reply })
        assertNull(NativeEmbed.resolve(outer(), false, { error("Wrong URL") }) { _, _ ->
            throw PublicPlayers(listOf(episode))
        })
    }

    @Test fun otherRegionalWatchLinksRemainOnTheirExplicitEdition() = runBlocking {
        val common = "/v_show/id_Example123==.html"
        val pages = listOf("https://play.tudou.com$common", "https://v.youku.com$common",
            "https://www.youku.tv/v$common", "https://www.iqiyi.com/v_sample123.html", episode)
        val routes = pages.map { outer(it).players.single() }
        assertEquals(pages.size, routes.map { it.key }.distinct().size)
        for ((index, route) in routes.withIndex()) {
            assertEquals(pages[index], route.url)
            assertEquals(EmbedService.REGIONAL, route.service)
            val own = checkNotNull(embedArticle(route.url))
            val clear = "https://media.${own.domain}/demo.mp4"
            val result = regionalPlayer(route) {
                NativeEmbed.inspect(it, page(it) + """<video src="$clear"></video>""")
            }
            assertEquals(clear, result?.getJSONArray("formats")?.items()?.single()?.text("url"))
        }
    }
}
