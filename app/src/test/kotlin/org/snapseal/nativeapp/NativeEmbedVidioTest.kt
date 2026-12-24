package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** All publications are synthetic and run entirely offline. */
class NativeEmbedVidioTest {
    private val id = "735229"
    private val watch = "https://www.vidio.com/watch/$id-botanical"
    private val frame = watch.replace("/watch/", "/embed/")
    private val article = "https://www.bola.com/video/893352/greenhouse"
    private val file = "https://media.vidio.com/public/botanical.mp4"
    private val other = "https://media.vidio.com/public/another.mp4"
    private val page = requireNotNull(embedArticle(watch))
    private val target = requireNotNull(embedTarget(watch))
    private val video = """<video data-video-id="$id" src="$file" height="720"></video>"""
    private val offered = """<script type="application/ld+json">{"@type":"VideoObject",
        "name":"Invernadero","embedUrl":"$frame","contentUrl":"$watch"}</script>"""

    private fun parse(html: String, keep: Boolean = true) = embeddedPage(page, html, keep)
    private fun result(html: String) = requireNotNull(NativeEmbedVidio.reply(requireNotNull(parse(html))))
    private fun rows(data: JSONObject) = data.getJSONArray("formats").items()
    private fun outer() = requireNotNull(NativeEmbed.inspect(article,
        """<iframe src="$frame?autoplay=true"></iframe>$offered"""))

    @Test fun aWatchUrlInContentUrlIsOnlyAPublicationEvenIfItAppearsTwice() = runBlocking {
        val doc = requireNotNull(parse(offered + offered))
        assertNull(doc.direct)
        assertTrue(doc.players.isEmpty())
        assertNull(parse(offered, false))
        val suggestions = mutableListOf<String>()
        assertNull(NativeEmbed.resolve(doc, false, { suggestions.addAll(it) }) { _, _ ->
            error("A verified public player is not fetched again")
        })
        assertEquals(listOf(watch), suggestions)
        suggestions.clear()
        assertNull(NativeEmbed.resolve(outer(), false, { suggestions.addAll(it) }) { destination, _ ->
            assertEquals(target, destination)
            NativeEmbedVidio.reply(doc)
        })
        assertEquals(listOf(watch), suggestions)
    }

    @Test fun preservesPublicHtmlRenditionsAndIgnoresOtherPlayersOrPrivateLinks() {
        val body = """<section class="recommendations"><video src="$other"></video></section>
            <main data-video-id="$id"><video>
               <source src="$file" type="video/mp4" label="720p">
               <source src="$file" type="video/mp4">
               <source data-src="https://media.example.org/public/main.m3u8" type="application/vnd.apple.mpegurl">
               <source src="https://media.vidio.com/public/index.mpd" type="application/dash+xml">
               <source src="https://media.vidio.com/public/preview.mp4">
               <source src="https://media.vidio.com/public/other.mp4?target=elsewhere">
               <source src="https://media.vidio.com/public/private.mp4?signature=demo">
               <source src="$other" type="image/jpeg">
               <source src="$watch">
            </video><section data-video-id="111111"><video src="$other"></video></section></main>"""
        val files = rows(result(body))
        assertEquals(listOf("https", "m3u8_native", "dash"), files.map { it.text("protocol") })
        assertEquals(720, files.first().getInt("height"))
        assertEquals(file, files.first().text("url"))
        assertTrue(files.all { it.text("ext") == "mp4" })
        assertEquals(3, files.map { it.text("format_id") }.distinct().size)
    }

    @Test fun explicitlyAuthorizedSchemaUsesTheSelectedVideoAndFirstPartyFilesOnly() {
        val schema = """<script type="application/ld+json">{"@type":"WebPage","url":"$watch",
            "mainEntity":{"@type":"VideoObject","url":"$watch","embedUrl":"$frame",
                "name":"Jardín","duration":"PT2M7S","thumbnailUrl":"https://media.vidio.com/public/pic.jpg",
                "allowDownload":true,"encoding":[
                    {"contentUrl":"$file","height":720,"encodingFormat":"video/mp4"},
                    {"contentUrl":"$other","url":"https://www.vidio.com/watch/999999"},
                    {"contentUrl":"https://vidio.com.example.org/foreign.mp4"},
                    {"contentUrl":"$frame"}],
                "potentialAction":{"@type":"WatchAction","target":"$other"}},
            "recommendations":[{"@type":"VideoObject","contentUrl":"$other"}]}</script>"""
        val reply = result(schema)
        assertEquals(file, rows(reply).single().text("url"))
        assertEquals("Jardín", reply.text("title"))
        assertEquals(127, reply.getInt("duration"))
        assertEquals("https://media.vidio.com/public/pic.jpg", reply.text("thumbnail"))
        val playback = schema.replace("allowDownload", "allowWatch")
        assertTrue(rows(result(playback)).isEmpty())
        val action = playback.replace("WatchAction", "DownloadAction")
        assertEquals(other, rows(result(action)).single().text("url"))
    }

    @Test fun noGenericShellWrongIdentifierOrAmbiguousVideoCanBeOffered() {
        val canonical = """<link rel="canonical" href="$watch">"""
        for (body in listOf("<title>Vidio</title>", canonical + "<div>Empty</div>",
            """<iframe src="https://example.org/other"></iframe>""",
            video.replace(id, "777777"), video + video,
            offered.replace(frame, frame.replace(id, "999999")),
            offered.replace(watch, watch.replace(id, "999999")),
            offered + offered.replace("Invernadero", "Otro vídeo"),
            """<div hidden>$video</div>""",
            """<div class="sidebar">$video</div>""",
            canonical.replace(id, "999999") + video)) assertNull(body, parse(body))
        assertNotNull(parse("""<div id="player"></div>"""))
        assertTrue(rows(result(offered + """<main data-live="true">$video</main>""")).isEmpty())
    }

    @Test fun aVerifiedBolaFramePreservesTheArticleButKeepsItsOwnQueueIdentity() = runBlocking {
        val body = outer()
        assertEquals(target, body.players.single())
        val response = result(video)
        val key = response.manualEmbedId()
        assertNotNull(key)
        val embedded = requireNotNull(NativeEmbed.resolve(body, false) { link, _ ->
            assertEquals(target, link)
            response
        })
        assertEquals(article, embedded.text("webpage_url"))
        assertEquals(watch, embedded.text("official_player"))
        assertEquals(key, embedded.manualEmbedId())
        val media = requireNotNull(NativeResolver(false, false).normalize(article, embedded, "native-embed", 0))
        assertEquals(key, media.clip.pageSource)
        assertEquals(file, media.nativePlan(media.formats.single(), false)?.primary?.source?.url)
        val otherPage = requireNotNull(embedArticle(watch.replace(id, "926682")))
        val another = requireNotNull(embeddedPage(otherPage, video.replace(id, "926682"), false))
        assertNotEquals(key, another.direct?.manualEmbedId())
    }

    @Test fun emptyOrMismatchedProviderResponsesCannotTriggerPlayerSuggestions() = runBlocking {
        val replies = listOf<JSONObject?>(null, JSONObject().put("formats", JSONArray()),
            result(offered).put("official_player", frame), result(offered).put("id", "999999"),
            result(video).put("webpage_url", article), result(video).put("extractor", "Other"),
            result(video).put("entries", JSONArray()),
            result(video).apply { rows(this).single().put("url", other) },
            result(video).apply { rows(this).single().put("protocol", "dash") })
        for (reply in replies) {
            val suggestions = mutableListOf<String>()
            assertNull(NativeEmbed.resolve(outer(), false, { suggestions.addAll(it) }) { _, _ -> reply })
            assertTrue(suggestions.isEmpty())
        }
    }

    @Test fun restrictionsAreTerminalEvenWhenTheDocumentHasAVisibleFile() {
        for (body in listOf(
            """<section data-download-enabled="false">$video</section>""",
            """<main data-download-disabled="true">$video</main>""",
            """<div data-requires-login="true">$video</div>""",
            """<main data-requires-subscription="true">$video</main>""",
            video.replace("<video ", """<video controlslist="nodownload" """),
            video.replace("<video ", """<video data-drm="protected" """),
            offered.replace(""""name":""", """"isPremium":true,"name":""") + video,
            offered.replace(""""name":""", """"isDownloadable":false,"name":""") + video)) {
            assertThrows(ProtectedMedia::class.java) { parse(body) }
        }
    }

    @Test fun onlyCleanUnambiguousPublicWatchOrEmbedRoutesCanBeRequested() = runBlocking {
        for (address in listOf("$watch?id=999999", "$frame?video_id=999999", "$frame?id=$id&id=$id",
            "$watch?redirect=another", "$frame?token=demo", "$watch?authkey=demo",
            "$watch?access_token=demo", "$frame?signature=demo",
            watch.replace("vidio.com", "vidio.com.example.org"), watch.replace("/watch/", "/watch%2F"))) {
            assertNull(address, embedArticle(address))
            assertNull(address, embedTarget(address))
        }
        var count = 0
        val shared = requireNotNull(embedArticle("$watch?source=site&autoplay=true"))
        val data = NativeEmbedVidio.read(shared, true) { address, limit, headers, allowed ->
            count++
            assertEquals(watch, address)
            assertTrue(limit in 1..4_000_000)
            assertEquals(setOf("Accept", "Accept-Language"), headers.keys)
            assertTrue(allowed(frame))
            assertFalse(allowed(article))
            assertFalse(allowed(watch.replace(id, "999999")))
            assertThrows(ProtectedMedia::class.java) { allowed("https://www.vidio.com/login") }
            offered
        }
        assertEquals(1, count)
        assertEquals(watch, requireNotNull(data).officialPlayer)
    }

    @Test fun denialMissingPageRateLimitAndIoFailureNeverCauseRetries() = runBlocking {
        for (status in listOf(401, 403, 451, 404, 410, 429, 500, 503, 0)) {
            var attempts = 0
            val problem = if (status == 0) IOException("Offline") else NativeHttpError(status)
            val attempt = runCatching {
                NativeEmbedVidio.read(page, true) { _, _, _, _ -> attempts++; throw problem }
            }
            assertEquals(1, attempts)
            when (status) {
                401, 403, 451 -> assertTrue(attempt.exceptionOrNull() is ProtectedMedia)
                404, 410 -> assertTrue(attempt.isSuccess && attempt.getOrNull() == null)
                else -> assertSame(problem, attempt.exceptionOrNull())
            }
        }
    }
}
