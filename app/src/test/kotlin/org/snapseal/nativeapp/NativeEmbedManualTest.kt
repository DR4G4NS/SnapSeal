package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** All HTML fragments are synthetic. Neither the articles nor their file links are visited. */
class NativeEmbedManualTest {
    private val joy = "https://www.joymovies.com/movie/flower-full-video-download/"
    private val episode = "https://joymovies.com/episode/first-bloom/3"
    private val movie = "https://live.cima4u.tv/Video/flower.html"
    private val chapter = "https://live.cima4u.tv/Episode/flower-123.html"
    private val ok = "https://ok.ru/videoembed/123456"
    private val yt = "https://www.youtube.com/embed/Abcd_123456"
    private val resolver = NativeResolver(false, false)

    private fun page(url: String, body: String, head: String = "") = NativeEmbed.inspect(url,
        """<html><head><link rel="canonical" href="$url">$head</head><body>$body</body></html>""")
    private fun row(url: String, label: String = "", attr: String = "") =
        """<div class="download_btn"><a href="$url" $attr>$label</a></div>"""
    private fun variant(height: Int, stem: String = "flower") =
        row("https://media.joymovies.com/$stem-${height}p.mp4", "${height}p")
    private fun servers(vararg buttons: String) =
        """<div class="watchSectionServers"><div class="container">${buttons.joinToString("")}</div></div>"""
    private fun button(url: String, label: String = "Video", attr: String = "") =
        """<div><a data-link="$url" $attr>$label</a></div>"""
    private fun reply(id: String) = JSONObject().put("id", id).put("formats", JSONArray().put(
        JSONObject().put("url", "https://cdn.example.org/$id.mp4").put("height", 720)
            .put("format_id", "v720").put("protocol", "https").put("ext", "mp4")))
    private suspend fun resolved(url: String, body: String): Media {
        val data = checkNotNull(NativeEmbed.resolve(checkNotNull(page(url, body)), false) { _, _ ->
            error("A direct download must not consult another service")
        })
        return checkNotNull(resolver.normalize(url, data, "native-embed", 0))
    }

    @Test fun joyReadsOnlyTheVisibleVariantsAndTheDeclaredDuration() = runBlocking {
        val header = """<div class="mvic-info"><h1>Flower</h1><strong>Duration:</strong> 72 min</div>"""
        val variants = variant(360) + variant(720) + variant(720) + variant(1080)
        val body = header + variants + """
            <aside>${variant(144)}</aside><div hidden>${variant(240)}</div>
            <section itemscope itemid="/movie/unrelated/">${variant(480)}</section>
            <div class="ml-item">${variant(540)}</div><div class="related">${variant(120)}</div>
            <form>${variant(2160)}</form><iframe src="$yt"></iframe>"""
        val item = resolved(joy, body)
        assertEquals(joy, item.clip.url)
        assertEquals("Flower", item.clip.title)
        assertEquals(4320, item.clip.seconds)
        assertEquals(0, item.clip.itemIndex)
        assertTrue(item.clip.pageSource.matches(Regex("native-manual-[0-9a-f]{16}")))
        assertEquals(setOf(360, 720, 1080), item.nativeStreams.values.map { it.height }.toSet())
        val options = (item.formats + item.additional).filterNot { it.audio }.distinctBy { it.selector }
        assertEquals(3, options.size)
        for (choice in options) {
            val height = choice.label.substringBefore('p').toInt()
            assertEquals("https://media.joymovies.com/flower-${height}p.mp4",
                item.nativePlan(choice, false)?.primary?.source?.url)
        }
    }

    @Test fun choicesSurviveReorderingButCannotMoveToAnotherVideoOfTheSameHeight() = runBlocking {
        val original = resolved(joy, variant(360) + variant(720))
        val chosen = original.formats.first { it.label.startsWith("720p") }.forClip(original.clip)
        val encoded = Transfer("e2bdc293-17f1-45df-8b09-caf506d888fa", "Flower", joy, chosen).encode()
        assertFalse(encoded.toString().contains("media.joymovies.com"))
        val restored = Transfer.decode(encoded).format
        val changed = resolved(joy, variant(720) + variant(360))
        assertEquals(original.clip.pageSource, changed.clip.pageSource)
        assertEquals(720, changed.nativePlan(restored, false)?.primary?.height)
        assertNotNull(resolved(joy, variant(720)).nativePlan(restored, false))
        assertNull(resolved(joy, variant(360)).nativePlan(restored, false))
        assertNull(resolved(joy, variant(720, "second")).nativePlan(restored, false))
        assertNull(resolved(episode, variant(720)).nativePlan(restored, false))
    }

    @Test fun joySupportsQueryQualitiesWhenTheEpisodeReferenceIsTheSame() = runBlocking {
        val files = listOf(480, 720).joinToString("") { row("/files/video.mp4?id=12&amp;quality=$it") }
        val item = resolved(episode, files)
        assertEquals("first bloom · #3", item.clip.title)
        assertEquals(setOf(480, 720), item.nativeStreams.values.map { it.height }.toSet())
        assertNull(page(episode, files.replace("id=12&amp;quality=720", "id=13&amp;quality=720")))
        assertNull(page(episode, row("/files/480.mp4", "480p") + row("/files/720.mp4", "720p")))
        val one = row("https://1.bp.blogspot.com/video/flower.mp4", "Original")
        val entry = checkNotNull(page(episode, one)?.direct)
        assertFalse(entry.getJSONArray("formats").items().single().has("height"))
    }

    @Test fun unsupportedOrAmbiguousButtonsNeverProduceGuessedAlternatives() {
        for (body in listOf(
            row("/files/flower-720p.mp4", "360p"),
            row("/files/flower.mp4", "2160p", """data-height="1080""""),
            row("/files/flower.mp4", "720p") + row("/files/flower.mp4", "1080p"),
            row("/files/first.mp4") + row("/files/second.mp4"),
            variant(720) + variant(360, "other"), variant(720) + variant(720, "other"),
            variant(720) + row("/files/index.m3u8", "360p"),
            row("/files/flower.mp4").repeat(17),
            row("/files/flower.mp4", attr = "aria-disabled=true"),
            row("/files/flower.mp4", attr = "disabled"),
            "<section itemscope itemid='/movie/not-this'>${variant(360)}</section>",
            "<form>${variant(360)}</form>", "<div hidden>${variant(360)}</div>"
        )) assertNull(body, page(joy, body))
    }

    @Test fun onlyKnownHttpsFileOriginsWithANormalMediaPathAreEligible() {
        for (link in listOf("https://joymovies.com.unrelated.invalid/f.mp4",
            "https://unrelated.invalid/f.mp4", "https://bit.ly/a.mp4", "https://cdn.cima4u.tv/f.mp4",
            "https://bp.blogspot.com.evil.invalid/f.mp4", "https://localhost/a.mp4", "https://127.0.0.1/a.mp4",
            "http://media.joymovies.com/f.mp4", "https://user@joymovies.com/f.mp4", "https://joymovies.com:400/f.mp4",
            "/go/a.mp4", "/redirect/a.mp4", "/api/a.mp4", "/private/a.mp4", "/video%2fa.mp4",
            "/clips/../a.mp4", "/clips/%2e%2e/a.mp4", "/a.mp4?url=https://other.invalid/",
            "/a.mp4?token=temporary", "/a.mp4?access_key=private", "/a.mp4#secret", "/installer.apk",
            "/text.php?path=a.mp4", "javascript:void(0)")) assertNull(link, page(joy, row(link)))
        val poster = """<meta property="og:image" content="https://other.invalid/picture.png">"""
        val data = checkNotNull(page(joy, variant(720), poster)?.direct)
        assertEquals("", data.text("thumbnail"))
    }

    @Test fun cimaReadsOnlyTheChosenMirrorAndUsesItsArticleMetadataAsAFallback() = runBlocking {
        val body = """<div class="movieSection"><div id="mpbreadcrumbs"><a>Series</a><a>Flor</a></div>
            <div class="poster"><img src="/fallback.jpg" data-src="/art/flower.webp"></div></div>""" +
            servers(button(yt, "YouTube"), button(ok, "OK", "aria-selected=true"), button("42"))
        val doc = checkNotNull(page(chapter, body))
        val calls = mutableListOf<String>()
        val data = checkNotNull(NativeEmbed.resolve(doc, true) { target, restricted ->
            assertTrue(restricted)
            assertEquals(EmbedService.SOCIAL, target.service)
            calls += target.url
            reply("first")
        })
        assertEquals(listOf(ok), calls)
        assertEquals("Flor", data.text("title"))
        assertEquals("https://live.cima4u.tv/art/flower.webp", data.text("thumbnail"))
        assertEquals(chapter, data.text("webpage_url"))
        val original = checkNotNull(resolver.normalize(chapter, data, "native-embed", 0))
        val choice = original.formats.first { !it.audio }.forClip(original.clip)
        val replacement = checkNotNull(page(chapter, body.replace("123456", "333333")))
        val changed = checkNotNull(NativeEmbed.resolve(replacement, false) { _, _ ->
            reply("next").put("title", "Título original").put("thumbnail", "https://cdn.example.org/card.jpg")
        })
        assertEquals("Título original", changed.text("title"))
        assertEquals("https://cdn.example.org/card.jpg", changed.text("thumbnail"))
        assertNull(resolver.normalize(chapter, changed, "native-embed", 0)?.nativePlan(choice, false))
    }

    @Test fun onePublicOkDestinationCanBeNamedWithoutExposingEveryMirror() {
        val okRow = button(ok, "OK")
        val other = button(yt)
        val item = checkNotNull(page(movie, servers(other, okRow, okRow, button("12"))))
        assertEquals(ok, item.players.single().url)
        val active = checkNotNull(page(movie, servers(button(yt, attr = "class=active"), okRow)))
        assertEquals(EmbedService.YOUTUBE, active.players.single().service)
        val file = checkNotNull(page(movie, servers(button("/files/flower.mp4", "360p")))?.direct)
        assertEquals(360, file.getJSONArray("formats").items().single().getInt("height"))
        for (rows in listOf(servers(button("1234", "OK")), servers(button("/server.php?id=1234")),
            servers(other, button(ok)), servers(button(ok, "OK"), button(ok.replace("123456", "123457"), "OK")),
            servers(button(yt, attr = "class=active"), button(ok, attr = "class=active")),
            servers(button("https://bit.ly/unknown.mp4")), servers(button("https://foreign.invalid/movie.mp4")),
            servers(button("https://ok.ru/video/123456?token=private")),
            servers(button("https://other.invalid/movie.mp4", attr = "class=active"), okRow),
            servers(button("https://ok.ru.evil.invalid/video/123456", "OK")),
            servers(button("/files/one.mp4"), button("/files/two.mp4"))
        )) assertNull(rows, page(movie, rows))
    }

    @Test fun delegatedAlbumsPreserveSparseIndicesAndExactChildIdentities() = runBlocking {
        val doc = checkNotNull(page(movie, servers(button(ok))))
        suspend fun resolve(first: String, index: Int): Media {
            val data = checkNotNull(NativeEmbed.resolve(doc, false) { _, _ ->
                JSONObject().put("entries", JSONArray().put(reply(first)).put(reply("third").put("playlist_index", 3)))
            })
            return checkNotNull(resolver.normalize(movie, data, "native-embed", index))
        }
        val all = resolve("first", 0)
        assertEquals(listOf(1, 3), all.parts.map { it.clip.itemIndex })
        assertTrue(all.parts.all { it.clip.pageSource.startsWith("native-manual-") })
        assertNotEquals(all.parts.first().clip.pageSource, all.parts.last().clip.pageSource)
        val choice = all.parts.first().formats.first { !it.audio }.forClip(all.parts.first().clip)
        assertNotNull(resolve("first", 1).nativePlan(choice, false))
        assertNull(resolve("second", 1).nativePlan(choice, false))
        assertNull(resolve("first", 3).nativePlan(choice, false))
    }

    @Test fun singleManifestsArePassedToTheNativeReaderWithoutGuessingTheHeight() {
        for ((suffix, protocol) in listOf("m3u8" to "m3u8_native", "mpd" to "dash")) {
            val data = checkNotNull(page(joy, row("/files/stream.$suffix"))?.direct)
            val record = data.getJSONArray("formats").items().single()
            assertEquals(protocol, record.text("protocol"))
            assertEquals("mp4", record.text("ext"))
            assertFalse(record.has("height"))
        }
    }

    @Test fun restrictionsOrOtherCanonicalAddressesStopBeforeAnyProviderIsRead() {
        for ((url, buttons) in listOf(joy to variant(720), movie to servers(button(ok)))) {
            for (flag in listOf("data-download-disabled=true", "data-login-required=true", "data-paywall=true",
                "data-allow-download=false", "data-age-gate=true", "class=download-countdown")) {
                assertThrows(ProtectedMedia::class.java) { page(url, "<section $flag>$buttons</section>") }
            }
            assertNull(page(url, buttons, """<meta property="og:url" content="$url-other">"""))
            assertNull(NativeEmbed.inspect(url, """<link rel="canonical" href="$url-other">$buttons"""))
        }
    }
}
