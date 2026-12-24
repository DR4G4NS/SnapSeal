package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** All declarations refer to synthetic publications. No transport is involved. */
class NativeOpenMusicCollectionTest {
    private val album = "https://www.deezer.com/album/57"
    private val list = "https://tidal.com/browse/playlist/demo-list"
    private val spotify = "https://open.spotify.com/playlist/0123456789ABCDEFGHIJKL"
    private val anghami = "https://play.anghami.com/playlist/618"

    private fun origin(url: String) = requireNotNull(NativeOpenMusic.link(url))
    private fun json(value: String) = """<script type="application/ld+json">$value</script>"""
    private fun html(url: String, body: String) = """
        <link rel="canonical" href="$url">
        <meta property="og:title" content="Colección">
        $body"""
    private fun card(url: String, body: String) =
        requireNotNull(openMusicPage(origin(url), html(url, body)))

    @Test fun deezerUsesOnlyTheAlbumsOwnRowsAndKeepsPositionAfterAPrivateTrack() {
        val rows = json("""{"@graph":[
            {"@type":"MusicAlbum","url":"$album","name":"Flor","byArtist":{"name":"Coro"},
            "track":{"@type":"ItemList","itemListElement":[
            {"@type":"ListItem","position":3,"item":{"@type":"MusicRecording","url":"/es/track/303?utm_source=demo",
            "duration":"PT2M11S","name":"Luna","byArtist":[{"name":"A"},{"name":"B"}]}},
            {"@type":"ListItem","position":2,"item":{"isPrivate":true,"name":"Oculta","url":"/track/202"}},
            {"@type":"ListItem","position":1,"url":"/track/101","name":"Inicio"}]}},
            {"@type":"MusicAlbum","url":"/album/88","track":[{"url":"/track/888"}]}]}""")
        val page = card(album, rows + """<meta property="music:song" content="/track/202">""")
        assertEquals("Flor", page.title)
        assertEquals("Coro", page.artist)
        assertEquals(listOf(1, 3), page.tracks.map { it.position })
        assertEquals(listOf("Inicio", "Luna"), page.tracks.map { it.title })
        assertEquals(listOf("101", "303"), page.tracks.map { it.origin.id })
        assertEquals("https://www.deezer.com/es/track/303", page.tracks.last().origin.url)
        assertEquals("A, B", page.tracks.last().artist)
        assertEquals(131, page.tracks.last().seconds)
        assertNull(page.downloadDocument())
        assertNull(page.preview)
    }

    @Test fun tidalAcceptsDeclaredRepeatedTracksButNeverConflictingPositionsOrHosts() {
        val page = card(list, json("""{"@type":"WebPage","url":"$list","mainEntity":{
            "@type":"MusicPlaylist","track":[
            {"position":1,"item":"https://listen.tidal.com/album/56/track/302"},
            {"position":2,"item":{"url":"/track/303","@id":"/track/304"}},
            {"position":3,"item":"/track/302"},
            {"position":4,"url":"/track/305"},
            {"position":4,"url":"/track/306"},
            {"position":5,"url":"https://www.deezer.com/track/307"},
            {"position":6,"url":"/track/308","name":"Noche","duration":138}]}}"""))
        assertEquals(listOf("302", "302", "308"), page.tracks.map { it.origin.id })
        assertEquals(listOf(1, 3, 6), page.tracks.map { it.position })
        assertEquals(138, page.tracks.last().seconds)
    }

    @Test fun spotifyOpenGraphAllowsOnlyPublicSongPermalinksAndKeepsTheOfficialPlayer() {
        val song = "https://open.spotify.com/track/1234567890ABCDEFGHIJKL"
        val widget = spotify.replace(".com/", ".com/embed/")
        val body = """
            <meta property="music:song" content="$song?si=sample">
            <meta property="music:song" content="$song?access_token=invalid">
            <meta property="music:song" content="https://spotify.link/short">
            <meta property="music:song" content="https://www.deezer.com/track/23">
            <meta property="music:song" content="$spotify">
            <meta name="twitter:player" content="$widget?autoplay=true">
            <meta property="og:audio" content="https://p.scdn.co/mp3-preview/0123456789abcdefghijkl">
            <aside><a href="$song">Suggestion</a></aside>"""
        val page = card(spotify, body)
        assertEquals(widget, page.player)
        assertEquals(song, page.tracks.single().origin.url)
        assertEquals("", page.tracks.single().title)
        assertEquals(1, page.tracks.single().position)
        assertNull(page.preview)
        assertNull(page.downloadDocument())
    }

    @Test fun anghamiListsCanOpenDifferentPublicationTypesButNeverQueueACollection() {
        val page = card(anghami, json("""{"@type":"ItemList","@id":"$anghami","itemListElement":[
            {"@type":"MusicRecording","url":"/song/11","name":"Intro"},
            {"@type":"VideoObject","url":"/video/12","contentUrl":"https://media.anghami.com/public/test.mp4","canDownload":true},
            {"@type":"PodcastEpisode","url":"/episode/13"},
            {"url":"/playlist/14"},{"url":"/album/15"},{"url":"/embed/song/16"}]}"""))
        assertEquals(listOf("song", "video", "episode"), page.tracks.map { it.origin.kind })
        assertTrue(page.downloads.isEmpty())
        assertNull(page.downloadDocument())
        var requests = 0
        assertThrows(NativeOpenMusicOnly::class.java) {
            runBlocking { NativeOpenMusic.extract(anghami) { requests++; page } }
        }
        assertEquals(0, requests)
    }

    @Test fun recommendationsAndConflictingPublicationIdsCannotBecomeARow() {
        val related = json("""[{"@type":"ItemList","itemListElement":[{"url":"/track/99"}]},
            {"@type":"ItemList","@id":"$album#recommendations","itemListElement":[{"url":"/track/100"}]},
            {"@type":"MusicAlbum","url":"/album/123","track":[{"url":"/track/101"}]},
            {"@type":"MusicAlbum","url":"$album","@id":"/album/123","track":[{"url":"/track/111"}]}]""")
        val page = card(album, related + """<a href="/track/22">Song</a>""")
        assertTrue(page.tracks.isEmpty())
        assertEquals("Colección", page.title)
        assertNull(openMusicPage(origin(album), html("$album/other", related)))
        assertNull(openMusicPage(origin(album), related))
    }

    @Test fun hiddenOrUnsafeRowsAreNeverReintroducedFromOtherDeclarations() {
        val owner = json("""{"@type":"MusicAlbum","url":"$album","track":[
            {"url":"/track/17","subscriptionRequired":true},
            {"url":"/track/18","canDownload":false},
            {"url":"/track/19","drm":true},
            {"url":"/track/20","isAccessibleForFree":false},
            {"url":"/track/21?session=bad"},
            {"url":"//www.deezer.com/track/22"},
            {"url":"http://www.deezer.com/track/23"},
            {"url":"https://www.deezer.com@fake.example/track/24"},
            {"url":"/track/25#internal"},{"url":"/track/26","position":-1},
            {"url":"/album/57/../57/track/27"}]}""")
        assertTrue(card(album, owner + """<meta property="music:song" content="/track/17">""").tracks.isEmpty())
    }

    @Test fun pageAndContainerBarriersStillEndTheWholeRead() {
        val rows = """{"@type":"MusicAlbum","url":"$album","track":[{"url":"/track/11"}]}"""
        for (value in listOf(
            json(rows.replace("\"track\":", "\"isAccessibleForFree\":false,\"track\":")),
            json(rows.replace("[{\"url\":\"/track/11\"}]", """{"downloadDisabled":true,"itemListElement":[]}""")),
            json(rows) + """<script>window.b={"requiresLogin":true};</script>""",
            json(rows) + """<input type="password">""",
            json("""{"isPrivate":true"""))) {
            assertThrows(ProtectedMedia::class.java) { card(album, value) }
        }
    }

    @Test fun duplicateCollectionsWithConflictingAuthoritiesAreNotMerged() {
        fun rows(id: Int) = json("""{"@type":"MusicAlbum","url":"$album","track":[{"url":"/track/$id"}]}""")
        assertEquals(1, card(album, rows(13) + rows(13)).tracks.size)
        val mixed = rows(13) + rows(14) + """<meta property="music:song" content="/track/25">"""
        assertTrue(card(album, mixed).tracks.isEmpty())
    }

    @Test fun aRestrictedReferenceCannotReappearThroughAnAliasOrAnOpenGraphRow() {
        val restriction = """{"@type":"MusicRecording","url":"https://deezer.com/fr/track/44","isPrivate":true}"""
        val owner = """{"@type":"MusicAlbum","url":"$album","track":[
            {"@id":"/track/44"},{"url":"/track/55"},
            {"position":3,"item":{"url":"/es/track/55","requiresLogin":true}},
            {"url":"/track/66"}]}"""
        val rows = card(album, json("""{"@graph":[$owner,$restriction]}""")).tracks
        assertEquals("66", rows.single().origin.id)
        assertEquals(4, rows.single().position)
        assertTrue(card(album, json(restriction) +
            """<meta property="music:song" content="/track/44">""").tracks.isEmpty())
    }

    @Test fun aTidalAlbumNeverUsesAnExplicitTrackOfAnotherAlbum() {
        val tidal = "https://tidal.com/browse/album/305"
        val rows = json("""{"@type":"MusicAlbum","url":"$tidal","track":[
            {"url":"/album/305/track/11"},{"url":"/browse/album/504/track/12"},{"url":"/track/13"}]}""")
        assertEquals(listOf("11", "13"), card(tidal, rows).tracks.map { it.origin.id })
    }

    @Test fun longListsAreBoundedWithoutConsultingTheProvider() {
        val data = (1..540).joinToString(",") { """{"url":"/track/$it"}""" }
        val tracks = card(album, json("""{"@type":"MusicAlbum","url":"$album","track":[$data]}""")).tracks
        assertEquals(500, tracks.size)
        assertEquals(500, tracks.last().position)
    }
}
