package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeEmbedStudioTest {
    private val studio = "https://funnyordie.com/studio/film/open-film/"
    private val id = "Abcd_123456"
    private val youtube = "https://www.youtube.com/watch?v=$id"
    private val other = "https://www.youtube.com/watch?v=Other123456"
    private val file = "https://example.org/trailer.mp4"

    private fun hero(url: String = youtube, timing: String = "") =
        """<div class="wp-block-nk-awb nk-awb hero">
            <div class="nk-awb-wrap" data-awb-type="yt_vm_video" data-awb-video="$url" $timing></div>
            <h2>Open Film</h2></div>"""

    private fun article(block: String = hero()) = """<link rel="canonical" href="$studio">
        <body class="page-id-1234 comment-hidden"><main><article id="post-1234"
            class="single-entry page post-1234 status-publish">
            <div class="entry-content single-content">$block</div>
        </article></main></body>"""

    private fun response() = JSONObject().put("extractor", "youtube").put("title", "Open Film | Trailer")
        .put("id", id).put("webpage_url", youtube).put("formats", JSONArray().put(
            JSONObject().put("url", file).put("ext", "mp4").put("protocol", "https")))

    @Test fun aVerifiedPublicTrailerPreservesItsOwnTitleAndIdentity() = runBlocking {
        val doc = checkNotNull(NativeEmbed.inspect(studio, article()))
        assertEquals("Open Film", doc.title)
        assertEquals(youtube, doc.players.single().url)
        assertFalse(checkNotNull(doc.studio).clipped)
        val result = checkNotNull(NativeEmbed.resolve(doc, true, { error("Unexpected player") }) { target, restricted ->
            assertTrue(restricted)
            assertEquals(youtube, target.url)
            response()
        })
        assertTrue(result.getBoolean("snap_preview"))
        assertEquals("Vista previa · Open Film | Trailer", result.text("title"))
        assertEquals(file, result.getJSONArray("formats").getJSONObject(0).text("url"))
        assertEquals(studio, result.text("webpage_url"))
        assertEquals(doc.manualId, result.manualEmbedId())
        assertNotEquals(doc.manualId, NativeEmbed.inspect(studio, article(hero(other)))?.manualId)
        val offers = mutableListOf<String>()
        assertNull(NativeEmbed.resolve(doc, false, { offers.addAll(it) }) { _, _ ->
            throw PublicPlayers(listOf(youtube))
        })
        assertEquals(listOf(youtube), offers)
    }

    @Test fun aTimedExcerptOnlyOffersTheArticleThatPlaysThoseBounds() = runBlocking {
        for (fields in listOf("data-awb-video-start-time=8 data-awb-video-end-time=119",
                "data-awb-video-end-time=101", "data-awb-video-start-time=3.5")) {
            val doc = checkNotNull(NativeEmbed.inspect(studio, article(hero(timing = fields))))
            assertTrue(checkNotNull(doc.studio).clipped)
            val links = mutableListOf<String>()
            assertNull(NativeEmbed.resolve(doc, false, { links.addAll(it) }) { _, _ -> response() })
            assertEquals(listOf(studio), links)
            links.clear()
            assertNull(NativeEmbed.resolve(doc, false, { links.addAll(it) }) { _, _ ->
                throw PublicPlayers(listOf(youtube))
            })
            assertEquals(listOf(studio), links)
        }
    }

    @Test fun onlyAnUnambiguousHeroOfTheCurrentProjectIsAccepted() {
        val page = article()
        for (body in listOf(page.replace("page-id-1234","page-id-9999"), page.replace("post-1234","post-9999"),
                page.replace("canonical","alternate"), page.replace("single-entry","entry"),
                page.replace("Open Film","Another Project"), page.replace("hero","footer"),
                page.replace("yt_vm_video","video"), page.replace("yt_vm_video","banner"),
                article(hero() + hero()), article("<aside>${hero()}</aside>"),
                article(hero("$youtube&list=other")), article(hero("$youtube#abc")),
                article(hero(youtube.replace(".com/",".com.invalid/"))),
                article(hero(timing = "data-awb-video-end-time=-1")),
                article(hero(timing = "data-awb-video-start-time=42 data-awb-video-end-time=3")),
                article(hero(timing = "data-awb-video-start-time=NaN")),
                article(hero(timing = "data-awb-video-end-time=750000")))) {
            assertNull(body.take(80), NativeEmbed.inspect(studio, body))
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(studio, article(hero(timing = "data-allow-download=false")))
        }
    }

    @Test fun aMainPlayerOrExplicitFileTakesPrecedenceOverTheHero() {
        val iframe = article(hero() + """<iframe src="$other"></iframe>""")
        val linked = checkNotNull(NativeEmbed.inspect(studio, iframe))
        assertNull(linked.studio)
        assertEquals(other, linked.players.single().url)
        val video = article(hero() + """<video src="$file"></video>""")
        val direct = checkNotNull(NativeEmbed.inspect(studio, video))
        assertNull(direct.studio)
        assertFalse(checkNotNull(direct.direct).optBoolean("snap_preview"))
        assertTrue(direct.players.isEmpty())
    }

    @Test fun aSecondaryTitleRequiresTheSamePostAndAnIndependentOpenGraphMatch() {
        val metadata = """<meta property="og:title" content="Open Film – Funny or Die">"""
        val style = "wp-block-kadence-advancedheading kt-adv-heading1234_"
        val styled = hero().replace("<h2>Open Film", """<h2 class="${style}first">Oppen<br>Film""")
        val correct = """<h2 class="${style}second">Open Film</h2>"""
        val body = article(styled + correct)
        val doc = checkNotNull(NativeEmbed.inspect(studio, metadata + body))
        assertEquals("Open Film", doc.title)
        assertEquals(youtube, doc.players.single().url)
        for (wrong in listOf(body, metadata + metadata + body,
                metadata.replace("Open Film", "Another Film") + body,
                metadata + body.replace("1234_first", "5678_first"),
                metadata + body.replace("1234_second", "5678_second"),
                metadata + body.replace(correct, "<aside>$correct</aside>"),
                metadata + body.replace(correct, "<h2>Another post</h2>$correct"),
                metadata + body.replace("Open Film", "Open Film II"))) {
            assertNull(NativeEmbed.inspect(studio, wrong))
        }
    }

    @Test fun aChangedTitleMismatchedVideoOrDeniedProviderCannotOfferAnything() = runBlocking {
        val doc = checkNotNull(NativeEmbed.inspect(studio, article()))
        for (bad in listOf(doc.copy(title = "Another movie"), doc.copy(manualId = "native-manual-other"),
                doc.copy(players = listOf(checkNotNull(embedTarget(other)))), doc.copy(direct = response()))) {
            assertNull(NativeEmbed.resolve(bad, false, { error("Unrelated offer") }) { _, _ -> error("Unexpected read") })
        }
        for (reply in listOf(response().put("title", "Reopen Film"), response().put("webpage_url", other),
                response().put("id", "Other123456"), response().put("formats", JSONArray()))) {
            assertNull(NativeEmbed.resolve(doc, false, { error("Wrong video") }) { _, _ -> reply })
        }
        assertNull(NativeEmbed.resolve(doc, false, { error("Wrong video") }) { _, _ -> throw PublicPlayers(listOf(other)) })
        assertTrue(runCatching {
            NativeEmbed.resolve(doc, false, { error("Denied") }) { _, _ -> throw ProtectedMedia() }
        }.exceptionOrNull() is ProtectedMedia)
    }
}
