package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Public metadata and invented URLs only. No clip is fetched. */
class NativeOpenMusicRecordingTest {
    private val song = "https://www.shazam.com/song/57/sky"
    private val deezer = "https://www.deezer.com/track/57"
    private val excerpt = "https://audio-ssl.itunes.apple.com/itunes-assets/Audio123/demo.m4a"
    private val mp3 = "https://cdnt-preview.dzcdn.net/api/1/sky.mp3"
    private val stream = """{"title":"Sky","artistName":"Duo","songId":"57","streaming":{"preview":"$excerpt"}}"""
    private val row = """{"@type":"MusicRecording","url":"$song","name":"Sky","byArtist":"Duo"}"""

    private fun ld(raw: String) = """<script type="application/ld+json">$raw</script>"""
    private fun literal(raw: String) = """<script type="application/json">$raw</script>"""
    private fun packet(raw: String) = "self.__next_f.push(" + JSONArray().put(1).put("a1:[$raw]\n") + ");"
    private fun page(url: String, data: String, body: String = "") = """
        <html><head><link rel="canonical" href="$url">
        <meta property="og:type" content="music.song"><meta property="og:title" content="Card">
        $data</head><body>$body</body></html>
    """
    private fun card(head: String, body: String = "", url: String = song) =
        checkNotNull(openMusicPage(checkNotNull(NativeOpenMusic.link(url)), page(url, head, body)))

    @Test fun typedRecordingAndExactDuplicatesShareOnePreviewWithoutFetchingTheAsset(): Unit = runBlocking {
        val recording = """{"@type":["Thing","https://schema.org/MusicRecording"],"@id":"/es/song/57/sky#music",
            "name":"Sky","duration":"PT2M3S","byArtist":{"name":"Duo"}}"""
        val duplicate = """{"duration":"PT2M3S","byArtist":{"name":"Duo"},"name":"Sky",
            "@id":"/es/song/57/sky#music","@type":["Thing","https://schema.org/MusicRecording"]}"""
        val graph = ld("""{"@graph":[$recording,$duplicate]}""")
        val source = checkNotNull(NativeOpenMusic.link(song))
        var count = 0
        val result = checkNotNull(NativeOpenMusic.read(source) { url, _, _, _ ->
            assertEquals(song, url)
            count++
            page(url, graph, "<script>${packet(stream)}</script>")
        })
        assertEquals(1, count)
        assertEquals("Sky", result.title)
        assertEquals(123, result.seconds)
        assertEquals("Duo", result.artist)
        assertEquals(excerpt, result.preview)
        assertNull(result.player)
        assertTrue(result.downloads.isEmpty())
    }

    @Test fun onlyTheMainEntityOfTheIdentifiedWebPageCanInheritASong() {
        val child = row.replace(""""url":"$song"""", """"@id":"#music"""")
        fun main(type: String, url: String) =
            ld("""{"@type":"$type","url":"$url","mainEntity":$child}""") + literal(stream)
        assertEquals(excerpt, card(main("WebPage", song)).preview)
        for (type in listOf("ItemList", "MusicPlaylist", "Article", "MusicAlbum"))
            assertNull(card(main(type, song)).preview)
        assertNull(card(main("WebPage", "https://www.shazam.com/song/58/sky")).preview)
        assertNull(card(ld(child) + literal(stream)).preview)
        val canonical = child.dropLast(1) + ""","mainEntityOfPage":{"url":"/song/57","@id":"$song#page"}}"""
        assertEquals(excerpt, card(ld(canonical) + literal(stream)).preview)
        assertNull(card(ld(canonical.replace("/song/57\"", "/song/58\"")) + literal(stream)).preview)
    }

    @Test fun conflictingIdsParentsOrDeclarationsCannotSelectASample() {
        val other = song.replace("/57/", "/58/")
        val records = listOf(
            ld(row.dropLast(1) + ""","@id":"$other#track"}"""),
            ld(row.dropLast(1) + ""","mainEntityOfPage":"//www.shazam.com/song/57"}"""),
            ld(row.dropLast(1) + ""","@id":"https://www.shazam.com.example.org/song/57"}"""),
            ld("""{"@type":"WebPage","url":"$other","mainEntity":$row}"""),
            ld(row) + ld(row.replace("Duo", "Orchestra"))
        )
        for (data in records) {
            val result = card(data + literal(stream))
            assertEquals("Card", result.title)
            assertNull(result.preview)
        }
    }

    @Test fun performerConflictsExternalScriptsAndCodeSuffixesCannotSupplyASample() {
        val data = ld(row)
        assertEquals(excerpt, card(data, literal(stream)).preview)
        val different = stream.dropLast(1) + ""","artist":"Different"}"""
        val scripts = listOf(
            literal(different),
            literal("$stream || {}"),
            """<script>${packet(stream)}extra()</script>""",
            """<script type="text/plain">$stream</script>""",
            """<script src="https://example.org/inert.js">$stream</script>""",
            "<template>${literal(stream)}</template>", "<aside>${literal(stream)}</aside>",
            "<div data-recommendations>${literal(stream)}</div>",
            "<div hidden>${literal(stream)}</div>", "<nav>${literal(stream)}</nav>"
        )
        for (script in scripts) assertNull(card(data, script).preview)
        assertNull(card("", "<aside>$data</aside>" + literal(stream)).preview)
    }

    @Test fun deezerRequiresCoherentMetadataAndAHeaderPreview() {
        val typed = ld("""{"@type":"https://schema.org/MusicRecording","@id":"/br/track/57#song",
            "name":"Sky","duration":"PT3M"}""")
        val artist = """<meta name="twitter:description" content="Duo">"""
        val declared = """<meta property="og:audio:secure_url" content="$mp3">"""
        val result = card(typed + artist + declared, url = deezer)
        assertEquals("Sky", result.title)
        assertEquals("Duo", result.artist)
        assertEquals(180, result.seconds)
        assertEquals(mp3, result.preview)
        assertNull(card(typed, "<aside>$declared</aside>", deezer).preview)
        val conflict = ld("""{"@type":"MusicRecording","url":"$deezer","@id":"/track/58","name":"Other"}""")
        assertNull(card(typed + conflict + declared, url = deezer).preview)
    }

    @Test fun denialOnTheRecordingOrTheSelectedStreamAlwaysWins() {
        for (block in listOf(""""requiresSubscription":true""", """"drm":"widevine"""",
            """"isPlayable":false""", """"downloadable":false""")) {
            assertThrows(ProtectedMedia::class.java) {
                card(ld(row) + ld(row.dropLast(1) + ",$block}") + literal(stream))
            }
            val denied = stream.replace(""""preview":""", """$block,"preview":""")
            assertThrows(ProtectedMedia::class.java) { card(ld(row), "<script>${packet(denied)}</script>") }
        }
        assertThrows(ProtectedMedia::class.java) {
            card(ld(row) + literal(stream) + ld("""{"drm":"widevine"};"""))
        }
    }
}
