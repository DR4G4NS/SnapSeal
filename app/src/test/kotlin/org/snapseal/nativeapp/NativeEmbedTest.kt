package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** All articles, players and resolver replies are synthetic and run offline. */
class NativeEmbedTest {
    private val bola = "https://www.bola.com/news/read/123456/story"
    private val thai = "https://mthai.com/news/123456.html"
    private val shared = "https://blog.4shared.com/about/"
    private val file = "https://www.4shared.com/video/ABcd1234/Flower.html"
    private val song = "https://www.4shared.com/mp3/ABcd1234/Sample.html"
    private val youtube = "https://www.youtube.com/embed/Abcd_123456"
    private val second = "https://www.youtube.com/embed/Xyza_654321"
    private val vidio = "https://www.vidio.com/embed/123456-flower"
    private val film = "https://media.example.org/film.mp4"
    private val stream = "https://media.example.org/playlist.m3u8"
    private val tag = """<iframe src="$youtube"></iframe>"""
    private val video = """<video><source src="$film" type="video/mp4" label="720p"></video>"""

    private fun html(body: String) =
        """<html><head><title>Public sample</title></head><body>$body</body></html>"""
    private fun parse(url: String, body: String) = NativeEmbed.inspect(url, html(body))
    private fun page(url: String, body: String) = checkNotNull(parse(url, body))
    private fun source(id: String = "demo") = JSONObject().put("title", "Test $id")
        .put("formats", JSONArray().put(JSONObject().put("format_id", id).put("protocol", "https")
            .put("ext", "mp4").put("url", film)))
    private fun denied(action: () -> Unit) {
        try { action(); fail("The parser ignored a restriction") } catch (_: ProtectedMedia) { }
    }

    @Test fun recognisesOnlySupportedPublicationRoutesAndSameArticleRedirects() {
        for (url in listOf(bola, thai, shared, file, song, vidio,
            "https://funnyordie.com/studio/digital/flower/",
            "https://v.youku.com/v_show/id_ABCD1234==.html",
            "https://www.iqiyi.com/v_abcd123.html",
            "https://play.tudou.com/v_show/id_ABCD1234==.html")) assertTrue(url, NativeEmbed.supports(url))
        for (url in listOf("https://mthai.com/", "https://www.bola.com/news", "https://www.bola.com/search/123",
            "https://www.4shared.com/account/login", "https://www.4shared.com/download/ABcd1234/example",
            "https://blog.4shared.com.evil.invalid/about/", "http://mthai.com/news/123456.html",
            "https://www.bola.com:444/news/read/123456/story", "https://www.bola.com/../read/123456/story",
            "https://metacafe.com/watch/123456", "https://bit.ly/ABcd1234", "$shared?token=demo",
            "$thai?password=demo", "$file?access_key=private", "https://example.invalid/news/123.html"))
            assertFalse(url, NativeEmbed.supports(url))
        val a = checkNotNull(embedArticle(bola))
        assertTrue(a.accepts(bola.replace("www.", "").replace("story", "updated")))
        assertFalse(a.accepts(bola.replace("123456", "123400")))
        assertFalse(a.accepts(vidio))
        denied { a.accepts("https://www.bola.com/login") }
    }

    @Test fun explicitManualAliasesAreLocalAndNeverFollowAMirror() {
        // One of the 24 references has two registered hostnames.
        assertEquals(25, manualArticleHosts.size)
        for (host in manualArticleHosts) {
            val url = "https://$host/watch/story-123"
            val item = page(url, tag)
            assertEquals(EmbedService.YOUTUBE, item.players.single().service)
            assertFalse(item.page.accepts("https://unlisted.invalid/watch/story-123"))
            assertFalse(item.page.accepts("https://$host/watch/story-124"))
            assertFalse(NativeEmbed.supports("https://$host/"))
        }
        val html = """<div class="download_btn"><a href="$film">Video</a></div>"""
        val direct = page("https://www.joymovies.com/watch/story-123", html).direct
        assertEquals(film, direct!!.getJSONArray("formats").getJSONObject(0).getString("url"))
        assertNull(parse("https://animeflv.net/watch/123", """<a data-dwn="encoded-data">Download</a>"""))
    }

    @Test fun bolaMergesMatchingWatchAndFrameRecordsAndSkipsTracking() {
        val watch = vidio.replace("/embed/", "/watch/")
        val body = """<iframe src="https://tracker.invalid/frame"></iframe>
          <article><div class="read-page--video-gallery"><iframe class="vidio-embed"
             src="$vidio?source=site&amp;autoplay=true"></iframe></div></article>
          <script type="application/ld+json">[{"@type":"NewsArticle","video":{"@type":"VideoObject",
            "contentUrl":"$watch","embedUrl":"$vidio"}}]</script>"""
        val frame = page(bola, body).players.single()
        assertEquals(EmbedService.VIDIO, frame.service)
        assertEquals("123456", frame.key)
        assertEquals(watch, frame.url)
        val other = body.replace(watch, watch.replace("123456", "999999"))
        assertEquals(vidio, page(bola, other).players.single().url)
        val native = page(watch, """<video data-src="$stream"></video>""")
        val row = native.direct!!.getJSONArray("formats").getJSONObject(0)
        assertEquals("m3u8_native", row.getString("protocol"))
        assertNull(parse(watch, tag))
        assertNull(parse(bola, """<link rel="canonical" href="/news/read/44444/other">$body"""))
    }

    @Test fun thaiLazyFramesAndStructuredPlayersShareTheSameIdentity() {
        val body = """<article><iframe src="about:blank" data-lazy-src="$youtube?autoplay=1"></iframe>
            <lite-youtube videoid="Abcd_123456"></lite-youtube>
            <amp-youtube data-videoid="Abcd_123456"></amp-youtube>
            <figure class="wp-block-embed"><a href="$youtube">Film</a></figure></article>
            <aside><iframe src="$second"></iframe></aside>
            <div class="related-videos"><iframe src="$second"></iframe></div>"""
        val target = page(thai, body).players.single()
        assertEquals(EmbedService.YOUTUBE, target.service)
        assertEquals("https://www.youtube.com/watch?v=Abcd_123456", target.url)
        val schema = """<div itemscope itemtype="https://schema.org/VideoObject">
            <meta itemprop="embedUrl" content="$youtube"></div>"""
        assertEquals(target, page(thai, schema).players.single())
        assertEquals(target, page(thai, """<meta property="og:video" content="$youtube">""").players.single())
        assertEquals(target, page(thai, """<meta name="twitter:player" content="$youtube">""").players.single())
    }

    @Test fun blogKeepsSeparateTutorialsAndPropagatesRestrictedMode() = runBlocking {
        val doc = page(shared, tag + tag + """<iframe src="$second"></iframe>""")
        val seen = mutableListOf<String>()
        val data = checkNotNull(NativeEmbed.resolve(doc, true) { frame, restricted ->
            assertTrue(restricted)
            seen += frame.key
            source(frame.key)
        })
        assertEquals(listOf("Abcd_123456", "Xyza_654321"), seen)
        val media = Metadata.post(data, shared, false)
        assertEquals(listOf(1, 2), media.parts.map { it.clip.itemIndex })
        assertTrue(media.parts.all { it.clip.url == shared })
        assertEquals(2, Metadata.post(data, shared, false, 2).clip.itemIndex)
        val sparse = checkNotNull(NativeEmbed.resolve(doc, false) { frame, _ ->
            if (frame.key == seen.first()) null else source()
        })
        assertEquals(2, sparse.getJSONArray("entries").getJSONObject(0).getInt("playlist_index"))
    }

    @Test fun public4sharedPlayerAndAudioPreviewRetainTheOriginalPage() {
        val body = """<div class="fileName">Flower</div><div id="html5Player">$video</div>
            <video src="https://media.example.org/unrelated.mp4"></video>"""
        val data = checkNotNull(page(file, body).direct)
        assertEquals("Flower", data.getString("title"))
        assertEquals(file, data.getString("webpage_url"))
        val item = data.getJSONArray("formats").items().single()
        assertEquals(720, item.getInt("height"))
        assertEquals(film, item.getString("url"))
        val preview = """<span id="d1_trackNameLabel">Public sample</span>
            <div class="jsD1Duration">01:23</div>
            <input type="hidden" class="jsD1PreviewUrl" value="https://cdn.4shared.com/audio/sample.mp3">"""
        val track = checkNotNull(page(song, preview).direct)
        assertEquals(0, track.getInt("duration"))
        assertEquals("Vista previa · Public sample", track.getString("title"))
        assertTrue(track.getBoolean("snap_preview"))
        assertEquals("Vista previa · Public sample", Metadata.post(track, song, false).clip.title)
        val row = track.getJSONArray("formats").items().single()
        assertEquals("mp3", row.getString("ext"))
        assertEquals("none", row.getString("vcodec"))
        assertNull(parse(song, preview.replace("cdn.4shared.com", "cdn.4shared.com.invalid")))
        assertNull(parse(song, preview.replace("sample.mp3", "sample.mp3?token=private")))
        denied { parse(song, """<div class="download-countdown">Wait</div>$preview""") }
    }

    @Test fun sharedPreviewLabelIsBoundToTheDeclaredSampleOnly() {
        val preview = "https://cdn.4shared.com/music/sample.mp3"
        val other = "https://cdn.4shared.com/music/other.mp3"
        val header = """<input type="hidden" class="jsD1PreviewUrl" value="$preview">
            <div class="jsD1Duration">01:23</div>"""
        val sample = checkNotNull(page(song, header + """<audio src="$preview"></audio>""").direct)
        assertTrue(sample.getBoolean("snap_preview"))
        assertEquals(0, sample.getInt("duration"))
        val full = checkNotNull(page(song, header + """<audio src="$other"></audio>""").direct)
        assertFalse(full.optBoolean("snap_preview"))
        assertEquals(83, full.getInt("duration"))
        assertEquals(other, full.getJSONArray("formats").items().single().getString("url"))
        val mixed = checkNotNull(page(song, header +
            """<audio><source src="$preview"><source src="$other"></audio>""").direct)
        assertTrue(mixed.getBoolean("snap_preview"))
        assertEquals(preview, mixed.getJSONArray("formats").items().single().getString("url"))
    }

    @Test fun explicitProviderFormsRemainOnTheirOfficialOrigins() {
        val external = linkedMapOf(
            "https://www.youtube-nocookie.com/embed/Abcd_123456" to EmbedService.YOUTUBE,
            "https://www.dailymotion.com/embed/video/xabc123" to EmbedService.DAILY,
            "https://geo.dailymotion.com/player.html?video=xabc123" to EmbedService.DAILY,
            "https://archive.org/embed/FlowerDemo" to EmbedService.ARCHIVE,
            "https://framatube.org/videos/embed/abcdefghijklmnopqrst" to EmbedService.PEER,
            "https://www.instagram.com/p/Example111/embed/" to EmbedService.SOCIAL,
            "https://ok.ru/videoembed/123456" to EmbedService.SOCIAL,
            "https://vk.com/video_ext.php?oid=-123&amp;id=456" to EmbedService.SOCIAL
        )
        for ((url, service) in external) {
            val data = page(thai, """<iframe src="$url"></iframe>""")
            assertEquals(url, service, data.players.single().service)
        }
        val post = """<blockquote class="tiktok-embed" cite="https://www.tiktok.com/@sample/video/123456"></blockquote>"""
        assertEquals(EmbedService.SOCIAL, page(thai, post).players.single().service)
        assertNull(parse(thai, """<a href="$youtube">An ordinary link</a>"""))
    }

    @Test fun arbitraryFramesHiddenPlayersTrackersAndCredentialsNeverBecomeCandidates() {
        for (url in listOf("http://www.youtube.com/embed/Abcd_123456", "$youtube?access_token=private",
            "https://www.youtube.com.evil.invalid/embed/Abcd_123456", "https://youtube.com/profile/123",
            "https://www.vidio.com/playlist/1111", "https://www.vidio.com/embed/1234?hash=private",
            "https://unknown.invalid/videos/embed/abcdefghijklmnopqrst",
            "https://username:password@www.youtube.com/embed/Abcd_123456", "file:///video", "javascript:alert(1)",
            "https://tracker.example.org/redirect?target=$youtube")) {
            assertNull(url, parse(thai, """<iframe src="$url"></iframe>"""))
        }
        for (block in listOf("""<div hidden>$tag</div>""", """<section aria-hidden="true">$tag</section>""",
            """<div style="display: none">$tag</div>""", """<div class="ad-player">$tag</div>""",
            """<template>$tag</template>""", """<script>loadPlayer("$youtube")</script>""",
            """<iframe srcdoc="local" src="$youtube"></iframe>""")) assertNull(parse(thai, block))
        val flood = (1..9).joinToString("") { """<iframe src="https://www.vidio.com/embed/1234$it"></iframe>""" }
        assertNull(parse(thai, flood))
    }

    @Test fun sameDocumentFallbackHandlesDirectMediaWithoutConsultingAnotherProvider() = runBlocking {
        val body = """<base href="https://other.invalid/">
            <video><source src="/clips/one.mp4" label="360p">
            <source src="/clips/two.mp4" label="720p"></video>
            <video data-src="$film"></video>"""
        val data = checkNotNull(NativeEmbed.resolve(page(thai, body), false) { _, _ ->
            error("A direct media element never requires an iframe request")
        })
        val rows = data.getJSONArray("entries").items()
        assertEquals(listOf(1, 2), rows.map { it.getInt("playlist_index") })
        val variants = rows.first().getJSONArray("formats").items()
        assertEquals(listOf(360, 720), variants.map { it.optInt("height") })
        assertEquals("https://mthai.com/clips/one.mp4", variants.first().getString("url"))
        val metadata = """<script type="application/ld+json">{"@type":"VideoObject",
            "name":"Flower","contentUrl":"$film","encodingFormat":"video/mp4"}</script>"""
        assertEquals(film, page(bola, metadata).direct!!.getJSONArray("formats").getJSONObject(0).getString("url"))
    }

    @Test fun onlyCheckedPlayersWithoutFormatsAreOfferedAndOnlyWhenNothingResolved() = runBlocking {
        val article = page(shared, tag + """<iframe src="$second"></iframe>""")
        val opens = mutableListOf<List<String>>()
        val empty = JSONObject().put("title", "Available").put("formats", JSONArray())
        val result = NativeEmbed.resolve(article, false, { opens.add(it) }) { _, _ -> empty }
        assertNull(result)
        assertEquals(listOf(article.players.map { it.url }), opens)
        opens.clear()
        assertNull(NativeEmbed.resolve(article, true, { opens.add(it) }) { _, _ -> null })
        assertTrue(opens.isEmpty())
        assertNotNull(NativeEmbed.resolve(article, false, { opens.add(it) }) { player, _ ->
            if (player == article.players.first()) empty else source()
        })
        assertTrue(opens.isEmpty())
        try {
            NativeEmbed.resolve(article, false, { opens.add(it) }) { player, _ ->
                if (player == article.players.first()) empty else throw ProtectedMedia()
            }
            fail("A later access barrier must cancel the callback")
        } catch (_: ProtectedMedia) { }
        assertTrue(opens.isEmpty())
        val item = checkNotNull(embedArticle(vidio))
        val shell = embeddedPage(item, html("<div id=\"player\"></div>"), keepPublicVidio = true)
        assertNotNull(shell)
        denied { embeddedPage(item, html("<input type=\"password\">"), keepPublicVidio = true) }
    }

    @Test fun aGenericErrorOrChallengeAtThePlayerLocationNeverConfirmsAVideo() {
        val requested = checkNotNull(embedArticle(vidio))
        fun read(content: String) = embeddedPage(requested, content, keepPublicVidio = true)
        assertNull(read(html("<div>Empty application</div>")))
        val verified = """<link rel="canonical" href="$vidio"><div id="player"></div>"""
        assertNotNull(read(html(verified)))
        for (notice in listOf(
            """<form action="/login"><button>Continue</button></form>""",
            """<form id="challenge-form"></form>""", """<h1>Video unavailable</h1>""",
            """<h1>Akses ditolak</h1>""", """<div class="paywall"></div>""",
            """<script type="application/json">{"isGeoBlocked":true}</script>""",
            """<script type="application/json">{"isPremium":true}</script>"""
        )) denied { read(html(notice + verified)) }
        assertNull(parse(file, video.replace(film, "$film?access_key=demo")))
        assertNull(read(html(verified.replace("123456", "654321"))))
    }

    @Test fun aDeniedPageOrPlayerNeverFallsBackToAnotherSource() {
        for (restriction in listOf(
            """<input type="password">""", """<video controlslist="nodownload"></video>""",
            """<form action="/captcha"></form>""", """<div data-age-gate="true"></div>""",
            """<div data-paywall="true"></div>""", """<video data-drm="true"></video>""",
            """<script type="application/ld+json">{"isAccessibleForFree":false}</script>""",
            """<script type="application/ld+json">{"video":{"drm":{"required":true}}}</script>""",
            """<script type="application/json">{"requiresLogin":true}</script>"""))
            denied { parse(thai, restriction + tag + video) }
        val doc = page(shared, tag + """<iframe src="$second"></iframe>""" + video)
        var called = 0
        denied {
            runBlocking {
                NativeEmbed.resolve(doc, false) { _, _ -> called++; source().put("has_drm", true) }
            }
        }
        assertEquals(1, called)
        try {
            runBlocking { NativeEmbed.resolve(doc, false) { _, _ -> called++; throw NativeHttpError(403) } }
            fail("HTTP restrictions must be propagated")
        } catch (ex: NativeHttpError) { assertEquals(403, ex.status) }
        assertEquals(2, called)
        assertNull(runBlocking { NativeEmbed.resolve(doc, false) { _, _ -> null } })
    }
}
