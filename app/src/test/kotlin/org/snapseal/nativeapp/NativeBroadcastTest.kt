package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeBroadcastTest {
    private val vimeo = "https://vimeo.com/12345678"
    private val twitch = "https://www.twitch.tv/videos/123456"
    private val clip = "https://clips.twitch.tv/PublicExample"
    private val post = "https://www.reddit.com/r/demo/comments/abc123/title/"
    private val vimeoFile = "https://vod.vimeocdn.com/media/720p.mp4"
    private val twitchFile = "https://clips.twitchcdn.net/sample/public.mp4"
    private val redditFile = "https://v.redd.it/abcdef/public.mp4"

    private fun html(url: String, body: String = "", json: String = "", head: String = "") =
        """<html><head>
            <link rel="canonical" href="$url">
            <meta property="og:url" content="$url">
            <meta property="og:type" content="video.other">
            <meta property="og:title" content="Prueba &amp; muestra">
            $head
            <script type="application/ld+json">$json</script>
        </head><body>$body</body></html>"""

    private fun checkDenied(url: String, document: String) {
        assertThrows(ProtectedMedia::class.java) { NativeBroadcast.inspect(url, document) }
    }

    @Test fun officialPlayerDropsTrackingAndRejectsSecretOrUnrelatedRoutes() {
        val pairs = listOf(
            "https://player.twitch.tv/?video=v123456&parent=other.example" to twitch,
            "https://m.twitch.tv/Creator/clip/PublicExample" to clip,
            "https://clips.twitch.tv/embed?clip=PublicExample&autoplay=true" to clip,
            "https://www.twitch.tv/Creator?lang=pt" to "https://www.twitch.tv/creator",
            "https://player.vimeo.com/video/12345678" to vimeo,
            "https://vimeo.com/channels/example/12345678/" to vimeo,
            "https://vimeo.com/groups/example/videos/12345678" to vimeo,
            "https://redd.it/abc123" to "https://www.reddit.com/comments/abc123/",
            "$post?utm_source=share" to "https://www.reddit.com/comments/abc123/"
        )
        for ((url, official) in pairs) {
            assertTrue(url, NativeBroadcast.supports(url))
            assertEquals(official, NativeBroadcast.officialPlayer(url))
        }
        for (invalid in listOf("https://vimeo.com.example/12345678", "https://www.twitch.tv/directory",
            "http://vimeo.com/12345678", "https://user@vimeo.com/12345678", "https://vimeo.com:8443/12345678",
            "$vimeo?h=secret", "$vimeo/otherid", "$clip?access_token=private", "https://clips.twitch.tv/embed",
            "https://player.twitch.tv/?channel=creator&video=123456", "https://www.reddit.com/r/demo/",
            "$post/othercomment", "https://v.redd.it/abc123/DASH_720.mp4", "https://www.twitch.tv/videos/1%2F2")) {
            assertFalse(invalid, NativeBroadcast.supports(invalid))
            assertNull(NativeBroadcast.officialPlayer(invalid))
        }
    }

    @Test fun vodMetadataAndDirectPlaybackHintsAreNotDownloadActions() {
        val data = """{"@graph":[{"@type":"VideoObject","embedUrl":"https://player.twitch.tv/?video=v123456",
            "uploadDate":"2020-06-18T09:00:00Z","duration":"PT4H46M48S",
            "interactionStatistic":[{"interactionType":"https://schema.org/WatchAction","userInteractionCount":91}],
            "contentUrl":"$twitchFile","thumbnailUrl":["https://static-cdn.jtvnw.net/content/cover.jpg"],
            "author":{"name":"Canal"}}]}"""
        val fixture = html(twitch, """<main data-video-id="123456">
            <video src="$twitchFile"></video><a href="$twitchFile" download>Guardar</a>
            <script>window.data = {"download":"$twitchFile"}</script></main>""", data)
        val result = NativeBroadcast.inspect(twitch, fixture)!!
        assertEquals("Prueba & muestra", result.text("title"))
        assertEquals("Canal", result.text("uploader"))
        assertEquals("20200618", result.text("upload_date"))
        assertEquals(17208, result.optInt("duration"))
        assertEquals(91L, result.optLong("view_count"))
        assertEquals(twitch, result.text("official_player"))
        assertTrue(result.text("thumbnail").startsWith("https://static-cdn.jtvnw.net/"))
        assertNull(NativeBroadcast.downloadable(result))
    }

    @Test fun liveChannelNeedsAnExplicitCurrentBroadcastAndNeverBecomesAFile() {
        val channel = "https://www.twitch.tv/creator"
        val live = """{"@type":"VideoObject","url":"$channel","publication":{"isLiveBroadcast":true}}"""
        val current = NativeBroadcast.inspect(channel, html(channel, json = live))!!
        assertTrue(current.getBoolean("is_live"))
        assertEquals(0, current.optInt("duration"))
        assertNull(NativeBroadcast.downloadable(current))
        val ended = live.replace("true", """true,"endDate":"2020-02-02T00:00:00Z"""")
        assertFalse(NativeBroadcast.inspect(channel, html(channel, json = ended))!!.getBoolean("is_live"))
    }

    @Test fun exactVimeoDownloadControlExcludesSourceHiddenAndUnrelatedLinks() {
        val page = html(vimeo, """
            <main data-video-id="12345678">
                <video src="https://vod.vimeocdn.com/playback.mp4"></video>
                <a download data-height="720" data-width="1280" href="$vimeoFile">720p</a>
                <a download href="$vimeoFile">Misma pista</a>
                <a download href="https://vod.vimeocdn.com/master.mp4" data-quality="source">Original</a>
                <a download href="https://vod.vimeocdn.com/main.mp4" aria-label="Archivo fuente">Alta calidad</a>
                <a download href="https://vod.vimeocdn.com/master-2.mp4" data-is-source="true">Guardar</a>
                <a download href="https://other.example/not-needed.mp4">Otro sitio</a>
                <a download href="https://vod.vimeocdn.com/private.mp4?token=test">Privado</a>
                <aside><a download href="https://vod.vimeocdn.com/rec.mp4">Sugerencia</a></aside>
                <div hidden><a download href="https://vod.vimeocdn.com/hidden.mp4">Oculto</a></div>
                <section data-video-id="54321"><a download href="https://vod.vimeocdn.com/other.mp4">Otro</a></section>
            </main>""")
        val result = NativeBroadcast.downloadable(NativeBroadcast.inspect(vimeo, page))!!
        val file = result.getJSONArray("formats").items().single()
        assertEquals(vimeoFile, file.text("url"))
        assertEquals("mp4", file.text("ext"))
        assertEquals("https", file.text("protocol"))
        assertEquals(720, file.optInt("height"))
        assertEquals(1280, file.optInt("width"))
        assertNull(NativeBroadcast.downloadable(
            NativeBroadcast.inspect("https://player.vimeo.com/video/12345678", page)))
    }

    @Test fun clipsRequireAnActionForTheChosenClip() {
        val allowed = html(clip, """<article data-clip-id="PublicExample">
            <button data-download-url="$twitchFile">Download</button>
            <section data-clip-id="OtherClip"><a download href="https://clips.twitchcdn.net/other.mp4">Otra</a></section>
            </article>""")
        val details = NativeBroadcast.inspect(clip, allowed)!!
        assertEquals(twitchFile, details.optJSONArray("formats").items().single().text("url"))
        val noAction = html(clip, """<video data-clip-id="PublicExample" src="$twitchFile"></video>""")
        assertNull(NativeBroadcast.downloadable(NativeBroadcast.inspect(clip, noAction)))
        assertNull(NativeBroadcast.inspect(clip, html("https://clips.twitch.tv/AnotherClip")))
    }

    @Test fun redditBindsHostedMediaToThePostAndIgnoresCommentsAndText() {
        val page = """
            <main><shreddit-post id="t3_abc123" post-title="Post" author="Canal" post-type="hosted:video">
                <a download href="$redditFile">Guardar</a>
                <shreddit-comment><a download href="https://v.redd.it/other/comment.mp4"></a></shreddit-comment>
                <div slot="text-body"><a download href="https://v.redd.it/other/body.mp4"></a></div>
                <a download href="https://example.com/foreign.mp4"></a>
            </shreddit-post>
            <shreddit-post id="t3_others"><a download href="https://v.redd.it/other/next.mp4"></a></shreddit-post></main>"""
        val item = NativeBroadcast.inspect(post, page)!!
        assertEquals("Post", item.text("title"))
        assertEquals("Canal", item.text("uploader"))
        assertEquals(redditFile, item.getJSONArray("formats").items().single().text("url"))
        checkDenied(post, page.replace("post-title=", "nsfw post-title="))
        assertNull(NativeBroadcast.inspect(post, page.replace("t3_abc123", "t3_else")))
    }

    @Test fun hostedPlayerMetadataDoesNotGrantDownloadPermission() {
        val page = """<shreddit-post id="t3_abc123" post-title="Vídeo">
            <shreddit-player src="$redditFile" duration="65" poster="https://i.redd.it/cover.jpg">
                <source src="$redditFile" type="video/mp4">
            </shreddit-player>
        </shreddit-post>"""
        val details = NativeBroadcast.inspect(post, page)!!
        assertEquals(65, details.optInt("duration"))
        assertEquals("https://i.redd.it/cover.jpg", details.text("thumbnail"))
        assertEquals("https://www.reddit.com/comments/abc123/", details.text("official_player"))
        assertNull(NativeBroadcast.downloadable(details))
    }

    @Test fun linkedStructuredActionsCannotOverrideAnotherIdentityOrPolicy() {
        val schema = JSONObject().put("@type", "VideoObject").put("url", vimeo).put("identifier", "12345678")
            .put("potentialAction", JSONObject().put("@type", "DownloadAction")
                .put("target", JSONObject().put("urlTemplate", vimeoFile)))
        val record = NativeBroadcast.inspect(vimeo, html(vimeo, json = schema.toString()))!!
        assertEquals(vimeoFile, record.getJSONArray("formats").items().single().text("url"))
        val mismatch = schema.put("url", "https://vimeo.com/54321")
        assertNull(NativeBroadcast.downloadable(NativeBroadcast.inspect(vimeo, html(vimeo, json = mismatch.toString()))))
        schema.put("url", vimeo).put("drm", "protected")
        checkDenied(vimeo, html(vimeo, json = schema.toString()))
        schema.remove("drm")
        schema.put("isAccessibleForFree", false)
        checkDenied(vimeo, html(vimeo, json = schema.toString()))
    }

    @Test fun verificationOrDeniedControlsAreTerminalEvenWithPublicMetadata() {
        val link = """<a href="$vimeoFile" download>Descargar</a>"""
        for (body in listOf("""<div id="challenge-stage">Verificación</div>""",
            """<main><form><input type="hidden" name="challenge"/></form></main>""",
            """<main data-video-id="12345678"><video controlslist="nofullscreen nodownload"></video>$link</main>""",
            """<main data-download-enabled="false"><article data-video-id="12345678">$link</article></main>""",
            """<main data-video-id="12345678" data-drm="protected">$link</main>""",
            """<main data-video-id="12345678"><button data-testid="download" disabled>Descarga</button></main>""",
            """<main><form><input type="password"></form></main>""")) {
            checkDenied(vimeo, html(vimeo, body))
        }
    }

    @Test fun transportIsBoundToThePostAndNeverUsesCredentialsOrRetries() = runBlocking {
        var count = 0
        val result = NativeBroadcast.read("$post?utm_source=share") { url, limit, headers, allow ->
            count++
            assertEquals(post, url)
            assertTrue(limit in 1..3_000_000)
            assertEquals(setOf("Accept", "Accept-Language"), headers.keys)
            assertTrue(allow("https://www.reddit.com/comments/abc123/"))
            assertFalse(allow("https://www.reddit.com/comments/xyz456/"))
            assertFalse(allow("https://evil.example/comments/abc123/"))
            assertThrows(ProtectedMedia::class.java) { allow("https://www.reddit.com/login/") }
            html(post)
        }
        assertEquals(1, count)
        assertNull(NativeBroadcast.downloadable(result))
        for (status in listOf(401, 403, 451, 404, 410, 429)) {
            var calls = 0
            val response = runCatching {
                NativeBroadcast.read(twitch) { _, _, _, _ -> calls++; throw NativeHttpError(status) }
            }
            when (status) {
                404, 410 -> assertTrue(response.isSuccess && response.getOrNull() == null)
                429 -> assertEquals(status, (response.exceptionOrNull() as NativeHttpError).status)
                else -> assertTrue(response.exceptionOrNull() is ProtectedMedia)
            }
            assertEquals(1, calls)
        }
    }
}
