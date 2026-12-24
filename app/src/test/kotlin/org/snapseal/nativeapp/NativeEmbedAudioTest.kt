package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class NativeEmbedAudioTest {
    private val domain = "djpunjab.com"
    private val page = "https://www.$domain/song/film-240"
    private val artist = "https://music.$domain/audio/museum/film-240"
    private val intro = """<meta property="og:title" content="Public concert">
        <meta property="og:image" content="/cover.jpg">"""
    private val low = """<a download href="$artist-128kbps.mp3">128 Kbps</a>"""
    private val high = """<a download href="$artist-320kbps.mp3">320 Kbps</a>"""

    private fun read(tags: String, site: String = domain) = NativeEmbed.inspect(
        page.replace(domain, site), (intro + "<main>$tags</main>").replace(domain, site))?.direct

    @Test fun aSingleTrackOffersAllItsDeclaredAudioBitrates() {
        for (site in listOf("djpunjab.com", "atozmp3.co", "freshmaza.info", "wapking.com")) {
            val data = checkNotNull(read(low + high + low, site))
            val formats = data.getJSONArray("formats").items()
            assertEquals(listOf(320, 128), formats.map { it.getInt("abr") })
            assertEquals(2, formats.map { it.text("format_id") }.distinct().size)
            assertTrue(formats.all { it.text("vcodec") == "none" && it.text("ext") == "mp3" })
            assertEquals("Public concert", data.text("title"))
            assertEquals("https://www.$site/cover.jpg", data.text("thumbnail"))
            assertNotNull(data.manualEmbedId())
            assertEquals(data.manualEmbedId(), read(high + low, site)?.manualEmbedId())
            assertEquals(data.manualEmbedId(), read(high, site)?.manualEmbedId())
            assertNotEquals(data.manualEmbedId(), read(high.replace("film-240", "film-241"), site)?.manualEmbedId())
        }
    }

    @Test fun sourceIdentityIncludesEveryOtherQueryFieldAndTheEntirePath() {
        val a = """<a href="/music/show.mp3?track=12&amp;bitrate=128" data-bitrate="128">MP3</a>"""
        val b = """<a href="/music/show.mp3?bitrate=320&amp;track=12" data-bitrate="320">MP3</a>"""
        assertEquals(2, read(a + b)?.getJSONArray("formats")?.length())
        assertNull(read(a + b.replace("track=12", "track=13")))
        assertNull(read(low + high.replace("film-240", "film-241")))
        assertNull(read(low + high.replace("music.", "files.")))
        assertNull(read(low + high.replace("museum/", "other/")))
        val separated = (low + high).replace("240-", "240%20")
        assertEquals(2, read(separated)?.getJSONArray("formats")?.length())
    }

    @Test fun conflictingLabelsMixedSamplesAndUnexpectedDestinationsAreRejected() {
        for (tag in listOf(high.replace("320 Kbps", "128 Kbps"), high.replace("320", "512"),
                high.replace("320kbps", "320kbps-128kbps"), high.replace("$domain/", "$domain.example/"),
                high.replace("https:", "http:"), high.replace(".mp3", ".mp3?authkey=private"),
                high.replace("audio/", "redirect/"), high.replace("audio/", "music/../audio/"),
                high.replace("audio/", "music%2Faudio/"))) assertNull(tag, read(tag))
        assertNull(read(low + high.replace("320 Kbps", "Preview 320 Kbps")))
        assertNull(read(low.repeat(17)))
        val sample = checkNotNull(read(low.replace("128 Kbps", "Preview 128 Kbps")))
        assertTrue(sample.getBoolean("snap_preview"))
        assertTrue(sample.text("title").startsWith("Vista previa · "))
    }

    @Test fun visibleDownloadButtonsWinOverAnAudioTeaserAndIgnoreRelatedRows() {
        val other = high.replace("film-240", "other-film")
        val tags = """<audio src="/preview/demo.mp3"></audio>
            <aside>$other</aside><section hidden>$other</section><form>$other</form>$low$high"""
        val rows = checkNotNull(read(tags)).getJSONArray("formats").items()
        assertEquals(2, rows.size)
        assertTrue(rows.all { "film-240" in it.text("url") })
        assertThrows(ProtectedMedia::class.java) { read("""<div data-allow-download="false">$high</div>""") }
        assertThrows(ProtectedMedia::class.java) { read("""<audio controlslist="nodownload"></audio>$low$high""") }
    }

    @Test fun existingSingleUnlabelledPublicDownloadIsStillUsable() {
        val row = checkNotNull(read("""<a download href="/audio/recording.mp3">Save</a>"""))
        assertEquals("https://www.$domain/audio/recording.mp3", row.getJSONArray("formats").items().single().text("url"))
    }
}
