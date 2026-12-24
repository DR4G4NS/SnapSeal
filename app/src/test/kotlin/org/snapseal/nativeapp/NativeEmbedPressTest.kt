package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeEmbedPressTest {
    private val studio = "https://funnyordie.com/studio/digital/open-film/"
    private val clip = "https://videos.files.wordpress.com/SaMpLe42/open-film-sizzle_mp4_hd.mp4"
    private val thai = "https://mthai.com/news/123456.html"
    private val bola = "https://www.bola.com/football/read/123456/open-story"
    private val tube = "https://www.youtube.com/watch?v=Abcd_123456"
    private val vidio = "https://www.vidio.com/embed/111111-flower"

    private fun root(page: String = studio) = """<title>Studio</title><link rel="canonical" href="$page">"""
    private fun background(address: String = clip) = """<div class="wp-block-nk-awb">
        <div class="nk-awb-wrap" data-awb-type="video" data-awb-video="mp4:$address"></div></div>"""
    private fun story(block: String) =
        """<article><h1>Open Film</h1><div class="entry-content">$block</div></article>"""

    @Test fun aStudioReelBelongsOnlyToTheCanonicalArticleAndIsAlwaysAPreview() = runBlocking {
        val html = root() + background(clip.replace("open-film", "other")) + story(background())
        val page = checkNotNull(NativeEmbed.inspect(studio, html))
        assertTrue(page.players.isEmpty())
        val closed = root() + """<body class="wp-singular single comment-hidden">${story(background())}</body>"""
        assertEquals(clip, NativeEmbed.inspect(studio, closed)?.direct?.getJSONArray("formats")
            ?.items()?.single()?.text("url"))
        val response = checkNotNull(NativeEmbed.resolve(page, false) { _, _ -> error("No frame expected") })
        assertEquals(studio, response.text("webpage_url"))
        assertTrue(response.getBoolean("snap_preview"))
        assertEquals(0, response.getInt("duration"))
        assertEquals("Vista previa · Open Film", response.text("title"))
        assertEquals(clip, response.getJSONArray("formats").items().single().text("url"))
        val route = checkNotNull(response.manualEmbedId())
        val changed = html.replace("SaMpLe42", "OtHeRiD3")
        assertNotEquals(route, NativeEmbed.inspect(studio, changed)?.direct?.manualEmbedId())
        val same = html.replace("_hd.mp4", "_sd.mp4")
        assertEquals(route, NativeEmbed.inspect(studio, same)?.direct?.manualEmbedId())
        val media = checkNotNull(NativeResolver(false, false).normalize(studio, response, "native-embed", 0))
        assertEquals(route, media.clip.pageSource)
        assertEquals(clip, media.nativePlan(media.formats.first { !it.audio }, false)?.primary?.source?.url)
    }

    @Test fun aBackgroundFromAnotherProjectOrTheSiteThemeIsNotTheVideo() {
        for (url in listOf(clip.replace("open-film", "open-film-other"), clip.replace("sizzle", "site"),
                clip.replace("wordpress.com", "wordpress.com.example"), clip.replace("https:", "http:"),
                clip.replace("SaMpLe42", "SaMpLe42/../OtHeRiD3"), "$clip#fragment", "$clip?foo=bar",
                "$clip?token=temporary", clip.replace("/open-film", "/%2Fopen-film"),
                clip.replace("_mp4_hd.mp4", "_mp4_hd.webm"))) {
            assertNull(url, NativeEmbed.inspect(studio, root() + story(background(url))))
        }
        val body = story(background())
        for (html in listOf(body, root() + background(), root() + story(background() + background()),
                root() + body.replace("entry-content", "header"), root() + body.replace("article", "aside"),
                root() + body.replace("nk-awb-wrap", "related"), root() + "<div hidden>$body</div>",
                root(studio.replace("open-film", "another-film")) + body)) {
            assertNull(html, NativeEmbed.inspect(studio, html))
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(studio, root() + body.replace("<article>", "<article data-downloadable=false>"))
        }
    }

    @Test fun anExplicitFilmTakesPriorityOverTheStudioReel() {
        val body = root() + story(background() + """<video src="https://media.example.org/film.mp4"></video>""")
        val response = checkNotNull(NativeEmbed.inspect(studio, body)?.direct)
        assertFalse(response.optBoolean("snap_preview"))
        assertEquals("https://media.example.org/film.mp4", response.getJSONArray("formats").items().single().text("url"))
        val frame = story(background() + """<iframe src="$tube"></iframe>""")
        val page = checkNotNull(NativeEmbed.inspect(studio, root() + frame))
        assertNull(page.direct)
        assertEquals(tube, page.players.single().url)
    }

    private fun block(source: String = tube, provider: String = "youtube") = """
        <figure class="wp-block-embed is-type-video is-provider-$provider">
          <div class="wp-block-embed__wrapper">$source</div>
        </figure>"""

    @Test fun aWordPressBlockMayGiveOnlyItsOnePublicPlayerUrl() {
        for (site in listOf(thai, studio)) {
            val html = root(site) + story(block() + block() + block("https://vimeo.com/789456123", "vimeo"))
            val page = checkNotNull(NativeEmbed.inspect(site, html))
            assertEquals(listOf(EmbedService.YOUTUBE, EmbedService.BROADCAST), page.players.map { it.service })
            assertEquals(tube, page.players.first().url)
            assertNull(page.direct)
        }
    }

    @Test fun ordinaryTextAndAmbiguousOrRestrictedPlayersAreNotLinks() {
        for (html in listOf("$tube", "<p>$tube</p>", block("See $tube"), block("$tube $tube"),
                block("$tube#another"), block("$tube&token=value"), block(provider = "vimeo"),
                block("https://www.twitch.tv/videos/12345678", "vimeo"), block(provider = "other"),
                block().replace("is-type-video", "is-type-link"), "<aside>${block()}</aside>",
                "<div data-sponsored=true>${block()}</div>")) {
            assertNull(html, NativeEmbed.inspect(thai, root(thai) + story(html)))
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(thai, story(block().replace("<figure", "<figure data-requires-subscription=true")))
        }
    }

    @Test fun lazyLinksAndProviderLabelsMustDescribeTheSamePublicPlayer() {
        val source = tube.replace("watch?v=", "embed/")
        val matching = """<iframe src="$source" data-lazy-src="$tube"></iframe>"""
        val heading = root(thai)
        val frame = block(matching)
        assertEquals(tube, NativeEmbed.inspect(thai, heading + frame)?.players?.single()?.url)
        val anchor = """<a href="$tube">Show</a>"""
        assertEquals(tube, NativeEmbed.inspect(thai, heading + block(anchor))?.players?.single()?.url)
        for (invalid in listOf(frame.replace(tube, vidio),
                frame.replace(source, source.replace("Abcd_123456", "Other123456")),
                frame.replace("is-provider-youtube","is-provider-vimeo"),
                frame.replace("is-provider-youtube","is-provider-vimeo is-provider-youtube"),
                block(anchor,"vimeo"), block(anchor).replace("is-type-video","is-type-link"),
                """<iframe data-youtube-id="Other123456" src="$tube"></iframe>""",
                """<iframe data-youtube-id="short" src="$tube"></iframe>""")) {
            assertNull(invalid, NativeEmbed.inspect(thai, heading + invalid))
        }
    }

    @Test fun appendedBolaArticlesCannotSupplyThePrimaryPlayer() {
        fun article(id: String, url: String) =
            """<article class="main" data-article-id="$id"><iframe src="$url"></iframe></article>"""
        val first = article("123456", vidio)
        val other = article("654321", vidio.replace("111111", "222222"))
        val html = root(bola) + other + first + """<iframe src="$tube"></iframe>"""
        assertEquals(vidio, NativeEmbed.inspect(bola, html)?.players?.single()?.url)
        assertNull(NativeEmbed.inspect(bola, root(bola) + other))
        assertNull(NativeEmbed.inspect(bola, root(bola) + first + first))
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(bola, root(bola) + first.replace("<iframe", "<iframe data-private=true"))
        }
    }
}
