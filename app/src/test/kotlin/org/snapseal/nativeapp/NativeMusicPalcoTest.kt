package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** Public page shapes with invented artist names. No scripts or network are executed. */
class NativeMusicPalcoTest {
    private val artist = "https://www.palcomp3.com.br/orquestra/"
    private val song = artist + "noite/"
    private val file = "https://cdn.palcomp3.com.br/sons/noite.mp3"
    private val item = """{"dns":"noite","nome":"Noite","duracao":192,"mp3":"$file"}"""
    private val other = """{"dns":"dia","nome":"Dia","duracao":183}"""
    private val owner = """{"dns":"orquestra","nome":"Orquestra"}"""

    private fun queue(vararg rows: String) = """
        <script>_palcoq.push(["set",{"artista":$owner,"musicas":[${rows.joinToString(",")}]}]);</script>"""
    private fun page(url: String, body: String) = requireNotNull(NativeMusic.document(url, body))
    private fun recording(body: String) = page(song, body).recording()
    private fun list(body: String) = page(artist, body).collection(1, 30)

    @Test fun artistAndSongLinksHaveDifferentIdentitiesAcrossHostAliases() {
        val directory = requireNotNull(musicPageLink(artist))
        assertTrue(directory.collection)
        assertTrue(directory.matches("https://m.palcomp3.com/orquestra/"))
        assertFalse(directory.matches(song))
        assertFalse(directory.matches("https://www.palcomp3.com.br/other/"))
        assertFalse(requireNotNull(musicPageLink(song)).collection)
        for (value in listOf("https://palcomp3.com.br/", "https://palcomp3.com.br/busca/",
                "https://palcomp3.com.br/login/", "https://palcomp3.com.br/playlist/",
                "https://palcomp3.com.br/arquivo.mp3", "https://example.org/orquestra/",
                artist + "?session=invalid", artist + "a/b/", artist + "..")) {
            assertNull(value, musicPageLink(value))
        }
    }

    @Test fun publicQueueKeepsSourceOffsetsWithoutNeedingTheFileDuringEnumeration() {
        val hidden = """{"dns":"oculta","nome":"Oculta","bloqueada":true}"""
        val document = page(artist, queue(item, hidden, other))
        val first = requireNotNull(document.collection(1, 2))
        assertEquals(3, first.count)
        assertEquals(2, first.received)
        assertEquals("Orquestra", first.title)
        assertEquals(song, first.clips.single().url)
        assertEquals("Noite", first.clips.single().title)
        val next = requireNotNull(document.collection(3, 2))
        assertEquals(1, next.received)
        assertEquals(artist + "dia/", next.clips.single().url)
        assertEquals(0, document.collection(5, 2)?.received)
        assertNull(document.recording())
    }

    @Test fun queueDoesNotAssembleAnAddressFromUntrustedPathFragmentsOrOtherArtists() {
        val unsafe = listOf(
            """{"dns":"../foreign","nome":"F"}""",
            """{"dns":"one?t=1","nome":"F"}""",
            """{"dns":"one","nome":"F","url":"/orquestra/two/"}""",
            """{"dns":"one","nome":"F","artista":{"dns":"other"}}""",
            """{"dns":"one","nome":"F","url":"https://fake.example/foreign/"}""",
            """{"dns":"one","nome":"F","url":"https://www.palcomp3.com.br/orquestra/one/?token=invalid"}""",
            """{"dns":"one","nome":"F","podeBaixar":false}""")
        val result = requireNotNull(list(queue(*(unsafe + item).toTypedArray())))
        assertEquals(listOf(song), result.clips.map { it.url })
        assertNull(list(queue(item).replace("orquestra", "other")))
        assertNull(list(queue(item) + queue(other)))
        assertEquals(1, list(queue(item) + queue(item))?.count)
    }

    @Test fun aPrivateQueueIsTerminalWhileAnUnrelatedPrivateArtistIsIgnored() {
        val denied = queue(item).replace(owner, owner.replace("{", """{"privada":true,"""))
        assertThrows(ProtectedMedia::class.java) { list(denied) }
        assertThrows(ProtectedMedia::class.java) { recording(denied) }
        assertEquals(file, recording(denied.replace("orquestra", "other") + queue(item))?.asset)
        assertThrows(ProtectedMedia::class.java) {
            recording(queue(item.replace("{", """{"permiteDownload":false,""")))
        }
    }

    @Test fun listRowsKeepTheDeclaredAddressAndNeverUseASidebarOrAnAdjacentTrack() {
        val row = """<li><a href="$artist">Artista</a><a href="$song">Noite</a><a download href="$file">MP3</a></li>"""
        val markup = """<ul id="js-cnt-musicas">
            $row
            <li data-allow-download=false><a href="/orquestra/privada/">Privada</a></li>
            <li><a href="/another/outra/">Outra</a></li>
            <li><a href="/orquestra/dia/">Dia</a></li>
            </ul>"""
        assertNull(list(markup))
        val head = """<link rel="canonical" href="$artist"><meta name="author" content="Orquestra">"""
        val result = requireNotNull(list(head + markup))
        assertEquals(listOf(song, artist + "dia/"), result.clips.map { it.url })
        assertEquals(4, result.received)
        assertNull(list(head + "<aside>$markup</aside>"))
        assertEquals(file, recording(markup)?.asset)
        val conflict = row.replace("Artista", "Outra").replace("href=\"$artist\"", "href=\"/other/track/\"")
        assertNull(recording(markup.replace(row, conflict)))
    }

    private fun ld(body: String) = """<script type="application/ld+json">$body</script>"""

    @Test fun anExplicitSongInTheGraphCanDeclareMoreThanOneAudioRepresentation() {
        val hls = "https://cdn.palcomp3.com.br/sons/noite.m3u8"
        val block = ld("""{"@graph":[
            {"@type":"MusicRecording","url":"/orquestra/outra/","contentUrl":"https://cdn.palcomp3.com.br/other.mp3"},
            {"@type":"WebPage","url":"$song","mainEntity":{"@type":"MusicRecording","name":"Noite",
             "duration":"PT3M12S","byArtist":{"name":"Orquestra","url":"$artist"},
             "encoding":[{"@type":"AudioObject","contentUrl":"$hls"},
             {"@type":"AudioObject","contentUrl":"$file"}]}}]}""")
        val found = requireNotNull(recording(block))
        assertEquals(file, found.asset)
        assertEquals("Orquestra", found.author)
        assertEquals(192, found.seconds)
        assertTrue(found.verifyMp3)
        assertEquals("music-palco-mp3", found.json().getJSONArray("formats").getJSONObject(0).getString("format_id"))
        assertNull(recording(block.replace(file, "https://fake.example/noite.mp3").replace(hls, "http://localhost/noite.m3u8")))
        assertNull(recording(block.replace(hls, file.replace("noite", "day"))))
        val fallback = requireNotNull(recording(block.replace(file, hls)))
        assertEquals("m3u8", fallback.extension)
        assertFalse(fallback.verifyMp3)
        assertEquals("m3u8_native", fallback.json().getJSONArray("formats").getJSONObject(0).getString("protocol"))
        assertNull(recording(block.replace("\"url\":\"$artist\"", "\"url\":\"/other/\"")))
        assertThrows(ProtectedMedia::class.java) {
            recording(block.replace("\"contentUrl\":\"$file\"", "\"hasDrm\":true,\"contentUrl\":\"$file\""))
        }
    }

    @Test fun aProtocolRelativeSourceKeepsItsExactQueryAndNeverBorrowsAnotherIdentity() {
        val address = file.removePrefix("https:") + "?edition=public&part=3"
        val script = queue(item.replace(file, address))
        assertEquals("https:$address", recording(script)?.asset)
        assertNull(recording(queue(item.replace(file, "//example.org/audio.mp3"))))
        assertNull(recording(queue(item.replace(file, "$file?session=private"))))
        assertNull(MusicSite.PALCO.asset("$file?signature=temporary"))
        assertNull(MusicSite.PALCO.asset("$file?auth=temporary"))
        assertNull(recording(queue(item.replace(file, "$file?%73ession=private"))))
        assertNull(recording(queue(item.replace(file, "$file#secret"))))
        assertNull(recording(queue(item.replace(file, "http://cdn.palcomp3.com.br/sample.mp3"))))
        assertNull(recording(queue(item.replace("{", """{"url":"/orquestra/outra/","""))))
        assertTrue(requireNotNull(recording(queue(item.replace(file, file.replace("/sons/", "/previa/"))))).preview)
    }

    @Test fun aDifferentCanonicalApplicationShellOffersNeitherAudioNorAList() {
        val shell = """<link rel="canonical" href="https://www.palcomp3.com.br/outro/artista/">
            <meta property="og:url" content="https://www.palcomp3.com.br/outro/artista/">
            <script type="application/json">{"artist":"orquestra"}</script>
            <script type="application/json">{"ui":"app"}</script><main id="app"></main>"""
        assertNull(NativeMusic.document(song, shell))
        assertNull(NativeMusic.document(artist, shell))
        assertNull(NativeMusic.document(song, shell + queue(item)))
        assertNull(NativeMusic.document(song, """<link rel="canonical" href="$song">""" + shell))
        assertThrows(ProtectedMedia::class.java) {
            NativeMusic.document(song, shell + """<input type="password">""")
        }
        assertNull(recording("""<script type="application/json">{"name":"Noite","contentUrl":"$file"}</script>"""))
        assertThrows(ProtectedMedia::class.java) {
            NativeMusic.document(song, "<title>Acesso negado</title>" + shell)
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeMusic.document(song, """<form id="challenge-form"></form>""" + queue(item))
        }
    }
}
