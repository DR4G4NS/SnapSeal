package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** The route shapes come from the local catalog. All replies and files are synthetic. */
class NativeOpenMusicAnghamiTest {
    private val video = "https://play.anghami.com/video/1307374051"
    private val episode = "https://play.anghami.com/episode/94161992"
    private val song = "https://play.anghami.com/song/223344"
    private val film = "https://media.anghami.com/files/film.mp4"
    private val track = "https://media.anghami.com/files/recording.mp3"
    private val widget = "https://play.anghami.com/embed/video/1307374051"

    private fun origin(url: String) = requireNotNull(NativeOpenMusic.link(url))
    private fun html(url: String, extra: String) = """
        <link rel="canonical" href="$url">
        <meta property="og:title" content="Flower">
        <meta name="author" content="Creator">
        $extra"""
    private fun json(record: JSONObject) = """<script type="application/ld+json">$record</script>"""
    private fun card(url: String, body: String) = requireNotNull(openMusicPage(origin(url), html(url, body)))
    private fun movie() = JSONObject().put("@type", "VideoObject").put("url", video)
        .put("name", "Flower").put("duration", "PT2M").put("contentUrl", film)
        .put("allowDownload", true).put("height", 720)

    @Test fun recognizesTheTwoCatalogExamplesAndRejectsUnsafeDestinations() {
        for (url in listOf(video, episode, song)) {
            assertEquals(OpenMusicService.ANGHAMI, origin(url).service)
            assertTrue(NativeProviders.skipGeneric(URI(url)))
            assertTrue(origin(url).identifies(origin("$url?utm_source=test")))
        }
        for (url in listOf("https://play.anghami.com/home", "https://example.anghami.com/video/123",
            "https://play.anghami.com:444/video/123", "https://play.anghami.com/episode/zero",
            "https://play.anghami.com/login", "$video?access_token=secret", "$song/private",
            "https://play.anghami.com/video/123%2F456", "https://play.anghami.com.evil.example/video/12")) {
            assertNull(url, NativeOpenMusic.link(url))
        }
        assertThrows(ProtectedMedia::class.java) { NativeOpenMusic.follow(origin(video), episode) }
        assertThrows(ProtectedMedia::class.java) { NativeOpenMusic.follow(origin(video), video + "0") }
        assertNull(openMusicPage(origin(video), html(video + "0", json(movie()))))
    }

    @Test fun anOfficialPlayerWithNoPublicFileRemainsACard() = runBlocking {
        val body = """<meta name="twitter:player" content="$widget?autoplay=1">
            <meta property="og:video" content="$film"><video src="$film"></video>"""
        val page = card(video, body)
        assertEquals(widget, page.player)
        assertNull(page.preview)
        assertNull(page.downloadDocument())
        assertNull(card(video, body.replace(widget, widget + "0")).player)
        assertNull(card(video, body.replace(widget, "https://example.org/embed/video/1307374051")).player)
        val result = runCatching { NativeOpenMusic.extract(video) { page } }
        assertTrue(result.exceptionOrNull() is NativeOpenMusicOnly)
    }

    @Test fun sameVerifiedVideoDrivesPlaybackAndQueueWithoutFetchingAnyFiles() = runBlocking {
        var reads = 0
        val doc = NativeOpenMusic.extract(video) { requested ->
            reads++
            openMusicPage(requested, html(video, json(movie())))
        }
        assertEquals(1, reads)
        assertEquals(120, doc.getInt("duration"))
        assertEquals("Creator", doc.text("uploader"))
        val media = requireNotNull(NativeResolver(false, false).normalize(video, doc, "native-public", 0))
        assertEquals("720p", media.variants.single().label)
        assertEquals(film, media.streams.single().url)
        val choice = media.formats.single()
        assertEquals("native-public", choice.pageSource)
        assertEquals(film, media.nativePlan(choice, false)?.primary?.source?.url)
        val wrong = runCatching { NativeOpenMusic.extract(song) { card(video, json(movie())) } }
        assertTrue(wrong.exceptionOrNull() is NativeOpenMusicOnly)
    }

    @Test fun podcastAndSongActionsMustBindToTheExactPublication() {
        val download = JSONObject().put("@type", "DownloadAction")
            .put("target", JSONObject().put("@type", "EntryPoint").put("url", track))
        val episodeInfo = JSONObject().put("@type", "PodcastEpisode").put("url", episode)
            .put("name", "Podcast").put("author", JSONObject().put("name", "Team"))
            .put("duration", "PT10M5S").put("potentialAction", download)
        val page = card(episode, json(episodeInfo))
        assertEquals("Team", page.artist)
        assertEquals(605, page.seconds)
        val media = Metadata.read(requireNotNull(page.downloadDocument()), episode, false)
        assertTrue(media.formats.single().audio)
        assertEquals(track, media.streams.single().url)
        val recording = JSONObject().put("@type", "MusicRecording").put("url", song)
            .put("byArtist", "Band").put("audio", JSONObject().put("@type", "AudioObject")
                .put("contentUrl", track).put("canDownload", true))
        assertEquals(track, card(song, json(recording)).downloads.single().url)
        assertNull(card(episode, json(recording)).downloadDocument())
        recording.getJSONObject("audio").put("url", song + "0")
        assertNull(card(song, json(recording)).downloadDocument())
    }

    @Test fun downloadsRequireAnExplicitActionAndNeverUseAPreviewOrAnUnrelatedSong() {
        val unmarked = movie().also { it.remove("allowDownload") }
        val unrelated = movie().put("url", video + "0")
        for (entry in listOf(unmarked, unrelated, movie().put("isPreview", true), movie().put("previewUrl", film),
            movie().put("name", "Film trailer"), movie().put("contentUrl", track),
            movie().put("contentUrl", film.replace("files", "preview")),
            movie().put("contentUrl", film.replace("anghami.com", "anghami.com.other.example")),
            movie().put("contentUrl", film.replace("https:", "http:")),
            movie().put("contentUrl", "$film?token=test"))) {
            assertNull(card(video, json(entry)).downloadDocument())
        }
        val partial = JSONObject().put("@type", "PodcastEpisode").put("url", episode).put("duration", "PT5M")
            .put("audio", JSONObject().put("@type", "AudioObject").put("duration", "PT30S")
                .put("canDownload", true).put("contentUrl", track))
        assertNull(card(episode, json(partial)).downloadDocument())
        val preview = """<meta property="og:audio" content="$track">"""
        assertNull(card(song, preview).downloadDocument())
        for (kind in listOf("album", "artist", "playlist", "podcast")) {
            val list = song.replace("/song/", "/$kind/")
            assertNull(card(list, json(movie()) + preview).downloadDocument())
        }
    }

    @Test fun scopedDownloadControlsRemainIndependentFromRecommendations() {
        val button = """<main data-video-id="1307374051">
            <a download href="$film" data-height="720">Film</a>
            <aside><a download href="https://media.anghami.com/files/related.mp4">Another</a></aside></main>"""
        val source = card(video, button).downloads.single()
        assertEquals(film, source.url)
        assertEquals(720, source.height)
        for (bad in listOf(button.replace("1307374051", "123456"), button.replace("download", "hidden"),
            button.replace("Film", "Preview"), button.replace("main data", "main hidden data"))) {
            assertNull(card(video, bad).downloadDocument())
        }
        assertThrows(ProtectedMedia::class.java) {
            card(video, button.replace("main data", "main data-download-disabled=true data"))
        }
    }

    @Test fun explicitRestrictionsStopEvenWhenTheFileLooksPublic() {
        for (barrier in listOf("""<input type="password">""", """<div data-age-gate="true"></div>""",
            """<video controlslist="nodownload"></video>""", """<h1>Verify your age</h1>""")) {
            assertThrows(ProtectedMedia::class.java) { card(video, barrier + json(movie())) }
        }
        for (entry in listOf(movie().put("isPrivate", true), movie().put("isDownloadable", false),
            movie().put("drm", "protected"), movie().put("requiresSubscription", true))) {
            assertThrows(ProtectedMedia::class.java) { card(video, json(entry)) }
        }
    }
}
