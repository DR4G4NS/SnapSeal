package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Public document shapes with synthetic publication IDs. */
class NativeInternationalStateTest {
    private val id = "XTU123example=="
    private val tudou = "https://play.tudou.com/v_show/id_$id.html"
    private val youku = "https://v.youku.com/v_show/id_$id.html"
    private val intl = "https://www.youku.tv/v/v_show/id_$id.html"
    private val iqId = "3xyc4567abc"
    private val iq = "https://www.iq.com/short/public-trailer-$iqId"
    private val photo = "https://m.ykimg.com/poster123"
    private val iqPhoto = "https://pic3.iqiyipic.com/show/cover.webp"
    private val file = "https://media.tudou.com/test/movie.mp4"
    private val master = "https://media.tudou.com/test/master.m3u8"

    private fun head(url: String) = """<title>News</title><link rel="canonical" href="$url">"""
    private fun extra(name: String = "Short movie") = """{"videoId":"$id","videoTitle":"$name",
        "videoImg":"$photo","videoPublishTime":"2024-01-03","duration":83.2,"allowDownload":true,
        "streamTypes":["mp4","hd"],"videoUpsStream":null}"""
    private fun state(url: String = tudou, one: String = extra(), two: String = one): String {
        val path = java.net.URI(url).rawPath
        return """<script>;window.__INITIAL_DATA__ = {"videoId":"$id",
            "config":{"url":"$path","playerConfig":{"vid":"$id"}},
            "data":{"data":{"data":{"extra":$one},"nodes":[{"extra":${extra("Other")}}]},
              "model":{"detail":{"data":{"data":{"extra":$two}}}}}};</script>"""
    }

    @Test fun theActivePlayerIsBoundToTheExactEditionAndNeverInferredFromStreamNames() = runBlocking {
        for (page in listOf(tudou, youku, intl)) {
            val body = head(page) + state(page)
            val request = page.replace("=", "%3D")
            val doc = checkNotNull(NativeEmbed.inspect(request, body))
            assertEquals("Short movie", doc.title)
            assertEquals(photo, doc.poster)
            assertNull(doc.direct)
            assertTrue(doc.players.isEmpty())
            val links = mutableListOf<String>()
            assertNull(NativeEmbed.resolve(doc, false, { links.addAll(it) }) { _, _ ->
                error("Names of streams must not trigger requests")
            })
            assertEquals(listOf(request), links)
            assertNull(NativeEmbed.inspect(page, state(page)))
            assertNull(NativeEmbed.inspect(page, body.replaceFirst("id_$id", "id_Unrelated123==")))
            assertNull(NativeEmbed.inspect(page, head(page) + state(page, two = extra("Wrong"))))
        }
    }

    @Test fun titlePosterAndVideoIdsMustAllDescribeThisPublication() {
        val html = head(tudou) + state()
        for ((key, newValue) in listOf(
                """"vid":"$id"""" to """"vid":"Wrong00001"""",
                """"videoId":"$id"""" to """"videoId":"Other00002"""",
                """"url":"/v_show""" to """"url":"/other""",
                """"videoTitle":"Short movie"""" to """"videoTitle":"" """,
                photo to "https://m.ykimg.com.example.test/cover.png",
                photo to "https://m.ykimg.com/private/cover.png",
                "2024-01-03" to "", "83.2" to "0")) {
            assertNull(key, NativeEmbed.inspect(tudou, html.replaceFirst(key, newValue)))
        }
        assertNull(NativeEmbed.inspect(tudou, head(tudou) + state().replace("window.", "other.")))
        assertNull(NativeEmbed.inspect(tudou, head(tudou) + state().replace("};", "}.map(x);")))
        assertNull(NativeEmbed.inspect(tudou, head(tudou) + "<aside>${state()}</aside>"))
    }

    @Test fun aLiteralIsNotAnInstructionAndCannotComeFromStringsOrFunctionBodies() {
        val statement = state().substringAfter("<script>").substringBefore("</script>")
        for (wrapped in listOf("/* $statement */", "// $statement\n", "const msg = '$statement';",
                "const msg = \u0060$statement\u0060;", "const obj = { get() { $statement } };",
                "if (ok) { $statement }", "run(() => { $statement });")) {
            assertNull(NativeEmbed.inspect(tudou, head(tudou) + "<script>$wrapped</script>"))
        }
        val prefixed = "<script>window.cfg = {\"value\":\"} ]\"}; /* cfg */ $statement</script>"
        assertNotNull(NativeEmbed.inspect(tudou, head(tudou) + prefixed))
        assertNull(NativeEmbed.inspect(tudou, head(tudou) + state() + state(one = extra("Another"))))
        assertNull(NativeEmbed.inspect(tudou, head(tudou) + state().replace("<script>", "<script src='/file.js'>")))
        assertThrows(NativeLimit::class.java) {
            NativeEmbed.inspect(tudou, head(tudou) + "<script>" + statement.repeat(5) + "</script>")
        }
    }

    @Test fun restrictionsInThePrimaryRecordRemainTerminalEvenWithAVisibleSource() {
        val audio = """<video src="$file"></video>"""
        for (flag in listOf(""""allowDownload":false""", """"needVip":true""", """"needLogin":1""",
                """"allowPlay":0""", """"has_drm":true""", """"requiresSubscription":true""")) {
            val blocked = extra().replace(""""allowDownload":true""", flag)
            assertThrows(flag, ProtectedMedia::class.java) {
                NativeEmbed.inspect(tudou, head(tudou) + state(two = blocked) + audio)
            }
        }
        val html = head(tudou) + state()
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(tudou, html + """<div data-download-disabled=true>$audio</div>""")
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(tudou, html + audio.replace("<video", "<video controlslist=nodownload"))
        }
    }

    private fun iqInfo() = """{"qipuIdStr":"$iqId","name":"Concert","schemaVideoImage":"$iqPhoto",
        "isoDuration":"PT2M31S","isoUploadDate":"2024-02-01","locUrl":"//www.iq.com/play/$iqId",
        "vipInfo":{},"tvId":42,"vid":"q123"}"""

    private fun iqState(one: String = iqInfo(), two: String = one) =
        """<script id="__NEXT_DATA__" type="application/json">{"query":{"id":"public-trailer-$iqId"},
            "props":{"initialState":{"play":{"curVideoInfo":$one,"videoInfo":$two,
              "similarPlayList":[{"name":"Related","contentUrl":"https://media.iq.com/other.mp4"}]}}}}</script>"""

    @Test fun aShortAndItsPlayAliasAreTheSameIqEpisodeButOtherEpisodesCannotSupplyIt() {
        val html = head(iq) + iqState()
        val doc = checkNotNull(NativeEmbed.inspect(iq, html))
        assertEquals(iq, doc.officialPlayer)
        assertEquals("Concert", doc.title)
        assertEquals(iqPhoto, doc.poster)
        assertNull(doc.direct)
        for (body in listOf(iqState().replaceFirst(iqId,"3xyc4567zzz"), iqState().replace("curVideoInfo","other"),
                iqState(two = iqInfo().replace("q123", "q999")), iqState(one = iqInfo().replace("www.iq.com","example.org")),
                iqState(two = iqInfo().replace(iqId,"3xyc4567zzz")), iqState() + iqState())) {
            assertNull(NativeEmbed.inspect(iq, head(iq) + body))
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(iq, html.replace(""""vipInfo":{}""", """"vipInfo":{"vipOnly":true}"""))
        }
    }

    @Test fun relativePostersUseTheSelectedSchemeAndBadArtworkCannotOverrideAValidCard() {
        val relative = iqState().replace(iqPhoto, iqPhoto.removePrefix("https:"))
        val doc = checkNotNull(NativeEmbed.inspect(iq, head(iq) + relative))
        assertEquals(iqPhoto, doc.poster)
        val schema = """<script type="application/ld+json">{"@type":"VideoObject","name":"Concert",
            "url":"$iq","uploadDate":"2024-02-01","thumbnailUrl":["$iqPhoto"]}</script>"""
        for (wrong in listOf("https://example.org/other.webp", "///pic3.iqiyipic.com/show/cover.webp",
                "$iqPhoto?token=sample", "http://pic3.iqiyipic.com/show/cover.webp", "")) {
            val header = head(iq) + iqState().replace(iqPhoto, wrong)
            assertNull(NativeEmbed.inspect(iq, header))
            val card = checkNotNull(NativeEmbed.inspect(iq, header + schema))
            assertEquals(iq, card.officialPlayer)
            assertEquals(iqPhoto, card.poster)
            assertNull(card.direct)
            assertNull(NativeEmbed.inspect(iq, header.replaceFirst(iqId, "3xyc4567zz1") + schema))
        }
    }

    private fun publication(source: String = file) = """<script type="application/ld+json">
        {"@type":"WebPage","url":"$tudou","mainEntity":{"@type":["VideoObject","CreativeWork"],
         "identifier":"$id","name":"Short movie","thumbnailUrl":"$photo","uploadDate":"2024-01-03",
         "contentUrl":"$source","encodingFormat":"video/mp4","height":720,
         "encoding":[{"@type":"VideoObject","contentUrl":"$master","encodingFormat":"application/x-mpegURL"}]}}
        </script>"""

    @Test fun aMatchingAuthorizedPublicationCanProvideProgressiveAndManifestFormats() {
        val page = checkNotNull(NativeEmbed.inspect(tudou, head(tudou) + state() + publication()))
        val info = checkNotNull(page.direct)
        val rows = info.getJSONArray("formats").items()
        assertEquals(listOf(file, master), rows.map { it.text("url") })
        assertEquals(listOf("https", "m3u8_native"), rows.map { it.text("protocol") })
        assertEquals(720, rows.first().getInt("height"))
        assertEquals(83, info.getInt("duration"))
        assertEquals(tudou, info.text("webpage_url"))
        assertNotNull(info.manualEmbedId())
        assertEquals("", page.officialPlayer)
        val blocked = publication().replace(""""identifier":"$id"""", """"identifier":"other"""")
        assertNull(NativeEmbed.inspect(tudou, head(tudou) + state() + blocked))
        val implicit = checkNotNull(NativeEmbed.inspect(tudou, head(tudou) + publication()))
        assertNull(implicit.direct)
        assertEquals(tudou, implicit.officialPlayer)
    }

    @Test fun anOfficialDirectDownloadActionKeepsItsOwnIdentity() {
        val action = """<script type="application/ld+json">{"@type":"VideoObject","url":"$tudou",
            "name":"Movie","potentialAction":{"@type":"DownloadAction","object":"$tudou",
              "target":{"@type":"EntryPoint","urlTemplate":"$file"}}}</script>"""
        val response = checkNotNull(NativeEmbed.inspect(tudou, head(tudou) + action)?.direct)
        assertEquals(file, response.getJSONArray("formats").items().single().text("url"))
        for (html in listOf(action.replace("DownloadAction", "WatchAction"),
                action.replace(""""object":"$tudou"""",""""object":"$youku""""),
                action.replace(file, "$file?target=other"), action.replace(file, "$file?signature=x"))) {
            assertNull(NativeEmbed.inspect(tudou, head(tudou) + html))
        }
    }

    @Test fun unrelatedPlayersAndOffsiteAssetsAreNotAlternatives() {
        val base = head(tudou) + state()
        val tag = """<video data-video-id="$id"><source src="$file" type="video/mp4" res="480"></video>"""
        assertEquals(480, NativeEmbed.inspect(tudou, base + tag)?.direct?.getJSONArray("formats")
            ?.items()?.single()?.getInt("height"))
        for (fragment in listOf("<aside>$tag</aside>", "<div hidden>$tag</div>", tag.replace(id,"Unrelated123"),
                tag.replace("media.tudou.com","media.tudou.com.invalid"), tag.replace(file, "$file?auth=x"),
                tag.replace("video/mp4","application/dash+xml"), tag.replace("movie.mp4","preview/other.mp4"),
                tag.replace("movie.mp4","%2Fother.mp4"), tag.replace(file, "https://media.youku.com/test/movie.mp4"))) {
            assertNull(fragment, NativeEmbed.inspect(tudou, base + fragment)?.direct)
        }
        assertNull(NativeEmbed.inspect(tudou, base + tag + tag))
    }

    @Test fun regionalAliasesAndPublicPlayerOffersNeverCrossEditions() = runBlocking {
        val page = checkNotNull(NativeEmbed.inspect(tudou, head(tudou) + state()))
        assertTrue(page.page.accepts("$tudou?showid=abc123def456"))
        for (url in listOf(youku, intl, "$tudou?showid=short", "$tudou?video=another",
                "$tudou#other", "$tudou?showid=abc123def456&showid=abc123def456",
                tudou.replace("play.", "www.m."), intl.replace("www.", "www.m."),
                iq.replace("www.","www.m."), "$iq?target=other")) {
            assertFalse(url, page.page.accepts(url))
        }
        for (fake in listOf(page.copy(officialPlayer = youku), page.copy(title = ""),
                page.copy(poster = "https://media.example.org/cover.jpg"),
                page.copy(page = page.page.copy(key = "different")))) {
            assertNull(NativeEmbed.resolve(fake, false, { error("Unverified player") }) { _, _ -> error("Unexpected") })
        }
    }
}
