package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Local HTML, inert JSON and a fake public transport. Nothing contacts a player. */
class NativeBroadcastPublicTest {
    private val id = "875312"
    private val watch = "https://vimeo.com/$id"
    private val frame = "https://player.vimeo.com/video/$id"
    private val clip = "https://clips.twitch.tv/FlowerTest"
    private val vod = "https://www.twitch.tv/videos/$id"
    private val first = "https://vod.vimeocdn.com/public/low.mp4"
    private val second = "https://vod.vimeocdn.com/public/high.mp4"
    private val flower = "https://clips.twitchcdn.net/public/flower.mp4"

    private fun config(permission: Boolean? = null, reverse: Boolean = false): String {
        val rows = listOf(
            """{"url":"$first","mime":"video/mp4","quality":"360p","width":640,"height":360,"filesize":12345}""",
            """{"url":"$second","quality":"720p","width":1280}""",
            """{"url":"https://vod.vimeocdn.com/public/master.mp4","is_source":true}""",
            """{"url":"https://vod.vimeocdn.com/public/edit.mp4","quality":"Original"}""",
            """{"url":"https://vod.vimeocdn.com/public/preview.mp4"}""",
            """{"url":"https://vod.vimeocdn.com/public/other.mp4?access_token=example"}""",
            """{"url":"https://vod.vimeocdn.com/public/other.mp4?target=demo"}""",
            """{"url":"https://vod.vimeocdn.com.example.org/public/fake.mp4"}""",
            """{"url":"https://vod.vimeocdn.com/public/poster.mp4","mime":"image/jpeg"}"""
        )
        val fields = permission?.let { ""","downloadEnabled":$it""" }.orEmpty()
        val media = (if (reverse) rows.reversed() else rows).joinToString(",")
        return """{"video":{"id":$id,"title":"Invernadero","duration":93,"owner":{"name":"Estudio"},
            "thumbnail_url":"https://i.vimeocdn.com/cover.jpg"$fields},
            "request":{"files":{"progressive":[$media]}}}"""
    }

    private fun html(source: String) = """<html><body>$source</body></html>"""
    private fun script(data: String) = """<script>window.playerConfig = $data;</script>"""
    private fun schema(data: String) = """<script type="application/ld+json">$data</script>"""
    private fun entry(url: String, html: String) =
        requireNotNull(NativeBroadcast.verified(url, NativeBroadcast.inspect(url, html)))
    private fun rows(data: JSONObject) = data.getJSONArray("formats").items()
    private fun control(link: String) = """<main data-video-id="$id"><a download href="$link">Guardar</a></main>"""

    @Test fun inlineConfigContributesMetadataWithoutGrantingDownloads() {
        val source = config()
        for (code in listOf(script(source), """<script>const playerConfig=$source;</script>""",
            """<script type="application/json">$source</script>""")) {
            val item = entry(watch, html(code))
            assertEquals("Invernadero", item.text("title"))
            assertEquals("Estudio", item.text("uploader"))
            assertEquals("https://i.vimeocdn.com/cover.jpg", item.text("thumbnail"))
            assertEquals(93, item.optInt("duration"))
            assertEquals(watch, item.text("official_player"))
            assertTrue(rows(item).isEmpty())
        }
        assertTrue(rows(entry(frame, html(script(config(true)) + control(first)))).isEmpty())
    }

    @Test fun aSingleAuthorizedRenditionEnrichesOnlyItsOwnFile() {
        val item = entry(watch, html(script(config()) + control(first)))
        val row = rows(item).single()
        assertEquals(first, row.text("url"))
        assertEquals(360, row.getInt("height"))
        assertEquals(640, row.getInt("width"))
        assertEquals(12345, row.getInt("filesize"))
        assertFalse(item.toString().contains(second))
        val other = control(first).replace(id, "847777")
        assertTrue(rows(entry(watch, html(script(config()) + other))).isEmpty())
    }

    @Test fun aPublicListingCanStandAloneWhenItsPlayerAddressIsUnusable() = runBlocking {
        val invalidFrame = "$frame?h=unusable"
        val canonical = """<link rel="canonical" href="$watch">"""
        val graph = """<meta property="og:url" content="$watch">"""
        val record = schema("""{"@type":"VideoObject","name":"Flor","url":"$watch","embedUrl":"$invalidFrame",
            "downloadEnabled":true,"contentUrl":"$first","potentialAction":{"@type":"DownloadAction","target":"$second"}}""")
        val listing = canonical + graph + record
        assertFalse(NativeBroadcast.supports(invalidFrame))
        val calls = mutableListOf<String>()
        val page = NativeBroadcast.read(watch) { url, _, _, _ ->
            calls.add(url)
            html(listing + control(first) + script(config(true)))
        }
        val result = requireNotNull(NativeBroadcast.verified(watch, page))
        assertEquals(listOf(watch), calls)
        assertEquals(watch, result.text("official_player"))
        assertFalse(result.toString().contains("unusable"))
        assertTrue(rows(result).isEmpty())
        for (rejected in listOf(graph + record, canonical + record,
            listing.replace(frame, frame.replace(id, "888888")),
            listing.replace("player.vimeo.com", "player.vimeo.com.example.org"),
            listing.replace(""""name":""", """"identifier":"888888","name":"""),
            listing.replace(""""url":"$watch"""", """"url":"https://vimeo.com/888888"""")))
            assertNull(NativeBroadcast.inspect(watch, html(rejected)))
        assertThrows(ProtectedMedia::class.java) {
            NativeBroadcast.inspect(watch, html(listing.replace("downloadEnabled", "isPrivate")))
        }
        Unit
    }

    @Test fun authorizedVariantsHaveStableIdsAndNoOriginalOrRestrictedUrls() {
        val results = listOf(false, true).map { reversed ->
            val files = rows(entry(watch, html(script(config(true, reversed)))))
            assertEquals(setOf(first, second), files.map { it.text("url") }.toSet())
            assertEquals(setOf(360, 720), files.map { it.getInt("height") }.toSet())
            assertEquals(2, files.map { it.text("format_id") }.distinct().size)
            files.associate { it.text("url") to it.text("format_id") }
        }
        assertEquals(results[0], results[1])
    }

    @Test fun onlyACompleteLocalObjectCanIdentifyTheRequestedPlayer() {
        val contents = config(true)
        val code = script(contents)
        for (unusable in listOf(script(contents.replace(id, "899999")),
            code + code, """<aside>$code</aside>""", """<div class="related">$code</div>""",
            """<script src="/another.js">window.playerConfig=$contents</script>""",
            """<script>window.playerConfig = read($contents);</script>""",
            """<script>window.playerConfig = $contents; next();</script>""",
            script(contents.dropLast(3)), """<script type="application/json">{"config_url":"/player"}</script>"""))
            assertNull(NativeBroadcast.inspect(watch, html(unusable)))
    }

    @Test fun selectedDownloadBlocksAreTerminalAtEveryRelevantLevel() {
        for (source in listOf(config(false),
            config(true).replace("""{"video":""", """{"isPrivate":true,"video":"""),
            config(true).replace("""{"files":""", """{"requiresLogin":true,"files":"""),
            config(true).replace("""{"progressive":""", """{"hasDrm":true,"progressive":"""),
            config(true).replace(""""width":640""", """"width":640,"contentProtection":"encrypted""""))) {
            assertThrows(ProtectedMedia::class.java) { NativeBroadcast.inspect(watch, html(script(source) + control(first))) }
        }
        val hidden = """<main data-video-id="$id" data-download-disabled="true"><a download href="$first"></a></main>"""
        assertThrows(ProtectedMedia::class.java) { NativeBroadcast.inspect(watch, html(script(config(true)) + hidden)) }
    }

    @Test fun structuredActionsRespectParentSubjectAndTargetAndIgnoreRecommendations() {
        val source = """{"@type":"WebPage","url":"$watch",
            "mainEntity":{"@type":["CreativeWork","https://schema.org/VideoObject"],"name":"Flor",
            "identifier":{"@type":"PropertyValue","value":"$id"},
            "potentialAction":[{"@type":"WatchAction","target":"$second"},
                {"@type":"DownloadAction","object":"https://vimeo.com/889999","target":"$second"},
                {"@type":"DownloadAction","actionStatus":"FailedActionStatus","target":"$second"},
                {"@type":"DownloadAction","target":[{"@type":"EntryPoint","urlTemplate":"$first",
                    "height":360},{"@type":"VideoObject","url":"$second"}]}]},
            "recommended":{"@type":"VideoObject","url":"$watch","name":"Otra","contentUrl":"$second"}}"""
        val file = rows(entry(watch, html(schema(source)))).single()
        assertEquals(first, file.text("url"))
        assertEquals(360, file.getInt("height"))
        assertNull(NativeBroadcast.inspect(watch, html(schema(source.replace(watch, "https://vimeo.com/777777")))))
        val restricted = source.replace(""""height":360""", """"height":360,"isAccessibleForFree":false""")
        assertThrows(ProtectedMedia::class.java) { NativeBroadcast.inspect(watch, html(schema(restricted))) }
    }

    @Test fun twitchClipAcceptsAnExplicitRenditionOnlyWithinItsOwnVideo() {
        val controls = """<main data-clip-slug="FlowerTest" data-download-enabled="true">
            <h1>Flor</h1><video><source src="$flower" label="720p" type="video/mp4"></video>
            <picture><source src="https://clips.twitchcdn.net/public/picture.mp4"></picture>
            <audio><source src="https://clips.twitchcdn.net/public/audio.mp4"></audio>
            <section class="related"><a download href="https://clips.twitchcdn.net/public/other.mp4"></a></section>
            <section data-clip-id="SecondFilm"><video src="https://clips.twitchcdn.net/public/next.mp4"></video></section>
            </main>"""
        val row = rows(entry(clip, html(controls))).single()
        assertEquals(flower, row.text("url"))
        assertEquals(720, row.getInt("height"))
        val withoutPermission = controls.replace("""data-download-enabled="true"""", "")
        assertTrue(rows(entry(clip, html(withoutPermission))).isEmpty())
    }

    @Test fun matchedEncodingsCannotTurnAWatchActionLiveStreamOrVodIntoAFile() {
        val clipObject = """{"@type":"VideoObject","name":"Flor","url":"$clip","allowDownload":true,
            "encoding":[{"contentUrl":"$flower","encodingFormat":"video/mp4","height":720},
            {"url":"https://clips.twitch.tv/AnotherFilm","contentUrl":"https://clips.twitchcdn.net/public/other.mp4"}],
            "potentialAction":{"@type":"WatchAction","target":"https://clips.twitchcdn.net/public/watch.mp4"}}"""
        assertEquals(flower, rows(entry(clip, schema(clipObject))).single().getString("url"))
        assertTrue(rows(entry(clip, schema(clipObject.replace("allowDownload", "allowWatch")))).isEmpty())
        val live = clipObject.replace(""""allowDownload":true""", """"allowDownload":true,"isLiveBroadcast":true""")
        assertTrue(rows(entry(clip, schema(live))).isEmpty())
        val recording = clipObject.replace(clip, vod).replace("WatchAction", "DownloadAction")
        assertTrue(rows(entry(vod, schema(recording))).isEmpty())
    }

    @Test fun aForgedProviderResultCannotBeReboundToAnotherFile() {
        fun valid() = entry(watch, html(script(config(true))))
        for ((key, value) in listOf("url" to "https://foreign.example.org/file.mp4",
            "url" to "https://vod.vimeocdn.com/preview.mp4", "protocol" to "dash", "ext" to "webm")) {
            val document = valid()
            rows(document).first().put(key, value)
            assertNull(NativeBroadcast.verified(watch, document))
        }
        assertNull(NativeBroadcast.verified(watch, valid().put("formats", JSONArray().put("wrong"))))
    }

    @Test fun noConfigFetchOrTransportRetryFollowsThePublicPage() = runBlocking {
        var requested = 0
        val data = NativeBroadcast.read(watch) { url, _, headers, accept ->
            requested++
            assertEquals(watch, url)
            assertEquals(setOf("Accept", "Accept-Language"), headers.keys)
            assertFalse(accept(frame))
            assertFalse(accept("https://vimeo.com/888888"))
            assertThrows(ProtectedMedia::class.java) { accept("https://vimeo.com/login") }
            html(script(config()) + """<main data-config-url="/player-config"></main>""")
        }
        assertTrue(rows(requireNotNull(data)).isEmpty())
        assertEquals(1, requested)
        for (error in listOf(NativeHttpError(503), NativeHttpError(429), IOException("offline"))) {
            var calls = 0
            val result = runCatching { NativeBroadcast.read(watch) { _, _, _, _ -> calls++; throw error } }
            assertSame(error, result.exceptionOrNull())
            assertEquals(1, calls)
        }
    }
}
