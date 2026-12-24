package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Static episode documents. No public site, account or CDN access. */
class NativeOpenMusicEpisodeTest {
    private val address = "https://play.anghami.com/episode/42851"
    private val official = "https://play.anghami.com/embed/episode/42851"
    private val track = "https://media.anghami.com/episodes/planet.mp3"
    private val another = "https://media.anghami.com/episodes/other.mp3"
    private val origin = requireNotNull(NativeOpenMusic.link(address))
    private val canonical = """<link rel="canonical" href="$address">"""
    private val title = """<meta property="og:title" content="Planeta">"""

    private fun ld(value: Any) = """<script type="application/ld+json">$value</script>"""
    private fun episode() = JSONObject().put("@type", "PodcastEpisode").put("@id", "$address#episode")
        .put("name", "Planeta").put("duration", "PT3M7S")
        .put("author", JSONObject().put("@type", "Organization").put("name", "Laboratorio"))
    private fun audio(url: String = track) = JSONObject().put("@type", "AudioObject")
        .put("contentUrl", url).put("encodingFormat", "audio/mpeg").put("duration", "PT187S")
    private fun card(body: String) = requireNotNull(openMusicPage(origin, canonical + title + body))

    @Test fun headingAndCreditedArtistStopAtTheNextSection() {
        val source = """$canonical<title>La luz de los planetas | Listen on Anghami</title>
            <main><h1>La luz de los pla...</h1>
            <a href="/artist/3523">Observatorio</a><h2>More</h2>
            <a href="/artist/4567">Otra persona</a><time>54 min</time></main>"""
        val page = requireNotNull(openMusicPage(origin, source))
        assertEquals("La luz de los planetas", page.title)
        assertEquals("Observatorio", page.artist)
        assertEquals(0, page.seconds)
        assertNull(page.downloadDocument())
        assertNull(openMusicPage(origin, source.replace(canonical, "")))
        assertNull(openMusicPage(origin, source.replace("42851", "56545")))
        assertNull(openMusicPage(origin, "<div id='root'></div>"))
    }

    @Test fun structuredEpisodeCanIdentifyItselfWithoutAHeadLinkAndBindsItsOwnAudio() {
        val record = episode().put("@type", JSONArray().put("CreativeWork").put("https://schema.org/PodcastEpisode"))
            .put("embedUrl", "$official?autoplay=1").put("allowDownload", true)
            .put("encoding", JSONArray().put(audio()).put(audio(another).put("url", address + "1")))
        val web = JSONObject().put("@type", "WebPage").put("url", address).put("mainEntity", record)
            .put("recommendations", JSONArray().put(episode().put("contentUrl", another)))
        val page = requireNotNull(openMusicPage(origin, ld(web)))
        assertEquals("Planeta", page.title)
        assertEquals("Laboratorio", page.artist)
        assertEquals(187, page.seconds)
        assertEquals(official, page.player)
        assertEquals(track, page.downloads.single().url)
        assertNull(openMusicPage(origin, ld(web.put("url", address + "1"))))
    }

    @Test fun successfulResponseIsSharedByThePlayerAndQueueWithAStableFileSelection() = runBlocking {
        fun data(file: String) = card(ld(episode().put("associatedMedia", audio(file).put("canDownload", true))))
        val page = data(track)
        val reply = NativeOpenMusic.extract(address) { page }
        val choice = reply.getJSONArray("formats").getJSONObject(0).text("format_id")
        val media = requireNotNull(NativeResolver(false, false).normalize(address, reply, "native-public", 0))
        assertTrue(media.formats.single().audio)
        assertEquals(track, media.streams.single().url)
        assertEquals(track, media.nativePlan(media.formats.single(), false)?.primary?.source?.url)
        fun selection(file: String) = requireNotNull(data(file).downloadDocument()).getJSONArray("formats")
            .getJSONObject(0).text("format_id")
        assertEquals(choice, selection(track))
        assertNotEquals(choice, selection(another))
        val fresh = NativeOpenMusic.extract(address) { data(another) }
        val changed = requireNotNull(NativeResolver(false, false).normalize(address, fresh, "native-public", 0))
        assertNotEquals(media.clip.pageSource, changed.clip.pageSource)
        assertNull(changed.nativePlan(media.formats.single(), false))
    }

    @Test fun episodeActionsUseOnlyTheirLiteralTargetAndExactSubject() {
        val entry = JSONObject().put("@type", "EntryPoint").put("urlTemplate", track)
        val action = JSONObject().put("@type", "DownloadAction").put("target", entry).put("object", address)
        fun offer() = card(ld(episode().put("potentialAction", action))).downloadDocument()
        assertEquals(track, requireNotNull(offer()).getJSONArray("formats").getJSONObject(0).text("url"))
        action.put("object", address + "0")
        assertNull(offer())
        action.put("object", address).put("@type", "ListenAction")
        assertNull(offer())
        action.put("@type", "DownloadAction").put("actionStatus", "FailedActionStatus")
        assertNull(offer())
        action.remove("actionStatus")
        entry.put("url", another)
        assertNull(offer())
        entry.put("url", track).put("isSample", true)
        assertNull(offer())
        entry.put("isSample", false).put("requiresSubscription", true)
        assertThrows(ProtectedMedia::class.java) { offer() }
    }

    @Test fun conflictingOrUnrelatedEpisodeDeclarationsDoNotExposeFiles() {
        fun allowed() = episode().put("canDownload", true).put("audio", audio())
        for (record in listOf(allowed().put("episodeId", "555555"), allowed().put("url", address + "0"),
            allowed().put("mainEntityOfPage", JSONObject().put("@id", address + "1")),
            allowed().put("audio", audio().put("episode_id", "555555")),
            allowed().put("audio", audio().put("encodingFormat", "video/mp4")),
            allowed().put("audio", audio().put("duration", 12)),
            allowed().put("audio", audio().put("isPreview", true)),
            allowed().put("audio", audio().put("isPreviewOnly", 1)),
            allowed().put("audio", audio().put("previewUrl", track)))) {
            assertNull(card(ld(record)).downloadDocument())
        }
        assertNull(card(ld(allowed()) + ld(allowed().put("name", "Another"))).downloadDocument())
        assertNull(card("""<aside>${ld(allowed())}</aside>""").downloadDocument())
        assertNull(card("""<span>Exclusive</span>${ld(allowed())}""").downloadDocument())
    }

    @Test fun visibleEpisodeControlsNeverBorrowANeighbouringEntryOrAPlayerSource() {
        val button = """<a download type="audio/mpeg" href="$track">Audio</a>"""
        val media = """<main data-episode-id="42851">$button<h2>Up next</h2>
            <section data-episode-id="55555"><a download href="$another">Más</a></section></main>"""
        assertEquals(track, card(media).downloads.single().url)
        assertNull(card(media.replace("42851", "12343")).downloadDocument())
        assertNull(card(media.replace("Audio", "Preview")).downloadDocument())
        assertNull(card(media.replace("download type", "disabled download type")).downloadDocument())
        assertNull(card("""<audio src="$track"></audio><meta property="og:audio" content="$track">""")
            .downloadDocument())
        val officialPage = card("""<iframe src="$official"></iframe><audio src="$track"></audio>""")
        assertEquals(official, officialPage.player)
        assertNull(officialPage.downloadDocument())
    }

    @Test fun accessRefusalOrDrmIsTerminalRegardlessOfThePlayer() {
        for (field in listOf("hasDrm", "requiresSubscription", "ageVerificationRequired", "isPremium",
            "requiresLogin", "isExclusive", "downloadDisabled")) {
            val record = episode().put("allowDownload", true).put("audio", audio().put(field, true))
            assertThrows(ProtectedMedia::class.java) { card(ld(record)) }
        }
        val control = """<main data-episode-id="42851" data-download-enabled="false">
            <a download href="$track">Audio</a></main>"""
        assertThrows(ProtectedMedia::class.java) { card(control) }
        assertThrows(ProtectedMedia::class.java) {
            card(ld(episode().put("allowDownload", true).put("audio", audio().put("isDownloadable", false))))
        }
    }
}
