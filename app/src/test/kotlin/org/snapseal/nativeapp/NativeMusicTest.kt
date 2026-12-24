package org.snapseal.nativeapp

import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeMusicTest {
    private val sc = "https://soundcloud.com/artist/track"
    private val bc = "https://example.bandcamp.com/track/today"
    private val palco = "https://www.palcomp3.com.br/artist/cancao/"
    private val mix = "https://www.mixcloud.com/artist/mix/"
    private val publicAudio = "https://cf-media.sndcdn.com/track.mp3"

    @Test fun explicitRefusalsConnectionFailuresAndCancellationAreNotMissingMetadata() = runBlocking {
        val errors = listOf(401, 403, 429, 451, 503).map { NativeHttpError(it) } +
            listOf(IOException(), CancellationException())
        for (error in errors) {
            val result = runCatching { NativeMusic.available<String> { throw error } }
            assertTrue(result.exceptionOrNull() === error)
        }
        for (status in listOf(404, 410))
            assertNull(NativeMusic.available<String> { throw NativeHttpError(status) })
    }

    @Test fun recognizesOnlyPublicPageShapes() {
        for (address in listOf(sc, bc, palco, mix, "https://example.bandcamp.com/album/record",
            "https://on.soundcloud.com/abcde", "https://m.soundcloud.com/a/sets/playlist")) {
            assertTrue(address, NativeMusic.supports(address))
        }
        for (address in listOf("http://soundcloud.com/artist/track", "https://artist.bandcamp.com.evil.com/track/a",
            "https://soundcloud.com/search/sounds", "https://soundcloud.com/a/likes",
            "https://soundcloud.com/a%2Fb/track", "https://soundcloud.com/a/sets/a/b",
            "https://artist.bandcamp.com/album/a/track/b", "https://www.mixcloud.com/artist/favorites",
            "https://www.m.palcomp3.com/artist/cancao", "https://user@mixcloud.com/artist/mix",
            "$sc?secret_token=x", "$sc/s-private", "$bc?access_token=x", "$mix/")) {
            assertFalse(address, NativeMusic.supports(address))
        }
        assertEquals(sc, musicPageLink("$sc?utm_source=platform")?.url)
    }

    @Test fun rejectsPagesForOtherRecordingsAndSignIn() {
        assertNull(NativeMusic.document(sc, """<link rel="canonical" href="/artist/other">"""))
        assertNull(NativeMusic.document(sc, """<meta property="og:url" content="/artist/sets/record">"""))
        assertThrows(ProtectedMedia::class.java) {
            NativeMusic.document(sc, """<input type="password">""")
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeMusic.document(sc, """<audio controlslist="nodownload"></audio>""")
        }
        assertNotNull(NativeMusic.document(sc, """<link rel="canonical" href="/artist/track">"""))
    }

    private fun soundHtml(extra: String = "", url: String = sc) = """
        <script>window.__sc_hydration=[
            {"hydratable":"sound","data":{"permalink_url":"$sc-other","title":"Other","stream_url":"$publicAudio"}},
            {"hydratable":"sound","data":{"permalink_url":"$url","title":"Song ] } \"a\"","user":{"username":"Artist"},
             "duration":123000,"playback_count":800,$extra
             "media":{"transcodings":[
              {"url":"https://api-v2.soundcloud.com/stream","format":{"protocol":"progressive","mime_type":"audio/mpeg"}},
              {"url":"$publicAudio","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}]}}}
        ];</script>"""

    private fun recording(page: String, html: String) = NativeMusic.document(page, html)?.recording()

    @Test fun soundCloudResolvesTheRequestedTrackAndNativeAudioOnly() {
        val data = requireNotNull(recording(sc, soundHtml())).json()
        val media = Metadata.read(data, sc, true)
        assertEquals("Song ] } \"a\"", media.clip.title)
        assertEquals("Artist", media.clip.author)
        assertEquals(800L, media.clip.views)
        assertEquals(123, media.clip.seconds)
        assertEquals(publicAudio, media.audioStream?.url)
        assertTrue(media.formats.isNotEmpty() && media.formats.all { it.audio })
        assertFalse(data.getBoolean("snap_preview"))
        assertNull(recording(sc, soundHtml(url = "$sc-typo")))
    }

    @Test fun soundCloudRejectsApiMethodsAndUnavailableMedia() {
        for (flag in listOf(""""streamable":false,""", """"downloadable":false,""", """"sharing":"private",""",
            """"has_drm":true,""", """"policy":"BLOCK",""")) {
            assertThrows(flag, ProtectedMedia::class.java) { recording(sc, soundHtml(flag)) }
        }
        for (target in listOf("https://api.soundcloud.com/tracks/1/stream", "https://cf-media.sndcdn.com.evil.com/sample.mp3",
            "https://cf-media.sndcdn.com/a.mp3?authorization=test")) {
            assertNull(recording(sc, soundHtml().replace(publicAudio, target)))
        }
        assertThrows(ProtectedMedia::class.java) {
            recording(sc, soundHtml().replace("progressive", "encrypted-hls"))
        }
    }

    @Test fun soundCloudLabelsSnippetsEvenWhenDurationIsNotProvided() {
        for (html in listOf(soundHtml(""""policy":"SNIP","""), soundHtml(""""full_duration":600000,"""),
            soundHtml().replace("/track.mp3", "/playlist/0/30/track.mp3"))) {
            val data = requireNotNull(recording(sc, html)).json()
            assertTrue(data.getBoolean("snap_preview"))
            assertTrue(data.getString("title").startsWith("Vista previa · "))
            assertEquals(0, data.getInt("duration"))
        }
    }

    @Test fun searchRetainsTheSamePublicQueryOnMobileAndDesktopRedirects() {
        val target = "https://m.soundcloud.com/search/sounds?q=R%26B+%2B+jazz"
        val query = "R&B + jazz"
        assertEquals(SEARCH_AGENT, NativeMusic.pageHeaders(MusicSite.SOUND)["User-Agent"])
        assertFalse(NativeMusic.pageHeaders(MusicSite.PALCO).containsKey("User-Agent"))
        assertTrue(NativeMusic.searchDestination(target, query))
        assertTrue(NativeMusic.searchDestination(target.replace("m.soundcloud", "soundcloud"), query))
        for (other in listOf(target.replace("m.soundcloud.com", "m.soundcloud.com.example.org"),
            target.replace("/sounds", "/people"), target.replace("jazz", "soul"), target + "&q=rock",
            target.replace("https:", "http:"), target.replace(".com/", ".com:444/"),
            target + "&api_key=test", target.replace("?q=", "?query="))) {
            assertFalse(other, NativeMusic.searchDestination(other, query))
        }
    }

    @Test fun emptySearchResultsDifferFromMissingOrUnrecognizedMarkup() {
        val names = listOf("/search", "/search/sounds", "/search/sets", "/search/people")
        val links = names.joinToString("") { """<li><a href="$it">Search</a></li>""" }
        val empty = """<body><noscript><ul>$links</ul></noscript></body>"""
        assertEquals(emptyList<Clip>(), NativeMusic.searchResults(empty, 0, 8))
        assertNull(NativeMusic.searchResults(empty.replace("/search/sets", "/other"), 0, 8))
        assertNull(NativeMusic.searchResults(empty.replace("</ul>", "</ul><section>Notice</section>"), 0, 8))
        assertNull(NativeMusic.searchResults("<html><body>Error</body></html>", 0, 8))
    }

    @Test fun soundCloudSearchUsesOnlyTheOrderedResultsList() {
        fun hit(path: String, title: String) = """<li><h2><a href="$path">$title</a></h2></li>"""
        val tracks = (0..9).joinToString("") { hit("/artist/song-$it", "Track &amp; $it") }
        val html = """<body><noscript><ul><li><a href="/search/sounds">Tracks</a></li></ul>
            <ul>$tracks${hit("/artist/song-1", "Duplicate")}${hit("/artist/sets/other", "Set")}
            ${hit("https://example.org/song/else", "Unrelated")}</ul>
            <ul>${hit("/related/music", "Similar")}</ul></noscript></body>"""
        val pages = (0..2).map { requireNotNull(NativeMusic.searchResults(html, it, 8)) }
        assertEquals(listOf(8, 2, 0), pages.map { it.size })
        assertEquals((0..9).map { "Track & $it" }, pages.flatten().map { it.title })
        assertNull(NativeMusic.searchResults(html.replace("/search/sounds", "/search/people"), 0, 8))
        assertNull(NativeMusic.searchResults(html, -1, 8))
    }

    @Test fun soundCloudSetKeepsSourceOffsetsWhenSomeRowsArePrivateOrIdOnly() {
        val url = "https://soundcloud.com/artist/sets/favorites"
        val html = """<script>window.__sc_hydration = [
            {"hydratable":"playlist","data":{"title":"List","permalink_url":"$url","tracks":[
            {"title":"First","permalink_url":"$sc"},
            {"id":3},
            {"title":"Hidden","sharing":"private","permalink_url":"$sc-secret"},
            {"title":"Last","permalink_url":"$sc-last"}]}}];</script>"""
        val list = requireNotNull(NativeMusic.document(url, html))
        val first = requireNotNull(list.collection(1, 3))
        assertEquals(listOf(sc), first.clips.map { it.url })
        assertEquals(3, first.received)
        assertEquals(4, first.count)
        assertEquals("Last", list.collection(4, 3)?.clips?.single()?.title)
        assertEquals(0, list.collection(5, 3)?.received)
        assertNull(list.recording())
        val deniedChild = html.replace(""""sharing":"private"""", """"canDownload":false""")
        assertEquals(listOf(sc, "$sc-last"), NativeMusic.document(url, deniedChild)
            ?.collection(1, 4)?.clips?.map { it.url })
        val deniedSet = html.replace(""""title":"List"""", """"title":"List","sharing":"private"""")
        assertThrows(ProtectedMedia::class.java) { NativeMusic.document(url, deniedSet)?.collection(1, 4) }
    }

    private val albumHtml = """
        <script data-tralbum='{"artist":"Band","current":{"id":2,"type":"track","title":"Album"},
         "trackinfo":[{"track_id":1,"title_link":"/track/yesterday","title":"Yesterday",
           "file":{"mp3-128":"https://t4.bcbits.com/stream/file/mp3-128/1"}},
          {"track_id":2,"title_link":"/track/today","title":"Today","duration":260.877,
           "file":{"mp3-128":"https://t4.bcbits.com/stream/file/mp3-128/2"}}]}'>
        </script>"""

    @Test fun bandcampPreservesFullTitleOnlyWhenDurationIsConfirmed() {
        val row = requireNotNull(recording(bc, albumHtml))
        assertEquals("https://t4.bcbits.com/stream/file/mp3-128/2", row.asset)
        assertTrue(row.verifyMp3)
        val full = row.json(MusicMp3(261, 4307099))
        assertFalse(full.getBoolean("snap_preview"))
        assertEquals("Today", full.getString("title"))
        assertEquals(4307099L, full.getJSONArray("formats").getJSONObject(0).getLong("filesize"))
        assertTrue(row.json().getBoolean("snap_preview"))
        val short = row.json(MusicMp3(30, 480000))
        assertEquals(30, short.getInt("duration"))
        assertEquals("Vista previa · Today", short.getString("title"))
    }

    @Test fun bandcampNeverFallsBackToAnUnrelatedSong() {
        assertNull(recording(bc, albumHtml.replace("/track/today", "/track/other")))
        assertNull(recording(bc, albumHtml.replace(""""id":2""", """"id":1""")))
        assertNull(recording(bc, albumHtml.replace("mp3-128/2", "mp3-128/1")))
        assertNull(recording(bc, albumHtml.replace("t4.bcbits.com", "media.example.org")))
        assertThrows(ProtectedMedia::class.java) {
            recording(bc, albumHtml.replace(""""duration":""", """"streaming":0,"duration":"""))
        }
    }

    @Test fun bothReadersAgreeOnThePublicActiveBandcampTrack() {
        fun page(html: String) = PageMedia.parse(html, bc)
        val foreign = albumHtml.replace(""""id":2""", """"id":2,"url":"/track/other","private":true""")
        val pending = albumHtml.replace(""""duration":""", """"encoding_pending":true,"duration":""")
        for (invalid in listOf(foreign, pending, albumHtml.replace(""""id":2""", """"id":1"""))) {
            assertNull(recording(bc, invalid))
            assertTrue(page(invalid).isEmpty())
        }
        val delivered = albumHtml.replace("/track/today", bc)
        assertEquals(recording(bc, delivered)?.asset, page(delivered).single().url)
        val denied = albumHtml.replace(""""id":2""", """"id":2,"url":"$bc","private":true""")
        assertThrows(ProtectedMedia::class.java) { recording(bc, denied) }
        assertThrows(ProtectedMedia::class.java) { page(denied) }
    }

    @Test fun bandcampAlbumReturnsPublicTitlesInAlbumOrder() {
        val url = "https://example.bandcamp.com/album/today"
        val html = albumHtml.replace(""""type":"track"""", """"type":"album"""")
        val page = requireNotNull(NativeMusic.document(url, html)?.collection(1, 8))
        assertEquals("Album", page.title)
        assertEquals("Band", page.author)
        assertEquals(listOf("Yesterday", "Today"), page.clips.map { it.title })
        assertEquals(bc, page.clips.last().url)
        val crossSite = html.replace("/track/yesterday", "https://other.bandcamp.com/track/yesterday")
        assertEquals(listOf(bc), NativeMusic.document(url, crossSite)?.collection(1, 8)?.clips?.map { it.url })
        val privateFirst = html.replace(""""title":"Yesterday"""", """"isPrivate":true,"title":"Yesterday"""")
        val filtered = requireNotNull(NativeMusic.document(url, privateFirst)?.collection(1, 8))
        assertEquals(listOf(bc), filtered.clips.map { it.url })
        assertEquals(2, filtered.received)
        assertThrows(ProtectedMedia::class.java) {
            NativeMusic.document(url, html.replace(""""title":"Album"""", """"private":true,"title":"Album""""))
                ?.collection(1, 8)
        }
        assertNull(recording(url, html))
    }

    private val palcoSong = """{"dns":"cancao","nome":"Canção","duracao":232,
        "mp3":"https://cdn.palcomp3.com.br/cancao.mp3"}"""

    @Test fun palcoChoosesTheSongWithMatchingArtistAndSlug() {
        val html = """<script>_palcoq.push(["queue",{"artista":{"dns":"artist","nome":"Artist"},
             "musicas":[${palcoSong.replace("cancao", "outro")},$palcoSong]}]);</script>"""
        val row = requireNotNull(recording(palco, html))
        assertEquals("Canção", row.title)
        assertEquals("Artist", row.author)
        assertEquals(232, row.seconds)
        assertEquals("https://cdn.palcomp3.com.br/cancao.mp3", row.asset)
        assertNull(recording(palco, html.replace("artist\"", "other\"")))
        assertNull(recording(palco, html.replace("cancao", "invalido")))
        assertNull(recording(palco, html.replace("cdn.palcomp3.com.br", "fake.org")))
    }

    @Test fun palcoRejectsUnrelatedStructuredMetadataAndNonPublicFiles() {
        val next = """<script id="__NEXT_DATA__">{"props":{"pageProps":{"artist":{"slug":"artist"},
          "song":$palcoSong}}}</script>"""
        assertNotNull(recording(palco, next))
        assertNull(recording(palco, next.replace(""""slug":"artist"""", """"slug":"other"""")))
        val ld = """<script type="application/ld+json">{"@type":"MusicRecording","url":"$palco",
            "name":"Preview","audio":{"contentUrl":"https://cdn.palcomp3.com.br/preview/cancao.mp3"}}
            </script>"""
        assertTrue(requireNotNull(recording(palco, ld)).preview)
        assertNull(recording(palco, ld.replace(palco, palco + "other/")))
        assertThrows(ProtectedMedia::class.java) {
            recording(palco, ld.replace(""""name":""", """"isAccessibleForFree":false,"name":"""))
        }
    }

    @Test fun palcoRowSelectsOnlyThePublicButtonNextToTheExactSongLink() {
        val audio = "https://cdn.palcomp3.com.br/cancao.mp3"
        val row = """<li><a href="$palco">Canção</a><a download href="$audio">Download</a></li>"""
        val other = row.replace("cancao", "outra").replace("Canção", "Outra")
        val html = """<ul id="js-cnt-musicas">$other$row</ul>"""
        val found = requireNotNull(recording(palco, html))
        assertEquals("Canção", found.title)
        assertEquals(audio, found.asset)
        assertNull(recording(palco, html.replace(audio, "https://foreign.example.org/song.mp3")))
        assertNull(recording(palco, html.replace(row, row.replace("download", "hidden"))))
        assertNull(recording(palco, html.replace(row, row + row)))
        assertNull(recording(palco, html.replace(row, row.replace("<li>", "<li hidden>"))))
        val conflict = """<audio src="https://cdn.palcomp3.com.br/outra.mp3"></audio>"""
        assertNull(recording(palco, html.replace(row, row.replace("</li>", "$conflict</li>"))))
        assertNull(recording(palco, html.replace(row, "")))
    }

    @Test fun palcoIgnoresASingleUnrelatedPlayerEvenWithMatchingPageMetadata() {
        val meta = """<link rel="canonical" href="$palco"><meta property="og:title" content="Canção">"""
        val related = """<aside><audio src="https://cdn.palcomp3.com.br/related.mp3"></audio></aside>"""
        assertNull(recording(palco, meta + related))
        val player = """<audio data-dns="cancao" src="https://cdn.palcomp3.com.br/cancao.mp3"></audio>"""
        assertNotNull(recording(palco, meta + player))
        assertNull(recording(palco, meta + player.replace("cancao", "outra")))
    }

    @Test fun palcoCanUseOnePublicPlayerButNeverAnAmbiguousOrDeniedOne() {
        val html = """
            <link rel="canonical" href="$palco">
            <meta property="og:title" content="Canção">
            <meta property="og:audio" content="https://cdn.palcomp3.com.br/cancao.mp3">
        """
        val row = requireNotNull(recording(palco, html))
        assertEquals("Canção", row.title)
        assertTrue(row.verifyMp3)
        assertNull(recording(palco, html + """<audio src="https://cdn.palcomp3.com.br/other.mp3"></audio>"""))
        assertThrows(ProtectedMedia::class.java) {
            recording(palco, html + """<audio controlslist="nodownload"></audio>""")
        }
        assertThrows(ProtectedMedia::class.java) {
            recording(palco, html + """<script>_palcoq.push([{"musicas":[{"dns":"cancao","bloqueada":true}]}])</script>""")
        }
        assertThrows(ProtectedMedia::class.java) {
            recording(palco, html + """<script type="application/ld+json">{"isAccessibleForFree":false}</script>""")
        }
        assertNull(recording(palco, html.replace(palco, "https://www.palcomp3.com.br/artist/other/")))
    }

    private val show = """<script>x={cloudcast:${'$'}R[1]={isDraft:!1,owner:${'$'}R[2]={username:"artist",
         displayName:"DJ"},slug:"mix",name:"Radio",restrictedReason:null,isPublic:!0,isUnlisted:!1,
         isExclusive:!1,isPlayable:!0,audioLength:3723,streamInfo:{other:"ignored"},
         previewUrl:"https://audio-previews.mixcloud.com/demo.mp3",isDisabledCopyright:!1}};</script>"""

    @Test fun mixcloudReportsOnlyThePublicExcerptAndItsRealDuration() {
        val row = requireNotNull(recording(mix, show))
        val data = row.json(MusicMp3(21, 264387))
        assertTrue(data.getBoolean("snap_preview"))
        assertEquals("Vista previa · Radio", data.getString("title"))
        assertEquals(21, data.getInt("duration"))
        assertEquals(0, row.json().getInt("duration"))
        assertEquals("DJ", data.getString("uploader"))
        assertEquals("https://audio-previews.mixcloud.com/demo.mp3", row.asset)
    }

    @Test fun mixcloudSkipsTheIncompleteFirstCardButDoesNotJoinFieldsAcrossCards() {
        val compact = show.substringBefore("isPublic") + "id:\"abc\"}}</script>"
        val complete = show.replace("isDraft:", "id:\"abc\",isDraft:")
        assertEquals("Radio", recording(mix, compact + complete)?.title)
        assertEquals("Radio", recording(mix, complete + compact)?.title)
        assertEquals("Radio", recording(mix, complete + complete)?.title)
        assertNull(recording(mix, compact + complete.replace("abc", "different")))
        assertNull(recording(mix, complete + complete.replace("demo.mp3", "other.mp3")))
        assertNull(recording(mix, complete.replace("isPublic:!0,", "") + complete.replace("isPlayable:!0,", "")))
    }

    @Test fun mixcloudChecksTheMatchingRestrictionEvenOnALaterRecord() {
        for (block in listOf("isPublic:!1", "isPlayable:!1", "isUnlisted:!0", "isExclusive:!0",
            "isDisabledCopyright:!0", "restrictedReason:\"login\"")) {
            val denied = show.substringBefore("name:\"Radio\"") + block + "}}</script>"
            for (order in listOf(denied + show, show + denied))
                assertThrows(block, ProtectedMedia::class.java) { recording(mix, order) }
        }
    }

    @Test fun mixcloudRejectsWrongOwnerHiddenAndPaidShows() {
        for ((key, value) in listOf("artist" to "another", "slug:\"mix\"" to "slug:\"other\"",
            "audio-previews" to "cdn", "previewUrl" to "streamUrl")) {
            assertNull(key, recording(mix, show.replace(key, value)))
        }
        for ((key, value) in listOf("isPublic:!0" to "isPublic:!1", "isPlayable:!0" to "isPlayable:!1",
            "isExclusive:!1" to "isExclusive:!0", "isDisabledCopyright:!1" to "isDisabledCopyright:!0",
            "restrictedReason:null" to "restrictedReason:\"private\"")) {
            assertThrows(key, ProtectedMedia::class.java) { recording(mix, show.replace(key, value)) }
        }
    }

    @Test fun aRestrictionOnAnotherRecordingIsNotARefusalOnThisOne() {
        val scNeighbor = soundHtml().replace(""""title":"Other"""", """"sharing":"private","title":"Other"""")
        assertEquals(publicAudio, recording(sc, scNeighbor)?.asset)
        assertEquals(publicAudio, recording(sc, soundHtml().replaceFirst("progressive", "encrypted-hls"))?.asset)
        val bcNeighbor = albumHtml.replace(""""title":"Yesterday"""", """"streaming":0,"title":"Yesterday"""")
        assertEquals("Today", recording(bc, bcNeighbor)?.title)
        val other = show.replace("artist", "another").replace("isPublic:!0", "isPublic:!1")
        assertNull(recording(mix, other))
        assertEquals("Radio", recording(mix, other + show)?.title)
    }

    @Test fun unfinishedOrUnrecognizedRecordingsRemainMissing() {
        assertNull(recording(sc, soundHtml(""""state":"processing",""")))
        assertNull(recording(sc, soundHtml().replace("progressive", "unknown")))
        assertNull(recording(bc, albumHtml.replace(""""duration":""", """"encoding_pending":true,"duration":""")))
        assertNull(recording(mix, show.replace("isPublic:!0,", "")))
        assertNull(recording(mix, show.replace("isPlayable:!0,", "")))
        assertThrows(ProtectedMedia::class.java) {
            recording(mix, show.replace("isPlayable:!0", "isPlayable:!1").replace("previewUrl", "missing"))
        }
    }

    @Test fun onlyTheSelectedPublicPalcoButtonOwnsItsDownloadControls() {
        val row = """<li><a href="$palco">Canção</a>
            <a download href="https://cdn.palcomp3.com.br/cancao.mp3">Download</a></li>"""
        val privateRow = """<li><a href="/artist/another/">Another</a>
            <audio controlslist="nodownload"></audio></li>"""
        val html = """<ul id="js-cnt-musicas">$privateRow$row</ul>
            <script type="application/ld+json">{"@type":"MusicRecording",
            "url":"/artist/another/","isAccessibleForFree":false}</script>"""
        assertEquals("Canção", recording(palco, html)?.title)
        assertThrows(ProtectedMedia::class.java) {
            recording(palco, html.replace(row, row.replace("<li>", "<li data-download-disabled=true>")))
        }
        assertThrows(ProtectedMedia::class.java) {
            recording(palco, html.replace("/artist/another/","/artist/cancao/"))
        }
    }

    @Test fun mp3BoundedHeaderSupportsLargeArtworkCbrAndFrameCounts() {
        val tag = byteArrayOf(73, 68, 51, 3, 0, 0, 0, 8, 8, 0)
        assertEquals(132106, musicAudioOffset(tag))
        tag[9] = -1
        assertNull(musicAudioOffset(tag))
        val header = ByteArray(417 * 10)
        for (i in 0..9) byteArrayOf(-1, -5, -112, 100).copyInto(header, i * 417)
        assertEquals(100, musicMp3Info(header, 1_600_000)?.seconds)
        "Info".toByteArray().copyInto(header, 36)
        header[43] = 1
        ByteBuffer.wrap(header).putInt(44, 10000)
        assertEquals(261, musicMp3Info(header, 4_300_000)?.seconds)
        assertNull(musicMp3Info("<html>not an MP3</html>".toByteArray(), 4_300_000))
    }

    @Test fun shortExcerptCannotClaimTheFullTracksFrameCount() {
        val header = ByteArray(417 * 10)
        for (i in 0..9) byteArrayOf(-1, -5, -112, 100).copyInto(header, i * 417)
        "Info".toByteArray().copyInto(header, 36)
        header[43] = 1
        ByteBuffer.wrap(header).putInt(44, 10000)
        assertNull(musicMp3Info(header, 480000))
        "Xing".toByteArray().copyInto(header, 36)
        header[43] = 3
        ByteBuffer.wrap(header).putInt(48, 4300000)
        assertNull(musicMp3Info(header, 480000))
        assertEquals(261, musicMp3Info(header, 4300000)?.seconds)
    }

    @Test fun malformedOrExcessivelyNestedDataIsRejected() {
        assertNull(musicObject("""{"foo":[}"""))
        assertNull(musicObject("{".repeat(65) + "}".repeat(65)))
        assertNull(recording(mix, show.replace("slug:", "slug:\"other\",slug:")))
        assertNull(recording(sc, soundHtml().replace("];", ";")))
    }
}
