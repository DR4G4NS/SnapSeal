package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Synthetic public posts only. Every network-shaped dependency is injected. */
class NativeMusicalTest {
    private val id = "1234567890123456789"
    private val old = "https://www.musical.ly/v/$id.html"
    private val target = "https://www.tiktok.com/@museum/video/$id"
    private val canonical = """<link rel="canonical" href="$target">"""
    private val quote = """<blockquote class="tiktok-embed" cite="$target"></blockquote>"""
    private val asset = "https://v16.tiktokcdn.com/public/film.mp4"
    private val post = """<script type="application/json">{"itemStruct":{"id":"$id","desc":"Museum",
        "author":{"uniqueId":"museum"},"video":{"playAddr":"$asset","height":720,"duration":12}}}</script>"""

    @Test fun onlyTheTwoNumericPublicationPathsAreRecognized() {
        for (address in listOf(old, "https://musical.ly/tiktok/video?id=$id",
                "https://share.musemuse.cn/v/$id.html")) {
            assertTrue(address, NativeEmbed.supports(address))
            assertEquals(id, embedArticle(address)?.key)
        }
        for (address in listOf("https://musical.ly/", "https://www.musical.ly/ABC123", "$old?next=foo",
                old.replace(id, "abc123"), old.replace("/v/", "/login/"), old.replace("ly/", "ly.example/"),
                old.replace("/v/", "/%76/"), old.replace("/v/", "/v//"), old.replace("https:", "http:"),
                "https://musical.ly/tiktok/video?id=$id&id=$id", "https://musical.ly/tiktok/video?id=0",
                "https://share.musemuse.cn/tiktok/video?id=$id")) assertFalse(address, NativeEmbed.supports(address))
    }

    @Test fun anOrdinaryLinkOrAConflictingDeclarationCannotBindAnotherPost() {
        val doc = checkNotNull(NativeEmbed.inspect(old, canonical + quote))
        assertEquals(EmbedService.MUSICAL, doc.players.single().service)
        assertEquals(target, doc.players.single().url)
        assertTrue(doc.manualId.startsWith("native-manual-"))
        for (html in listOf("""<a href="$target">Open</a>""", """<video src="$asset"></video>""",
                """<iframe src="https://www.youtube.com/embed/Abcd_123456"></iframe>""",
                """<aside>$quote</aside>""", canonical + quote.replace("museum", "another"),
                canonical + quote.replace(id, "99999"), canonical.replace("/video/", "/photo/"),
                canonical.replace("www.tiktok.com", "www.tiktok.com.example"),
                canonical.replace("www.tiktok.com", "any.tiktok.com"),
                canonical.replace("https:", "http:"), canonical.replace(id, "$id?next=elsewhere"))) {
            assertNull(html, NativeEmbed.inspect(old, html))
        }
    }

    @Test fun anExplicitDeclarationDelegatesOnlyToTheMatchingTikTokDocument() = runBlocking {
        val page = checkNotNull(embedArticle(old))
        val doc = checkNotNull(NativeMusical.article(page) { url, _, _, allow ->
            assertEquals(old, url)
            assertTrue(allow(url))
            quote
        })
        var reads = 0
        val result = checkNotNull(NativeEmbed.resolve(doc, false) { frame, _ ->
            NativeMusical.player(frame) { url, _, _, allow ->
                reads++
                assertEquals(target, url)
                assertTrue(allow(url))
                assertFalse(allow(url.replace("museum", "other")))
                canonical + post
            }
        })
        assertEquals(1, reads)
        assertEquals(doc.manualId, result.manualEmbedId())
        assertEquals(old, result.text("webpage_url"))
        assertEquals(asset, result.getJSONArray("formats").items().single().text("url"))
        assertEquals("museum", result.text("uploader"))
    }

    @Test fun aDirectRedirectReusesTheReturnedHtmlAndDoesNotVisitThePostAgain() = runBlocking {
        val page = checkNotNull(embedArticle(old))
        val doc = checkNotNull(NativeMusical.article(page) { url, _, _, allow ->
            assertTrue(allow(url))
            assertFalse(allow(target.replace(id, "88888")))
            assertFalse(allow("https://vm.tiktok.com/abc123"))
            assertFalse(allow("https://www.tiktok.com/"))
            assertFalse(allow("https://www.tiktok.com:8443/@museum/video/$id"))
            assertTrue(allow(target))
            assertFalse(allow(old))
            assertFalse(allow(target))
            post
        })
        assertTrue(doc.players.isEmpty())
        val result = checkNotNull(NativeEmbed.resolve(doc, false) { _, _ -> error("unexpected second visit") })
        assertEquals(old, result.text("webpage_url"))
        assertEquals(NativeEmbed.inspect(old, quote)?.manualId, result.manualEmbedId())
    }

    @Test fun identityMustMatchEvenWhenTheResponseContainsAGenericVideoTag() = runBlocking {
        val frame = checkNotNull(NativeEmbed.inspect(old, quote)).players.single()
        val generic = """<video src="$asset"></video>"""
        for (html in listOf(generic, post.replace(id, "88888") + generic, post.replace("museum", "other"),
                canonical + canonical.replace("museum", "other") + post,
                canonical.replace(id, "88888") + post)) {
            assertNull(NativeMusical.player(frame) { _, _, _, _ -> html })
        }
        assertNull(NativeMusical.player(frame.copy(key = "88888")) { _, _, _, _ -> error("unexpected read") })
    }

    @Test fun privateDocumentsAndLoginRedirectsStopWithoutFallback() {
        val page = checkNotNull(NativeMusical.source(URI(old)))
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(old, """<input type="password">$canonical""")
        }
        for (address in listOf("https://www.tiktok.com/login", "$target?private=true")) {
            assertThrows(ProtectedMedia::class.java) {
                runBlocking {
                    NativeMusical.article(page) { _, _, _, allow ->
                        allow(address)
                        error("blocked destination")
                    }
                }
            }
        }
        val frame = checkNotNull(NativeEmbed.inspect(old, quote)).players.single()
        assertThrows(ProtectedMedia::class.java) {
            runBlocking {
                NativeMusical.player(frame) { _, _, _, _ -> post.replace(
                    "\"id\":", "\"is_private\":true,\"id\":") }
            }
        }
    }
}
