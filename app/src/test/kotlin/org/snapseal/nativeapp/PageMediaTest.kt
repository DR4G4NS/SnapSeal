package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PageMediaTest {
    @Test fun explicitHttpAndSignInBarriersAreTerminalButMissingPagesAreNot() {
        for (status in listOf(401, 403, 429, 451)) {
            assertThrows(NativeHttpError::class.java) { PageMedia.checkStatus(status) }
        }
        for (status in listOf(200, 301, 404, 410, 503)) PageMedia.checkStatus(status)
        for (path in listOf("sign-in", "es/login/start", "PAYWALL", "verify-age/")) {
            assertThrows(ProtectedMedia::class.java) { PageMedia.checkRedirect("https://example.org/$path") }
        }
        PageMedia.checkRedirect("https://example.org/articles/login-tips?topic=login")
    }

    @Test fun onlyTheSelectedPublicationCanAuthorizeOrDenyItsMedia() {
        val page = "https://example.org/posts/one"
        val html = """
            <aside><input type=password><audio controlslist="nodownload" src="/sidebar.mp3"></audio></aside>
            <section class="related"><video src="/another.mp4" data-drm="true"></video></section>
            <div itemscope itemid="/posts/two">
                <meta itemprop="isAccessibleForFree" content="false"><video src="/two.mp4"></video>
            </div>
            <script type="application/ld+json">{"@graph":[
                {"@type":"VideoObject","url":"/posts/two","contentUrl":"/two.mp4","isAccessibleForFree":false},
                {"@type":"VideoObject","url":"/posts/one","contentUrl":"/one.mp4","isAccessibleForFree":true}
            ]}</script>"""
        assertEquals("https://example.org/one.mp4", PageMedia.parse(html, page).single().url)
        assertThrows(ProtectedMedia::class.java) {
            PageMedia.parse(html.replace("itemid=\"/posts/two\"", "itemid=\"/posts/one\""), page)
        }
        assertThrows(ProtectedMedia::class.java) {
            PageMedia.parse(html.replace("ForFree\":true", "ForFree\":false"), page)
        }
        assertTrue(PageMedia.parse("<main>Processing</main>", page).isEmpty())
    }

    @Test fun bandcampFallbackCannotSelectAPrivateNeighborOrAnUnrelatedSingleton() {
        val page = "https://group.bandcamp.com/track/one"
        val visible = """{"title_link":"/track/one","file":{"mp3-128":"https://cdn.example/one.mp3"}}"""
        val other = """{"title_link":"/track/two","streaming":0,"file":{"mp3-128":"https://cdn.example/two.mp3"}}"""
        fun html(rows: String) = """<div data-tralbum='{"trackinfo":[$rows]}'></div>"""
        assertEquals("https://cdn.example/one.mp3", PageMedia.parse(html("$other,$visible"), page).single().url)
        assertTrue(PageMedia.parse(html(other), page).isEmpty())
        assertThrows(ProtectedMedia::class.java) { PageMedia.parse(html(other.replace("two", "one")), page) }
    }

    @Test fun ignoresIframesSessionsAndImageTrackers() {
        val page = "https://public.example/posts/422"
        val sources = PageMedia.parse("""
            <title>Vista pública</title>
            <meta property="og:image" content="https://img.example/cover.png">
            <meta property="og:video" content="https://example.org/embed/42">
            <video src="/movie.mp4"></video>
            <video src="http://insecure.example/file.mp4"></video>
            <audio src="/music.aac?access_token=private"></audio>
            <audio><source src="/comedy.ogg" type="audio/ogg"></audio>
            <video src="https://public.example/movie.mp4"></video>
            <iframe src="https://evil.example/code.apk"></iframe>
            <script type="application/ld+json">
            {"@graph":[{"@type":"VideoObject","name":"Uno","contentUrl":"https://cdn.example/index.m3u8"}]}
            </script>
        """.trimIndent(), page)
        assertEquals(listOf("https://public.example/movie.mp4", "https://public.example/comedy.ogg",
            "https://cdn.example/index.m3u8"), sources.map { it.url })
        assertEquals("Vista pública", sources.first().title)
        assertEquals("https://img.example/cover.png", sources.first().image)
        assertEquals("Uno", sources.last().title)
    }

    @Test fun aPublicPlayerIdentifiesOnlyTheSelectedTrack() {
        val track = """<div data-tralbum='{"artist":"Banda","trackinfo":[{"title_link":"/track/two","title":"Dos","file":{"mp3-128":"https://cdn.example/play2"}},{"title_link":"/track/one","title":"Uno","file":{"mp3-128":"https://cdn.example/play1"}}]}'></div>"""
        val item = PageMedia.parse(track, "https://group.bandcamp.com/track/one").single()
        assertEquals("https://cdn.example/play1", item.url)
        assertEquals("Banda", item.author)
        assertTrue(PageMedia.parse(track, "https://example.org/track/one").isEmpty())
    }

    @Test fun publicAudioTrackUsesTheDirectMusicFile() {
        val audio = JSONObject().put("format_id", "1").put("ext", "mp3").put("acodec", "mp3")
            .put("url", "https://music.example/song.mp3")
        val hls = JSONObject().put("format_id", "0").put("ext", "mp4")
            .put("url", "https://music.example/player.m3u8")
        val song = JSONObject().put("extractor", "PalcoMP3:song").put("formats", JSONArray().put(hls).put(audio))
        val parsed = Metadata.read(song, "https://www.palcomp3.com.br/example/song/", true)
        assertTrue(parsed.formats.all { it.audio })
        assertEquals("1", parsed.formats.first().selector)
        assertEquals("https://music.example/song.mp3", parsed.streams.single().url)
    }

    @Test fun threadsSelectsTheRequestedPublicPostAndSkipsReplies() {
        fun post(user: String, code: String, host: String) = JSONObject().apply {
            put("code", code); put("media_type", 2)
            put("user", JSONObject().put("username", user))
            put("caption", JSONObject().put("text", "Mi publicación"))
            put("video_versions", JSONArray()
                .put(JSONObject().put("url", "https://$host/$user-small.mp4").put("width", 240))
                .put(JSONObject().put("url", "https://$host/$user.mp4").put("width", 720)))
        }
        val data = JSONArray().put(post("otra", "Correcto", "public.fbcdn.net"))
            .put(post("maria", "Incorrecto", "public.fbcdn.net"))
            .put(post("maria", "Correcto", "video.cdninstagram.com"))
        val html = """<script type="application/json">{"require":$data}</script>"""
        val url = "https://www.threads.com/@maria/post/Correcto/"
        val selected = PageMedia.parse(html, url).single()
        assertEquals("https://video.cdninstagram.com/maria.mp4", selected.url)
        assertEquals("Mi publicación", selected.title)
        assertEquals("@maria", selected.author)
        assertTrue(PageMedia.parse(html.replace("video.cdninstagram.com","evil.example"), url).isEmpty())
        assertTrue(PageMedia.parse(html, url.replace("maria", "nadie")).isEmpty())
        assertTrue(PageMedia.parse(html, "https://other.example/@maria/post/Correcto/").isEmpty())
    }

    @Test fun microdataAcceptsOnlyDirectPropertiesOfPublicMedia() {
        val html = """
            <meta itemprop="contentUrl" content="https://other.example/out.mp4">
            <div itemscope itemtype="https://schema.org/VideoObject">
              <meta itemprop="embedUrl" content="https://example.org/embed">
              <div itemscope itemtype="https://schema.org/Person">
                <span itemprop="name">Actor</span><a itemprop="contentUrl" href="/actor.mp4"></a>
              </div>
              <meta itemprop="contentUrl" content="https://cdn.example/source.mp4">
              <span itemprop="name">Película</span>
            </div>
            <section itemscope itemtype="http://schema.org/AudioObject">
              <a itemprop="contentUrl" href="/sound.mp3"></a>
            </section>
            <div itemscope itemtype="https://other.example/VideoObject">
              <a itemprop="contentUrl" href="/other.mp4"></a>
            </div>
        """
        val media = PageMedia.parse(html, "https://example.org/page")
        assertEquals(listOf("https://cdn.example/source.mp4", "https://example.org/sound.mp3"), media.map { it.url })
        assertEquals("Película", media.first().title)
        assertEquals("microdata-0", media.first().key)
    }

    @Test fun namedWixPlayerOnlyAcceptsTheDeclaredPublicAsset() {
        val html = """
            <wix-video data-video-info='{"videoId":"video_123","videoFormat":"mp4","qualities":[
              {"quality":"480p","url":"video/video_123/480p/mp4/file.mp4"},
              {"quality":"1080p","url":"video/video_123/1080p/mp4/file.mp4"},
              {"quality":"2160p","url":"https://evil.example/external.mp4"}]}'>
              <video aria-label="Vista previa"></video>
            </wix-video>
        """
        val page = "https://public.example/about"
        val media = PageMedia.parse(html, page).single()
        assertEquals("https://video.wixstatic.com/video/video_123/1080p/mp4/file.mp4", media.url)
        assertEquals("Vista previa", media.title)
        assertTrue(PageMedia.parse(html.replace("aria-label", "data-title"), page).isEmpty())
        assertTrue(PageMedia.parse(html.replace("/video_123/", "/other/"), page).isEmpty())
    }

    @Test fun silentCarouselKeepsIndicesAcrossGapsAndPersistence() {
        val url = "https://www.instagram.com/p/example/"
        val video = JSONObject().put("acodec", "none").put("vcodec", "avc1")
            .put("format_id", "0").put("ext", "mp4").put("url", "https://cdn.example/silent.mp4")
        val post = JSONObject().put("entries", JSONArray().put(video).put(JSONObject.NULL).put(video))
        val media = Metadata.post(post, url, true)
        assertEquals(2, media.parts.size)
        assertEquals(listOf(1, 3), media.parts.map { it.clip.itemIndex })
        assertEquals(2, media.parts.map { it.clip.identity }.distinct().size)
        val last = media.parts.last()
        assertEquals(last.clip.identity, decodeClip(last.clip.encodeClip()).identity)
        assertEquals(3, last.formats.single().playlistIndex)
        assertFalse(last.formats.single().audio)
        assertTrue(last.additional.isEmpty())
        assertTrue(last.formats.single().label.contains("Sin audio"))
        val task = Transfer(java.util.UUID.randomUUID().toString(), "Tercero", url,
            last.formats.single().copy(pageSource = "og"))
        assertEquals(task.format, Transfer.decode(task.encode()).format)
    }
}
