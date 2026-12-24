package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class NativeInternationalCricketTest {
    private val slug = "open-match-highlights"
    private val page = "https://www.icc-cricket.com/videos/$slug"
    private val host = "https://media.icc-cricket.com"
    private val master = "https://vod-i-01-icc-we.akamaized.net/highlights/master.m3u8"
    private val clip = "$host/recordings/other-match.mp4"
    private fun owner(url: String = page) =
        """<link rel="canonical" href="$url"><meta property="og:url" content="$url">"""
    private fun script(url: String = page, source: String = master) =
        """<script type="application/ld+json">{"@type":"VideoObject","name":"Final match",
            "embedUrl":"$url","contentUrl":"$source","duration":"PT1M23S"}</script>"""

    @Test fun theDeclaredMatchKeepsItsOriginalJsonKeyAndDuration() {
        val clutter = """<meta property="og:video" content="$clip"><video src="$clip"></video>
            <script>window.items=[{"offer":{"type":"other"},"mezzanineUrl":"$clip"}]</script>"""
        val html = owner() + clutter + script()
        val row = PageMedia.parse(html, page).single()
        assertEquals("json-1", row.key)
        assertEquals(master, row.url)
        assertEquals("Final match", row.title)
        assertEquals(83, row.seconds)
        assertEquals(row.key, PageMedia.parse(owner() + script(source = "$host/new/master.m3u8"), page).single().key)
        assertTrue(PageMedia.parse(owner() + clutter, page).isEmpty())
    }

    @Test fun everyIdentityMustMatchAndDifferentVideoRecordsAreAmbiguous() {
        val other = page.replace(slug, "another-match")
        val main = script()
        for (html in listOf(main, owner(other) + main, owner() + script(other),
                owner() + """<meta property="og:url" content="$other">""" + main,
                owner() + main.replace("embedUrl", "different"), owner() + "<aside>$main</aside>",
                owner() + main + script(source = clip))) {
            assertTrue(html, PageMedia.parse(html, page).isEmpty())
        }
        assertEquals(master, PageMedia.parse(owner() + script(other, clip) + main, page).single().url)
        assertEquals(master, PageMedia.parse(owner() + main + main, page).single().url)
        assertTrue(PageMedia.parse(owner() + main, "https://www.icc-cricket.com/videos").isEmpty())
    }

    @Test fun invalidAddressesOrMediaTypesAreNeverUsedAsFallbacks() {
        for (source in listOf("https://media.icc-cricket.com.invalid/film.mp4",
                "https://other.akamaized.net/highlights/master.m3u8", "$master?target=other",
                "$master#fragment", "$host/license/movie.mp4", "$host/trailer/movie.mp4",
                "$host:444/video.mp4", "$host/images/film.jpg", "$host/%2Fmovie.mp4")) {
            assertTrue(source, PageMedia.parse(owner() + script(source = source), page).isEmpty())
        }
        val badType = script().replace(""""name":""", """"encodingFormat":"video/mp4","name":""")
        assertTrue(PageMedia.parse(owner() + badType, page).isEmpty())
    }

    @Test fun permissionsAndLiveEventsRemainTerminalForAnArchivedMatch() {
        for (flag in listOf(""""requiresSubscription":true""", """"isDownloadable":false""", """"has_drm":true""")) {
            val html = owner() + script().replace(""""name":""", """$flag,"name":""")
            assertThrows(ProtectedMedia::class.java) { PageMedia.parse(html, page) }
        }
        val live = owner() + script().replace(""""name":""", """"isLiveBroadcast":true,"name":""")
        assertTrue(PageMedia.parse(live, page).isEmpty())
    }

    @Test fun aVideoElementMustBelongToThisExactMatch() {
        val tag = """<article data-video-slug="$slug"><video controls>
            <source src="$host/360.mp4" type="video/mp4" label="360p">
            <source src="$host/720.mp4" type="video/mp4" label="720p">
            </video></article>"""
        val rows = PageMedia.parse(owner() + tag + tag.replace(slug, "another-match"), page)
        assertEquals(listOf("element-0", "element-1"), rows.map { it.key })
        assertEquals(listOf(360, 720), rows.map { it.html?.height })
        assertSame(rows.first().html?.player, rows.last().html?.player)
        for (html in listOf(tag.replace(slug, "other-match"), tag.replace("data-video-slug","data-other"),
                tag + tag, "<aside>$tag</aside>")) assertTrue(PageMedia.parse(owner() + html, page).isEmpty())
        assertThrows(ProtectedMedia::class.java) {
            PageMedia.parse(owner() + tag.replace("<video", "<video data-requires-login=true"), page)
        }
    }

    @Test fun onlyTheSamePublicationCanRedirectAndOtherPublishersAreUnaffected() {
        assertTrue(NativeInternationalCricket.redirect(page, page.replace("www.", "m.") + "/?utm_source=sample"))
        for (changed in listOf("$page-other", "$page?id=another", page.replace("www.","evil."),
                page.replace("https:", "http:"), page.replace(".com", ".com:444"))) {
            assertFalse(changed, NativeInternationalCricket.redirect(page, changed))
        }
        assertTrue(NativeInternationalCricket.redirect("https://example.org/source", "https://example.net/archive"))
        val html = """<video src="$clip"></video>"""
        assertEquals(clip, PageMedia.parse(html, "https://example.org/page").single().url)
    }
}
