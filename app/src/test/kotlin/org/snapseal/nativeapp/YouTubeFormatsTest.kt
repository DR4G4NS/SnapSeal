package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class YouTubeFormatsTest {
    private val page = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
    private fun sample(suffix: String = ""): Media {
        val rows = JSONArray()
        for (h in listOf(360, 720)) rows.put(JSONObject()
            .put("format_id", "v$h$suffix").put("protocol", "https").put("height", h)
            .put("url", "https://media.example.org/$h.mp4").put("ext", "mp4")
            .put("vcodec", "avc1").put("acodec", "none"))
        rows.put(JSONObject().put("format_id", "a$suffix").put("abr", 128).put("protocol", "https")
            .put("url", "https://media.example.org/audio.m4a").put("ext", "m4a")
            .put("language","es").put("vcodec","none").put("acodec","mp4a"))
        return Metadata.read(JSONObject().put("formats", rows).put("title","Ejemplo").put("duration", 5),
            page, true)
    }

    @Test fun onlySinglePublicVideoRequestsAreEligible() {
        assertTrue(singleProgressivePage(page, 0))
        assertTrue(singleProgressivePage("https://youtu.be/aqz-KE-bpKQ?feature=shared", 0))
        assertFalse(singleProgressivePage(page, 1))
        for (other in listOf("$page&list=public", "$page&token=private", "$page#comment",
            page.replace("www.", "music.") + "&list=X", page.replace("watch?v=", "shorts/") + "?t=3",
            page.replace("watch?v=", "live/"), page.replace("youtube.com", "youtube.com.example.org")))
            assertFalse(other, singleProgressivePage(other, 0))
    }

    @Test fun sharedShortsAndMusicKeepTheirOwnAddressAndConfirmedVideoInTheQueue() {
        val source = JSONObject().put("extractor", "youtube").put("id", "aqz-KE-bpKQ").put("webpage_url", page)
        val base = sample()
        val offers = NativeOffers(scope = null)
        val pages = listOf(page, page.replace("www.", "music."), page.replace("watch?v=", "shorts/"))
        for (url in pages) {
            val alias = url + (if ('?' in url) "&" else "?") + "si=shared"
            assertTrue(singleProgressivePage(alias, 0))
            assertTrue(source.identifiesPublicVideo(alias))
            val offer = base.requestedAt(url).publicWatchOffer(true)!!
            assertEquals(url, offer.clip.url)
            offers.remember(offer, false)
            val task = Transfer(java.util.UUID.randomUUID().toString(), "Vídeo", alias, offer.formats.first { !it.audio })
            val read = Transfer.decode(task.encode())
            assertEquals(alias, read.url)
            assertEquals(WATCH_OFFER, read.format.pageSource)
            assertNotNull(offer.nativePlan(read.format, true))
        }
        for (url in pages) assertEquals(url, offers.recent(url, 0, false, "")!!.clip.url)
        for ((field, value) in listOf("extractor" to "generic", "id" to "wrongID1234",
                "webpage_url" to page.replace("aqz-KE-bpKQ", "wrongID1234"),
                "webpage_url" to "https://youtube.com.invalid/watch?v=aqz-KE-bpKQ",
                "entries" to JSONArray())) {
            assertFalse(field, JSONObject(source.toString()).put(field, value).identifiesPublicVideo(page))
        }
    }

    @Test fun everyEarlyOptionMustHaveAPlanAndRemainBoundToItsOwnSource() {
        val full = sample()
        val quick = checkNotNull(full.publicWatchOffer(true))
        assertTrue(quick.canExpandFormats)
        for (format in quick.formats + quick.additional) {
            assertEquals(WATCH_OFFER, format.pageSource)
            assertNotNull(format.label, quick.nativePlan(format, true))
            assertNull(full.nativePlan(format, true))
        }
        assertNull(full.copy(nativeStreams = emptyMap()).publicWatchOffer(true))
        assertNull(full.copy(clip = full.clip.copy(live = true)).publicWatchOffer(true))
        assertNull(full.copy(parts = listOf(full)).publicWatchOffer(true))
        assertNull(full.copy(formats = full.formats.filterNot { it.audio }).publicWatchOffer(true))
        assertNull(full.publicWatchOffer(false))
    }

    @Test fun rememberingAQualityAcceptsTheExactRowAndNeverDropsLanguagesOrCaptions() {
        val table = checkNotNull(sample().publicWatchOffer(true))
        val row = table.formats.first { it.label.startsWith("720p") }
        val preference = YouTubeFormatPreferences(row.label, "", "")
        assertTrue(YouTubeFormatPreferences("", "", "").accepts(table))
        assertTrue(preference.accepts(table))
        val remaining = table.copy(formats = table.formats - row)
        assertFalse(preference.accepts(remaining))
        assertTrue(preference.accepts(remaining.copy(additional = listOf(row))))
        assertFalse(YouTubeFormatPreferences("720p · diferente", "", "").accepts(table))
        assertFalse(YouTubeFormatPreferences(row.label, "es", "").accepts(table))
        assertFalse(YouTubeFormatPreferences(row.label, "", "pt").accepts(table))
        assertFalse(YouTubeFormatPreferences("", "fr", "en").allowBasic)
    }

    @Test fun bothOffersAndAConfirmedQualityAreIndependent() {
        val first = checkNotNull(sample().publicWatchOffer(true))
        val second = sample("renewed")
        val offers = NativeOffers(scope = null)
        offers.remember(first, false)
        offers.remember(second, false)
        val preference = QualityPreference.VIDEO_720.request(null, "es")!!
        val task = Transfer(java.util.UUID.randomUUID().toString(), "Título", page, preference).resolveQuality(first)
        val read = Transfer.decode(task.encode())
        assertEquals(WATCH_OFFER, read.format.pageSource)
        assertSame(second, offers.recent(page, 0, false, ""))
        assertSame(first, offers.take(page, read.format, false))
        assertSame(second, offers.take(page, second.formats.first(), false))
        val renewed = checkNotNull(second.publicWatchOffer(true))
        assertEquals(720, renewed.nativePlan(read.format, true)?.primary?.height)
    }

    @Test fun expandedTableKeepsTheFilenameLanguageSubtitleAndContainer() {
        val fast = sample().publicWatchOffer(true)!!
        val original = fast.formats.first { it.label.startsWith("720p") }
        val text = Subtitle("es", "Español", "https://example.org/old.vtt")
        val picked = SelectedDownload(original, fast.tracks.single(), text, "Título que escribí")
        val newText = text.copy(url = "https://example.org/subtitles.vtt")
        val full = sample("renewed").copy(subtitles = listOf(newText))
        val next = checkNotNull(full.matchSelection(picked))
        assertEquals("Título que escribí", next.title)
        assertEquals("es", next.language?.language)
        assertNotEquals(original.selector, next.format.selector)
        assertEquals(original.label, next.format.label)
        assertEquals(newText, next.caption)
        assertNotNull(full.nativePlan(next.format.withOptions(next.language, next.caption)!!, true))
        assertNull(full.copy(tracks = emptyList()).matchSelection(picked))
        assertNull(full.copy(subtitles = listOf(newText.copy(auto = true))).matchSelection(picked))
        assertNull(full.copy(formats = full.formats.filterNot { it.label == original.label }).matchSelection(picked))
    }
}
