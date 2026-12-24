package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic articles, controlled resolution and an injected in-memory reader. No Internet access. */
class NativeEmbedEpisodesTest {
    private val flv = "https://www.animeflv.net/ver/flower-3"
    private val jka = "https://jkanime.net/flower/3/"
    private val yt = "https://animeyt.tv/ver/flower-3"
    private val filmywap = "https://filmywap.com/movies/flower.html"
    private val joy = "https://www.joymovies.com/movie/flower-full-video-download/"
    private val ok = "https://ok.ru/videoembed/123456"
    private val dm = "https://www.dailymotion.com/embed/video/xabc123"
    private val first = "https://cdn.animeflv.net/flower-3-360p.mp4"
    private val second = "https://cdn.animeflv.net/flower-3-720p.mp4"

    private fun page(url: String, body: String) = NativeEmbed.inspect(url, """
        <html><head><title>Flor</title><link rel="canonical" href="$url"></head>
        <body>$body</body></html>""".trimIndent())
    private fun options(vararg links: String) = """<button data-dwn='${JSONArray(links.toList())}'>Ver</button>"""
    private fun videos(vararg rows: JSONObject): String {
        val value = JSONObject().put("SUB", JSONArray(rows.toList()))
        return "<script>var videos = $value;</script>"
    }
    private fun sources(vararg links: String) = links.map { JSONObject().put("code", it) }.toTypedArray()
    private fun frame(url: String, attrs: String = "") =
        """<script>video[0] = '<iframe $attrs src="$url"></iframe>';</script>"""
    private fun article(vararg links: String) = """<div id="main"><div class="rows"><div class="listed">""" +
        links.joinToString("") { """<a href="$it">Ver</a>""" } + "</div></div></div>"
    private fun direct(id: String) = """<div class="download_btn">
        <a href="/media/$id-720p.mp4">720p</a></div>"""
    private fun clips(data: JSONObject) = data.getJSONArray("formats").items()
    private suspend fun normalize(url: String, data: JSONObject) =
        checkNotNull(NativeResolver(false, false).normalize(url, data, "native-embed", 0))

    @Test fun theFlvDownloadListBindsBothVariantsToTheChosenEpisode() = runBlocking {
        val body = options(second, first, first)
        for (url in listOf(flv, "https://animeflv.one/ver/flower-3.html", "https://animeflv.net/ver/3/flower")) {
            val data = checkNotNull(page(url, body)?.direct)
            assertEquals(listOf(second, first), clips(data).map { it.text("url") })
            val media = normalize(url, data)
            assertEquals(url, media.clip.url)
            assertTrue(media.clip.pageSource.startsWith("native-manual-"))
            val choice = media.formats.first { it.label.startsWith("720p") }.forClip(media.clip)
            val again = normalize(url, checkNotNull(page(url, options(first, second))?.direct))
            assertEquals(second, again.nativePlan(choice, false)?.primary?.source?.url)
            val changed = normalize(url, checkNotNull(page(url, options(second.replace("-3-", "-4-")))?.direct))
            assertNull(changed.nativePlan(choice, false))
        }
    }

    @Test fun animatedEpisodeReferencesCannotAddOtherArticlesOrUndeclaredHosts() {
        val card = """<section itemscope itemid="/ver/flower-4">${options(second)}</section>"""
        val ad = """<aside>${options(dm)}</aside>"""
        assertEquals(ok, page(flv, card + ad + options(ok, ok))?.players?.single()?.url)
        for (bad in listOf(options(ok, dm), options(ok, second), options(first, second.replace("3-", "4-")),
            options("https://animeflv.net.other.invalid/movie.mp4"), options("https://bit.ly/video.mp4"),
            options("https://cdn.animeflv.net/go/video.mp4"), options("https://cdn.animeflv.net/video.mp4?token=test"),
            options("https://cdn.animeflv.net/file.mp4?target=other.invalid"), options("https://other.invalid/file.mp4"),
            options("http://cdn.animeflv.net/file.mp4"), options("/redirector.php?url=$ok"),
            """<span data-dwn='["$ok"] + window.other'></span>""",
            """<span data-dwn='["$ok", 42]'></span>""",
            """<div class="opt"><li encrypt="ignored"></li></div>""",
            options(ok).repeat(33), """<div aria-hidden="true">${options(ok)}</div>""")) {
            assertNull(bad, page(flv, bad))
        }
        assertNull(page("https://animeflv.net/genres/flowers", options(ok)))
    }

    @Test fun flvAcceptsOnlyACompleteManifestOfSubtitledMirrors() {
        val selected = sources(ok, dm).apply { first().put("selected", true) }
        assertEquals(ok, page(flv, videos(*selected))?.players?.single()?.url)
        assertNull(page(flv, videos(*sources(ok, dm))))
        assertEquals(second, clips(checkNotNull(page(flv, videos(*sources(second)))?.direct)).single().text("url"))
        assertThrows(ProtectedMedia::class.java) {
            page(flv, videos(JSONObject().put("code", ok).put("allow_download", false)))
        }
        val script = videos(*sources(ok))
        for (bad in listOf(script + script, script.replace("var videos", "var recommendations"),
            script.replace(";</script>", " + request();</script>"),
            script.replace("var videos =", "window.fetch(); var videos ="),
            script.replace("SUB", "other"), script.replace("<script>", """<script src="/load.js">"""),
            "<section class='related'>$script</section>")) assertNull(bad, page(flv, bad))
    }

    @Test fun theFirstJkFrameMayNameAPublicPlayerOrLocalManifest() {
        val body = frame(dm).replace("video[0]", "var video = []; video[0]")
        val item = checkNotNull(page(jka, body))
        assertEquals(EmbedService.DAILY, item.players.single().service)
        assertEquals("https://www.dailymotion.com/video/xabc123", item.players.single().url)
        val playlist = "https://cdn.jkanime.net/flower/3/movie.m3u8"
        val media = checkNotNull(page(jka, frame(playlist, "height=150"))?.direct)
        val format = clips(media).single()
        assertEquals(playlist, format.text("url"))
        assertEquals("m3u8_native", format.text("protocol"))
        assertFalse(format.has("height"))
        assertNull(page("https://jkanime.net/flower/all/", frame(dm)))
    }

    @Test fun noFrameScriptOrRedirectIsExecutedOrFollowed() {
        val good = frame(ok)
        for (body in listOf(good + frame(dm), good.replace("video[0]", "video[1]"),
            good.replace("video[0]", "if (hidden) video[0]"), good.replace(";</script>", " + location;</script>"),
            good.replace("<iframe", "<b>Other</b><iframe"),
            frame("https://other.invalid/player"), frame("https://ok.ru/videoembed/123456?session=private"),
            frame("https://bit.ly/short"), frame("/player.php?url=$ok"),
            frame("https://cdn.jkanime.net/private/movie.m3u8"),
            frame(ok, "hidden"), frame(ok, """srcdoc="other""""), frame(ok, """onload="load()""""),
            "<script>video[0]=decode('$ok');</script>",
            "<script>var player = 'https://cdn.jkanime.net/video.m3u8';</script>")) {
            assertNull(body, page(jka, body))
        }
        assertThrows(ProtectedMedia::class.java) { page(jka, "<div data-login-required=true>$good</div>") }
    }

    @Test fun animeYtReadsOnlyTheChosenLiteralMirror() {
        fun mirror(link: String, attr: String = "") = """<a class="ver-anime__mirror" $attr href="$link">Ver</a>"""
        val body = mirror(dm) + mirror(ok, "aria-selected=true")
        assertEquals(ok, page(yt, body)?.players?.single()?.url)
        assertNull(page(yt, mirror(dm) + mirror(ok)))
        assertNull(page(yt, mirror("javascript:dr.mirrorPlay(1)")))
        assertNull(page(yt, mirror("https://api.animeyt.tv/episode.mp4")))
        assertNull(page(yt, mirror("https://other.invalid/episode.mp4")))
        assertNull(page(yt, mirror(ok, "disabled")))
        assertNotNull(page(yt, mirror("/video/flower-3-720p.mp4"))?.direct)
    }

    @Test fun animeYtAssociatesOnlyTheExactSelectedNumberWithALiteralPlayer() {
        val selected = """<a class="ver-anime__mirror active" href="javascript:dr.mirrorPlay(2);">Play</a>"""
        val body = """<script>if (mirror == 1) { dr.mirrorPlayer("$dm"); }
            else if (mirror === 2) { dr.mirrorPlayer('$ok'); }</script>"""
        assertEquals(ok, page(yt, selected + body)?.players?.single()?.url)
        assertNotNull(page(yt, selected + body.replace(ok, "/show/flower-720p.mp4"))?.direct)
        for (invalid in listOf(body.replace("=== 2", "=== 1"), body.replace("== 1", "== 2"),
                body.replace("'$ok'", "getAddress()"), body.replace("'$ok'", "'$ok' + suffix"),
                body.replace("<script>", """<script src="/external.js">"""),
                body.replace(ok, "https://api.animeyt.tv/episode.mp4"), body + body,
                body.replace("</script>", "run();</script>"))) assertNull(page(yt, selected + invalid))
    }

    @Test fun filmywapDelegatesOnlyToAnExplicitMatchingArticle() = runBlocking {
        val doc = checkNotNull(page(filmywap, article(joy, joy)))
        val calls = mutableListOf<String>()
        suspend fun resolve(file: String): Media {
            val data = checkNotNull(NativeEmbed.resolve(doc, false) { target, _ ->
                assertEquals(EmbedService.JOY, target.service)
                NativeEmbed.joyArticle(target) { address, allowed ->
                    calls += address
                    assertTrue(allowed(address))
                    assertFalse(allowed(address.replace("flower", "unrelated")))
                    assertFalse(allowed("https://unrelated.invalid/"))
                    direct(file)
                }
            })
            assertEquals(filmywap, data.text("webpage_url"))
            return normalize(filmywap, data)
        }
        val media = resolve("flower")
        assertEquals(listOf(joy), calls)
        assertEquals(filmywap, media.clip.url)
        val choice = media.formats.first { !it.audio }.forClip(media.clip)
        assertEquals("https://www.joymovies.com/media/flower-720p.mp4",
            media.nativePlan(choice, false)?.primary?.source?.url)
        assertNull(resolve("switched").nativePlan(choice, false))
    }

    @Test fun filmywapRequiresTheSameEpisodeAndRejectsFurtherDelegation() = runBlocking {
        val chapter = filmywap.replace("flower", "flower-3")
        val ep = "https://joymovies.com/episode/flower/3/"
        val doc = checkNotNull(page(chapter, article(ep)))
        assertNull(page(chapter, article(ep.replace("/3/", "/4/"))))
        for (other in listOf(joy.replace("flower", "flowers"), "https://joymovies.com.example.org/movie/flower/",
            "https://evil.invalid/?next=$joy", joy + "?ticket=private", "http://joymovies.com/movie/flower/",
            "https://bit.ly/joymovies.com", "https://joymovies.com/movie/flower/?q=anything"))
            assertNull(other, page(filmywap, article(other)))
        val target = doc.players.single()
        assertNull(NativeEmbed.joyArticle(target) { _, _ -> """<iframe src="$ok"></iframe>""" })
        assertNull(NativeEmbed.joyArticle(target) { _, _ -> """<video src="/not-declared.mp4"></video>""" })
        assertNull(NativeEmbed.joyArticle(target) { _, _ ->
            """<link rel="canonical" href="/episode/flower/4/">${direct("flower")}"""
        })
        var stopped = false
        try {
            NativeEmbed.joyArticle(target) { _, _ -> """<form action="/login"></form>${direct("flower")}""" }
        } catch (_: ProtectedMedia) { stopped = true }
        assertTrue(stopped)
    }

    @Test fun multipleCanonicalClaimsMustAllAgreeBeforeButtonsCanBeRead() {
        val claims = """<link rel="canonical" href="/ver/another-episode-4">"""
        assertNull(page(flv, claims + options(ok)))
        assertNull(page(flv, """<meta property="og:url" content="$flv">
            <meta property="og:url" content="/ver/other-episode-5">${options(ok)}"""))
    }
}
