package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Synthetic pages only. A provider method is neither a public media file
 * nor a reason to contact a second server. */
class NativeMusicSoundTest {
    private val page = "https://soundcloud.com/quartet/open-concert"
    private val album = "https://soundcloud.com/quartet/sets/open-list"
    private val widget = "https://w.soundcloud.com/player/?url=$page"
    private val file = "https://cf-media.sndcdn.com/open/full.mp3"
    private val endpoint = "https://api-v2.soundcloud.com/media/sample/stream"
    private val selected = """"permalink_url":"$page","title":"Concert""""
    private val playable = """"streamable":true,"sharing":"public","state":"finished""""

    private fun song(extra: String = "", identity: String = selected) =
        """{"hydratable":"sound","data":{$identity${if (extra.isEmpty()) "" else ",$extra"}}}"""
    private fun script(vararg data: String) = """<script>window.__sc_hydration=[${data.joinToString()}];</script>"""
    private fun track(extra: String) = script(song(extra))
    private fun json(data: String) = """<script type="application/ld+json">$data</script>"""
    private fun read(html: String, offer: Boolean = false) =
        NativeMusic.document(page, html)?.soundRecording(offer)

    private fun transcoding(address: String, rate: Int = 96, play: String = "progressive",
                            mime: String = "audio/mpeg", length: Int = 180000) =
        """{"url":"$address","preset":"mp3_${rate}k","duration":$length,
            "format":{"protocol":"$play","mime_type":"$mime"}}"""

    private fun media(vararg rows: String) = """"media":{"transcodings":[${rows.joinToString()}]}"""

    @Test fun playbackWithoutAnAuthorizedFileIsOfferedOnlyForADirectInspection() = runBlocking {
        val html = track("$playable,${media(transcoding(endpoint))}")
        for (offer in listOf(false, true)) {
            var reads = 0
            val result = runCatching {
                NativeMusic.resolve("$page?utm_source=share", offer, { address, limit, headers, redirect ->
                    reads++
                    assertEquals(page, address)
                    assertEquals(4_000_000, limit)
                    assertEquals(SEARCH_AGENT, headers["User-Agent"])
                    assertTrue(redirect(page.replace("://", "://m.")))
                    assertTrue(redirect(page.replace("://", "://www.")))
                    assertFalse(redirect("$page-other"))
                    assertFalse(redirect(widget))
                    assertFalse(redirect("https://example.org/quartet/open-concert"))
                    html
                }) { error("No file should be inspected") }
            }
            assertEquals(1, reads)
            if (offer) assertEquals(listOf(page), (result.exceptionOrNull() as PublicPlayers).links)
            else assertNull(result.getOrThrow())
        }
        assertNull(read(track(media(transcoding(endpoint))), true))
        assertNull(read(track(playable).replace("Concert", ""), true))
    }

    @Test fun anInvalidAudioProbeOrAnHttpErrorNeverBecomesAPlayer() = runBlocking {
        var probes = 0
        val html = track("""$playable,"stream_url":"$file"""")
        assertNull(NativeMusic.resolve(page, true, { _, _, _, _ -> html }) { probes++; null })
        assertEquals(1, probes)
        for (error in listOf(401, 403, 404, 410, 429, 451, 500).map { NativeHttpError(it) } +
            listOf(IOException(), CancellationException())) {
            for (duringProbe in listOf(false, true)) {
                var reads = 0
                probes = 0
                val result = runCatching {
                    NativeMusic.resolve(page, true, { _, _, _, _ ->
                        reads++
                        if (!duringProbe) throw error
                        html
                    }) { probes++; throw error }
                }
                assertEquals(1, reads)
                assertEquals(if (duringProbe) 1 else 0, probes)
                if (error is NativeHttpError && error.status in setOf(404, 410))
                    assertNull(result.getOrThrow())
                else assertSame(error, result.exceptionOrNull())
            }
        }
    }

    @Test fun aRestrictionOnTheSelectedRecordingPrecedesAnyFileOrPublicPlayer() {
        val first = song("""$playable,"stream_url":"$file"""")
        for (flag in listOf(""""isDownloadable":false""", """"downloadable":false""", """"streamable":false""",
                """"sharing":"private"""", """"isPremium":true""", """"requiresSubscription":true""",
                """"has_drm":true""", """"policy":"BLOCK"""")) {
            assertThrows(flag, ProtectedMedia::class.java) { read(script(first, song(flag)), true) }
        }
        for (wall in listOf("<title>Access denied</title>", "<h1>Sign in to continue</h1>",
                "<div data-login-required=true></div>", "<input type=password>")) {
            val response = """<link rel=canonical href="/login">$wall${script(first)}"""
            assertThrows(wall, ProtectedMedia::class.java) { read(response, true) }
        }
        assertEquals(file, read("<aside><h1>Access denied</h1></aside>${script(first)}")?.asset)
        assertThrows(ProtectedMedia::class.java) {
            read(track("$playable,${media(transcoding(endpoint, play = "encrypted-hls"))}"), true)
        }
    }

    @Test fun alternativePermalinksOwnersKindsOrTrackIdsCannotSupplyAFileOrPlayer() {
        val valid = """"kind":"track","id":77,"permalink":"open-concert","user_id":27,
            "user":{"permalink":"quartet","id":27,"permalink_url":"https://m.soundcloud.com/quartet/",
                "username":"Players"}"""
        val html = track("""$valid,$playable,"stream_url":"$file"""")
        assertEquals("Players", read(html)?.author)
        for ((old, new) in listOf(""""kind":"track"""" to """"kind":"playlist"""",
                """"permalink":"open-concert"""" to """"permalink":"other"""",
                """"permalink":"quartet"""" to """"permalink":"other"""",
                """"id":77""" to """"id":-1""", """"user_id":27""" to """"user_id":28""",
                "m.soundcloud.com" to "m.soundcloud.com.example.org", "finished" to "processing",
                page to widget)) assertNull(old, read(html.replace(old, new), true))
        assertNull(read("""<link rel=canonical href="$widget">$html""", true))
        assertNull(read(html + html.replace("77", "78"), true))
    }

    @Test fun literalsAreReadOnlyAtTheTopLevelAndObjectKeyOrderIsIrrelevant() {
        val html = track(""""stream_url":"$file"""")
        val same = html.replace(selected, """"title":"Concert","permalink_url":"$page"""")
        assertEquals(file, read(html + same)?.asset)
        val statement = html.substringAfter("<script>").substringBefore("</script>")
        for (source in listOf("/* ;$statement */", "// ;$statement\n", "const copy = ';$statement';",
                "const copy = \u0060;$statement\u0060;", "function other() { ;$statement }",
                "if (ready) { ;$statement }", "other.$statement", statement.replace("];", "].map(f);"))) {
            assertNull(source, read("<script>$source</script>", true))
        }
        for (source in listOf("<aside>$html</aside>", "<div hidden>$html</div>",
                html.replace("<script>", "<script type='application/json'>"))) assertNull(read(source))
        assertEquals(file, read("<script>/* no data */ ;$statement</script>")?.asset)
        assertNull(read(html + "<script>window.__sc_hydration=[1;</script>"))
    }

    @Test fun completeFilesOutrankTeasersAndProgressiveAudioRetainsItsDeclaredBitrate() = runBlocking {
        val short = "https://cf-media.sndcdn.com/preview/first.mp3"
        val low = file.replace("full", "low")
        val hls = file.replace("mp3", "m3u8")
        val items = media(transcoding(low, 96), transcoding(hls, 192, "hls"), transcoding(file, 128),
            transcoding(file.replace("full", "teaser"), 256, length = 30000))
        val html = track("""$playable,"duration":180000,"download_url":"$short",$items""")
        val response = checkNotNull(NativeMusic.resolve(page, true, { _, _, _, _ -> html }) { row ->
            assertEquals(file, row.asset)
            assertEquals(128, row.bitrate)
            MusicMp3(180, 2880000)
        })
        assertFalse(response.getBoolean("snap_preview"))
        val format = response.getJSONArray("formats").getJSONObject(0)
        assertEquals(128, format.getInt("abr"))
        assertEquals(file, format.getString("url"))
        assertEquals(low, read(html.replace(short, low))?.asset)
        val full = read(track(""""stream_url":"$short",${media(transcoding(hls, play = "hls"))}"""))
        assertEquals(hls, full?.asset)
        assertFalse(checkNotNull(full).preview)
    }

    @Test fun shorterTranscodingsAndSnippedTracksAreLabelledEvenWhenThePathIsOrdinary() {
        val audio = transcoding(file)
        for (entry in listOf(audio.replace("180000", "30000"), audio.replace("{\"url\"", "{\"snipped\":true,\"url\""),
                transcoding(file.replace("/open/", "/playlist/0/30/")))) {
            val row = checkNotNull(read(track(""""duration":180000,${media(entry)}""")))
            assertTrue(row.preview)
            assertTrue(row.json().getBoolean("snap_preview"))
        }
    }

    @Test fun oneFileCannotLoseItsPreviewFlagOrClaimTwoDifferentFormats() {
        val preview = transcoding(file, length = 30000)
        val other = file.replace("full", "other")
        val short = """"download_url":"$file","duration":180000"""
        assertTrue(checkNotNull(read(track("$short,${media(preview)}"))).preview)
        val row = checkNotNull(read(track("$short,${media(transcoding(other), preview)}")))
        assertEquals(other, row.asset)
        assertFalse(row.preview)
        val source = file.substringBefore(".mp3")
        val conflicting = media(transcoding(source), transcoding(source, mime = "audio/ogg"))
        assertNull(read(track("$playable,$conflicting"), true))
    }

    @Test fun aRestrictedFileIsExcludedEvenWhenRepeatedUnderAnotherField() {
        val denied = transcoding(file, play = "encrypted-hls")
        val same = transcoding(file)
        val direct = """$playable,"stream_url":"$file""""
        for (data in listOf("$direct,${media(denied)}", "$playable,${media(denied, same)}",
                "$playable,${media(same, denied)}")) {
            assertThrows(ProtectedMedia::class.java) { read(track(data), true) }
        }
        val publicFile = file.replace("full", "other")
        val html = track("$direct,${media(denied, transcoding(publicFile))}")
        assertEquals(publicFile, read(html, true)?.asset)
    }

    @Test fun mimetypeProtocolAddressAndPathMustAgree() {
        for (candidate in listOf(transcoding(file, mime = "audio/mp4"), transcoding(file, play = "hls"),
                transcoding(file.replace("mp3", "jpg")), transcoding(file.replace("mp3", "m3u8")),
                transcoding("$file?signature=temporary"), transcoding("$file?target=other"),
                transcoding("$file#other"), transcoding(file.replace("full", "%2E%2E/full")),
                transcoding(file.replace("full", "api/full")), transcoding(file.replace("sndcdn.com", "sndcdn.com.example.org"))))
            assertNull(candidate, read(track(media(candidate))))
    }

    @Test fun aMatchingRecordingCanAdvertiseItsPublicAudioInStructuredData() {
        val html = json("""{"@type":"WebPage","url":"$page","mainEntity":{
            "@type":["CreativeWork","MusicRecording"],"name":"Concert","duration":"PT3M",
            "allowDownload":true,"byArtist":{"@type":"MusicGroup","name":"Players"},
            "audio":{"@type":"AudioObject","contentUrl":"$file","encodingFormat":"audio/mpeg"}}}""")
        val row = checkNotNull(read(html))
        assertEquals(file, row.asset)
        assertEquals("Players", row.author)
        assertEquals(180, row.seconds)
        assertTrue(checkNotNull(read(html.replace(""""allowDownload":""", """"isPreview":true,"allowDownload":"""))).preview)
        assertNull(read(html.replace(""""allowDownload":true,""", "")))
        assertNull(read(html.replace(page, "$page-other")))
        assertNull(read(html.replace(""""contentUrl":""", """"url":"$page-other","contentUrl":""")))
        assertNull(read(html.replace(""""contentUrl":""", """"embedUrl":"$widget-other","contentUrl":""")))
        assertNull(read(html + html.replace(file, file.replace("full", "other"))))
        assertThrows(ProtectedMedia::class.java) {
            read(html.replace(""""contentUrl":""", """"has_drm":true,"contentUrl":"""), true)
        }
    }

    @Test fun onlyAnExplicitDownloadActionForThisRecordingCanNameAFile() {
        val html = json("""{"@type":"MusicRecording","url":"$page","name":"Concert",
            "potentialAction":{"@type":"DownloadAction","object":{"url":"$page"},
                "target":{"@type":"EntryPoint","urlTemplate":"$file"}}}""")
        assertEquals(file, read(html)?.asset)
        assertNull(read(html.replace("DownloadAction", "ListenAction")))
        assertNull(read(html.replace(""""object":{"url":"$page"""", """"object":{"url":"$page-other"""")))
        assertNull(read(html.replace("EntryPoint", "WebPage")))
        assertNull(read(html.replace(file, endpoint)))
        val denied = html.replace("EntryPoint\"", "EntryPoint\",\"requiresLogin\":true")
        assertThrows(ProtectedMedia::class.java) { read(denied, true) }
    }

    @Test fun anOfficialWidgetMustIdentifyTheMatchingPublicTrack() {
        val html = json("""{"@type":"AudioObject","url":"$page","name":"Concert",
            "contentUrl":"$file","embedUrl":"$widget"}""")
        assertNull(read(html))
        assertEquals(listOf(page), assertThrows(PublicPlayers::class.java) { read(html, true) }.links)
        for (other in listOf("$widget-other", "$widget&id=42", page, endpoint, "https://example.org/")) {
            assertNull(other, read(html.replace(widget, other), true))
        }
        assertNull(read(html.replace(""""url":"$page"""", """"url":"$page-other""""), true))
    }

    @Test fun aSetCanFillOnlyAnExplicitIdWithOneUnambiguousSiblingAndKeepsItsSlots() {
        val rows = """{"hydratable":"playlist","data":{"permalink_url":"$album","title":"Set",
            "tracks":[{"id":2},{"id":3},{"id":4},{"id":5},{"id":6,"sharing":"private"},
                {"title":"Last","permalink_url":"$page-last"}]}}"""
        fun sibling(id: Int, name: String, extra: String = "") =
            song(""""id":$id$extra""", """"permalink_url":"$page-$name","title":"$name"""")
        val html = script(sibling(99, "Suggestion"), sibling(2, "First"), rows, sibling(2, "First"),
            sibling(3, "Hidden", ""","sharing":"private""""), sibling(4, "Conflict"), sibling(4, "Different"),
            sibling(6, "Forbidden"))
        val doc = checkNotNull(NativeMusic.document(album, html))
        val first = checkNotNull(doc.collection(1, 5))
        assertEquals(5, first.received)
        assertEquals(6, first.count)
        assertEquals("$page-First", first.clips.single().url)
        assertEquals("Last", doc.collection(6, 1)?.clips?.single()?.title)
        val hidden = html.replace(rows, rows.replace(""""id":2}""", """"id":2,"permalink_url":"$page-wrong"}"""))
        assertTrue(checkNotNull(NativeMusic.document(album, hidden)?.collection(1, 5)).clips.isEmpty())
    }

    @Test fun structuredSetsPreserveSparsePositionsAndNeverBindToARecommendation() {
        val html = json("""{"@type":"MusicAlbum","url":"$album","name":"Set",
            "track":{"@type":"ItemList","numberOfItems":5,"itemListElement":[
                {"@type":"ListItem","position":5,"item":{"@type":"MusicRecording","url":"$page-last","name":"Last"}},
                {"@type":"ListItem","position":1,"item":{"@type":"MusicRecording","url":"$page","name":"First"}},
                {"@type":"ListItem","position":2,"item":{"@type":"MusicRecording","url":"$page-private",
                    "name":"Other","sharing":"private"}}]}}""")
        fun collection(source: String, offset: Int = 1) = NativeMusic.document(album, source)?.collection(offset, 3)
        val first = checkNotNull(collection(html))
        assertEquals(5, first.count)
        assertEquals(3, first.received)
        assertEquals(page, first.clips.single().url)
        assertEquals("$page-last", collection(html, 4)?.clips?.single()?.url)
        assertNull(collection(html.replace(""""position":2""", """"position":1""")))
        assertNull(collection(html.replace(""""numberOfItems":5""", """"numberOfItems":5001""")))
        assertNull(collection(html.replace(album, "$album-other")))
        assertNull(collection("<aside>$html</aside>"))
    }

    @Test fun profileSectionsRedirectsAndClientParametersAreNotSongs() {
        for (path in listOf("quartet/spotlight", "stations/concert", "tracks/song", "api/link",
                "quartet/track?client_id=foo", "quartet/track?redirect=https://example.org/")) {
            assertNull(path, musicPageLink("https://soundcloud.com/$path"))
        }
        assertEquals(page, musicPageLink("$page?in=quartet%2Fsets%2Fopen-list")?.url)
    }
}
