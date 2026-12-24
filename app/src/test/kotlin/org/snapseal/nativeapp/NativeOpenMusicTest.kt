package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Independent, deterministic documents. No audio, site accounts or network requests. */
class NativeOpenMusicTest {
    private val id = "0123456789ABCDEFabcdef"
    private val song = "https://www.shazam.com/song/9072/flower"
    private val deezer = "https://www.deezer.com/track/57"
    private val spotify = "https://open.spotify.com/track/$id"
    private val clip = "https://p.scdn.co/mp3-preview/0123456789abcdef0123456789abcdef"
    private val excerpt = "https://cdnt-preview.dzcdn.net/api/1/1/a/b/c/flower.mp3"
    private val sample = "https://audio-ssl.itunes.apple.com/itunes-assets/Audio123/flower.aac.ep.m4a"
    private val widget = "https://widget.deezer.com/widget/dark/track/57"
    private fun source(url: String) = checkNotNull(NativeOpenMusic.link(url))
    private fun html(url: String, audio: String = "", extra: String = "") = """
        <html><head>
        <link rel="canonical" href="$url"><meta property="og:url" content="$url">
        <meta property="og:type" content="music.song"><meta property="og:title" content="Flower &amp; Tree">
        <meta property="music:duration" content="123"><meta property="og:audio" content="$audio">
        $extra</head></html>
    """
    private fun card(url: String, audio: String = "", extra: String = "") =
        checkNotNull(openMusicPage(source(url), html(url, audio, extra)))

    @Test fun deezerPublishesThePageAsOgAudioAndASeparateTypedPreview() {
        val fields = """
            <meta property="music:preview_url:url" content="$excerpt">
            <meta property="music:preview_url:type" content="audio/mp3">
        """
        val local = "https://www.deezer.com/us/track/57"
        assertEquals(excerpt, card(deezer, local, fields).preview)
        assertEquals(excerpt, card(deezer, excerpt, fields.replace("audio/mp3", "audio/mpeg")).preview)
        assertEquals(excerpt, card(deezer, extra = fields).preview)
        assertNull(card(deezer, local).preview)
        assertNull(card(spotify, extra = fields).preview)
        assertNull(card(deezer, "https://www.deezer.com/track/58", fields).preview)
        assertNull(card(deezer, excerpt.replace("flower", "other"), fields).preview)
        assertNull(card(deezer, local, fields + fields.replace("flower", "other")).preview)
        assertNull(card(deezer, local, fields + fields.replace("audio/mp3", "video/mp4")).preview)
        assertNull(card(deezer, local, fields.replace("audio/mp3", "text/html")).preview)
        assertNull(card(deezer, local, fields.substringBefore("music:preview_url:type")).preview)
        assertNull(card(deezer, local, fields.replace("cdnt-preview.dzcdn.net", "audio.example.org")).preview)
        assertNull(card(deezer, local, fields.replace("flower.mp3", "full.m4a")).preview)
        assertNull(card(deezer, local, fields.replace("flower.mp3", "flower.mp3?token=hidden")).preview)
        assertNull(card(deezer, local, "<template>$fields</template>").preview)
        assertNull(openMusicPage(source(deezer), html(deezer, local)
            .replace("</html>", "<body>$fields</body></html>"))?.preview)
    }

    @Test fun acceptsOnlySupportedAddressShapesAndDropsShareTracking() {
        assertEquals(source(spotify), source("$spotify?si=shareId#context"))
        assertEquals("9072", source("https://www.shazam.com/es-es/track/9072/name").id)
        for (kind in listOf("track", "artist", "playlist", "album", "show", "episode")) {
            assertEquals(kind, source("https://www.deezer.com/br/$kind/9321").kind)
            assertEquals(kind, source("https://open.spotify.com/intl-es/$kind/$id").kind)
        }
        listOf("http://www.shazam.com/song/9072", "$deezer?access_token=no", "$spotify?sessionid=no",
            "https://user@open.spotify.com/track/$id", "https://www.deezer.com:8443/track/57",
            "https://open.spotify.com/track/a", "https://deezer.com.example.org/track/57",
            "https://open.spotify.com/playlist/../track/$id", "https://www.shazam.com/track/9072/a%2Fb",
            "https://spotify.link/login", "https://www.deezer.com/track/57/private").forEach {
            assertNull(it, NativeOpenMusic.link(it))
        }
    }

    @Test fun redirectsMayAddLocaleButNeverPickAnotherArtistOrAnotherHost() {
        val old = source(deezer)
        val localized = "https://www.deezer.com/es/track/57"
        assertTrue(old.identifies(NativeOpenMusic.follow(old, localized)))
        assertTrue(old.identifies(NativeOpenMusic.follow(source("https://link.deezer.com/s/Q123xyz"), localized)))
        assertTrue(source(spotify).identifies(NativeOpenMusic.follow(source("https://spotify.link/Q123xyz"), spotify)))
        for (other in listOf("$deezer" + "0", "https://www.deezer.com/show/57",
            "https://www.deezer.com/login", spotify, "https://example.org/track/57")) {
            assertThrows(ProtectedMedia::class.java) { NativeOpenMusic.follow(old, other) }
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeOpenMusic.follow(source("https://link.deezer.com/s/Q123xyz"), spotify)
        }
    }

    @Test fun metadataSeparatesFullSongLengthFromPreviewAndWidget() {
        val result = card(deezer, excerpt, """
            <meta name="twitter:player" content="$widget?autoplay=1">
            <meta name="twitter:description" content="Band">
        """)
        assertEquals("Flower & Tree", result.title)
        assertEquals("Band", result.artist)
        assertEquals(123, result.seconds)
        assertEquals(excerpt, result.preview)
        assertEquals(widget, result.player)
        val track = card(spotify, clip, """<meta property="og:description" content="Band · Album · Song · 2026">""")
        assertEquals("Band", track.artist)
        assertEquals(clip, track.preview)
        assertNull(track.player)
        assertNull(card(spotify).preview)
    }

    @Test fun playlistArtistShowAndAlbumDoNotBorrowAReferencedTrack() {
        for (kind in listOf("playlist", "album", "artist", "show", "episode")) {
            val page = card(spotify.replace("/track/", "/$kind/"), clip,
                """<meta name="twitter:player" content="https://open.spotify.com/embed/track/$id">""")
            assertEquals(0, page.seconds)
            assertNull(page.preview)
            assertNull(page.player)
        }
        val declared = spotify.replace("/track/", "/embed/track/")
        assertEquals(declared, card(spotify, extra = """<meta name="twitter:player" content="$declared">""").player)
    }

    @Test fun rejectsCampaignAndCanonicalConflictsWithoutNavigating() {
        assertNull(openMusicPage(source(song), html(song.replace("9072", "9073"), sample)))
        assertNull(openMusicPage(source(spotify), html(spotify, clip,
            """<link rel="canonical" href="https://example.org/track/$id">""")))
        assertNull(openMusicPage(source(spotify), """<meta property="og:title" content="Song">"""))
        assertNull(card(deezer, extra = """<meta name="twitter:player" content="${widget}8">""").player)
        assertNull(card(spotify, extra = """<meta property="og:audio" content="$excerpt">""").preview)
    }

    @Test fun recognizesOnlyASingleExplicitPreviewForTheSameService() {
        for (other in listOf(clip.replace("mp3-preview", "tracks"), clip.replace("p.scdn.co", "example.org"),
            "$clip?access_token=secret", "$clip?session=credential", clip.replace("https:", "http:"),
            "$clip#part", "$clip/../other", excerpt, sample)) assertNull(card(spotify, other).preview)
        assertNull(card(spotify, clip, """<meta property="og:audio" content="${clip}0">""").preview)
        assertNull(card(deezer, excerpt.replace("cdnt-preview", "media")).preview)
        assertEquals(clip, card(spotify, clip, """<meta property="og:audio:secure_url" content="$clip">""").preview)
    }

    @Test fun shazamRequiresExactCanonicalRecordingAndPerformerNotRecommendations() {
        val record = """<script type="application/ld+json">{"@type":"MusicRecording","url":"$song",
            "name":"Flower","byArtist":{"name":"Band"},"duration":"PT3M12S"}</script>"""
        val data = """{"title":"Flower","artistName":"Band","songId":"9072","streaming":{"preview":"$sample"}}"""
        fun preview(json: String): OpenMusicPage {
            val literal = JSONArray().put(1).put("a1:[\"$\",1,$json]")
            val script = "<script>self.__next_f.push($literal)</script>"
            val raw = html(song, extra = record + script).replace("music:duration", "ignored")
            return checkNotNull(openMusicPage(source(song), raw))
        }
        val chosen = preview(data)
        assertEquals(sample, chosen.preview)
        assertEquals("Flower", chosen.title)
        assertEquals("Band", chosen.artist)
        assertEquals(192, chosen.seconds)
        assertNull(preview(data.replace("Flower", "Another")).preview)
        assertNull(preview(data.replace("Band", "Another")).preview)
        assertNull(preview(data.replace("9072", "9073")).preview)
        assertNull(preview("""{"recommendations":[$data]}""").preview)
        assertNull(card(song, sample).preview)
    }

    @Test fun stopsAtLoginDrmAgeAndDownloadDenialsEvenWithOpenGraphAudio() {
        for (barrier in listOf("""<input type="password">""", """<div data-age-gate="true">""",
            """<audio controlslist="nodownload"></audio>""", """<title>Access denied</title>""",
            """<script type="application/ld+json">{"isAccessibleForFree":false}</script>""",
            """<script type="application/ld+json">{"requiresLogin":true}</script>""",
            """<script type="application/ld+json">{"drm":"widevine"}</script>""")) {
            assertThrows(ProtectedMedia::class.java) { card(spotify, clip, barrier) }
        }
    }

    @Test fun manualTidalLinksShowMetadataOnlyAcrossPublicRouteShapes() {
        val origin = "https://tidal.com/browse/track/57"
        val song = source(origin)
        assertEquals(OpenMusicService.TIDAL, song.service)
        for (url in listOf("https://listen.tidal.com/track/57", "https://www.tidal.com/track/57",
            "https://tidal.com/browse/album/123/track/57", "$origin?utm_source=share")) {
            assertTrue(song.identifies(source(url)))
        }
        val declared = """<script type="application/ld+json">{"@type":"MusicRecording",
            "name":"Flor","byArtist":"Banda","url":"https://tidal.com/track/57"}</script>
            <meta name="twitter:player" content="$widget">"""
        val details = card(origin, clip, declared)
        assertEquals("Flor", details.title)
        assertEquals("Banda", details.artist)
        assertEquals(123, details.seconds)
        assertNull(details.player)
        assertNull(details.preview)
        for (path in listOf("video/23", "artist/123", "album/241", "mix/demo_mix",
            "playlist/demo-list", "upload/test-upload")) {
            val value = card("https://tidal.com/browse/$path", excerpt)
            assertEquals(0, value.seconds)
            assertNull(value.player)
            assertNull(value.preview)
        }
        assertNull(NativeOpenMusic.link("https://tidal.com/"))
        assertNull(NativeOpenMusic.link("https://tidal.com.example.org/track/57"))
        assertNull(NativeOpenMusic.link("$origin?sessionid=private"))
        assertNull(openMusicPage(song, html("https://tidal.com/track/58")))
        assertThrows(ProtectedMedia::class.java) {
            card(origin, clip, """<input type="password">""")
        }
        assertThrows(NativeOpenMusicOnly::class.java) { runBlocking { NativeProviders.extract(origin) } }
    }

    @Test fun explicitShazamSampleCanUseM4aButSubjectNeverOverridesADifferentArtist() {
        val address = "https://audio-ssl.itunes.apple.com/itunes-assets/Audio123/flower.m4a"
        val record = """<script type="application/ld+json">{"@type":"MusicRecording","url":"$song",
            "name":"Flower","byArtist":"Band"}</script>"""
        fun reference(singer: String, label: String, target: String = address): String? {
            val doc = record + """<script type="application/json">{"title":"Flower","artist":"$singer",
                "songId":"9072","share":{"subject":"$label"},"streaming":{"preview":"$target"}}</script>"""
            return card(song, extra = doc).preview
        }
        assertEquals(address, reference("Band", ""))
        assertEquals(address, reference("", "Flower by Band"))
        assertEquals(address, reference("", "Flower de Band"))
        assertNull(reference("Another Band", "Flower - Band"))
        assertNull(reference("", "Flower by Band with Guest"))
        assertNull(reference("Band", "", address.replace("itunes-assets", "other")))
        assertNull(reference("Band", "", address.replace("apple.com", "example.org")))
        assertNull(reference("Band", "", address.replace(".m4a", ".mp4")))
    }

    @Test fun engineCannotTreatMusicCardsAsOriginalTransfers() {
        for (url in listOf(spotify, deezer, song, "https://spotify.link/Q123xyz")) {
            assertTrue(NativeProviders.skipGeneric(URI(url)))
            assertThrows(NativeOpenMusicOnly::class.java) { runBlocking { NativeProviders.extract(url) } }
        }
    }

    private class Response(
        private val bytes: ByteArray, private val mime: String = "audio/mpeg",
        private val size: Long = bytes.size.toLong(), private val range: String? = null
    ) : HttpsURLConnection(URI("https://example.org/preview").toURL()) {
        var closed = false
        override fun connect() = error("No network requests")
        override fun disconnect() { closed = true }
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun usingProxy() = false
        override fun getResponseCode() = if (range == null) 200 else 206
        override fun getContentType() = mime
        override fun getContentLengthLong() = size
        override fun getHeaderField(name: String?) = if (name == "Content-Range") range else null
        override fun getInputStream() = ByteArrayInputStream(bytes)
    }

    @Test fun previewReaderRejectsPartialOversizedAndDisguisedFilesAndClosesEveryResponse() {
        val bytes = "ID3.............".toByteArray()
        val track = source(spotify)
        for (reply in listOf(Response(bytes), Response(bytes, range = "bytes 0-15/16"))) {
            assertArrayEquals(bytes, runBlocking { NativeOpenMusicPreview.read(track, reply) })
            assertTrue(reply.closed)
        }
        for (reply in listOf(Response(bytes, "text/html"), Response(ByteArray(32)),
            Response(bytes, size = 2_400_001), Response(bytes, size = 20),
            Response(bytes, range = "bytes 0-15/32"))) {
            assertThrows(IOException::class.java) { runBlocking { NativeOpenMusicPreview.read(track, reply) } }
            assertTrue(reply.closed)
        }
        val guarded = Response("....ftypM4A ....pssh".toByteArray(), "audio/mp4")
        assertThrows(ProtectedMedia::class.java) {
            runBlocking { NativeOpenMusicPreview.read(source(song), guarded) }
        }
        assertTrue(guarded.closed)
    }
}
