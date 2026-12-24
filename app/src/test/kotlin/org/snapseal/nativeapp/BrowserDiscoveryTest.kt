package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** All responses and addresses here are synthetic. Nothing opens a socket. */
class BrowserDiscoveryTest {
    private val page = "https://snapseal.invalid/public"

    @Test fun playingSourceWinsAndShowsTheDeclaredQualityAndDuration() {
        val found = parseBrowserSources("""{
          "media":[
            {"kind":"link","url":"$page/movie.mp4","title":"Copia"},
            {"kind":"audio","url":"$page/band.mp3","height":1080,"seconds":-1},
            {"kind":"video","url":"$page/movie.mp4","title":"Directo","playing":true,"height":720,"seconds":83},
            {"kind":"video","url":"$page/poster","height":70000,"seconds":999999999}
          ]}""", page).media
        assertEquals(3, found.size)
        assertEquals("Directo", found.first().item.title)
        assertTrue(found.first().playing)
        assertEquals(720, found.first().height)
        assertEquals(83, found.first().item.seconds)
        assertTrue(found[1].audio)
        assertEquals(0, found[1].height)
        assertEquals(0, found[1].item.seconds)
        assertEquals(0, found[2].height)
        assertEquals(0, found[2].item.seconds)
    }

    @Test fun knownPlayersAreAcceptedButLookalikesAndOtherFramesAreIgnored() {
        val media = pageMedia("""[
          {"kind":"embedded","url":"https://www.vidio.com/embed/123-clip"},
          {"kind":"embedded","url":"https://www.vidio.com.example.org/embed/123-clip"},
          {"kind":"embedded","url":"https://www.vidio.com/ads/123"},
          {"kind":"embedded","url":"https://www.youtube.com/embed/demo"},
          {"kind":"embedded","url":"https://example.org/embed/demo"},
          {"kind":"link","url":"https://example.org/movie.m3u8"},
          {"kind":"link","url":"https://example.org/view"}
        ]""", page)
        assertEquals(listOf("www.vidio.com", "www.youtube.com", "example.org"), media.map { it.item.author })
        assertTrue(media[0].embedded && media[1].embedded && !media.last().embedded)
    }

    @Test fun picturesIncludeVisibleArtworkAndKeepItsSourceTitle() {
        val found = parseBrowserSources("""{
          "pictures":[
            {"kind":"background","url":"$page/gallery/1","title":"Foto","width":400,"height":250},
            {"kind":"image","url":"$page/gallery/1","width":400,"height":250},
            {"kind":"background","url":"$page/tiny","width":120,"height":250},
            {"kind":"poster","url":"$page/poster"},
            {"kind":"link","url":"$page/image.jpg"},
            {"kind":"link","url":"$page/redirect"},
            {"kind":"poster","url":"$page/file.apk"}
          ]}""", page).pictures
        assertEquals(listOf("$page/gallery/1", "$page/poster", "$page/image.jpg"), found.map { it.cover })
        assertEquals("Foto", found.first().title)
        assertEquals(page, found.first().url)
    }

    @Test fun pageAndAssetMustBothBePublic() {
        val sample = """{"media":[{"kind":"video","url":"$page/video.mp4"}],
            "pictures":[{"kind":"poster","url":"$page/still.jpg"}]}"""
        for (url in listOf("$page/login/entry", "$page/inbox/a", "$page/private/file", "$page/messages/a",
            "$page/auth", "$page/v?access_token=demo", "$page/v?%74oken=demo", "$page/v?X-Amz-Date=demo",
            "$page/v?hdnea=demo", "$page/v?email=demo", "$page/v#session=demo", "https://x@host.invalid/v",
            "blob:$page/v", "file:///none.mp4", "http://example.org/v", "https://127.0.0.1/a")) {
            assertNull(url, screenAsset(url))
            assertFalse(url, screenPageAllowed(url))
            assertEquals(url, BrowserSources(), parseBrowserSources(sample, url))
        }
        assertNull(rememberedUrl("$page/inbox/a"))
        assertNull(rememberedUrl("$page/file?x-goog-date=demo"))
        assertEquals("$page/photo?width=600", screenAsset("$page/photo?width=600"))
        assertEquals(1, parseBrowserSources(sample, page).media.size)
        assertEquals(BrowserSources(blocked = true),
            parseBrowserSources(sample.replaceFirst("{", """{"blocked":true,"""), page))
    }

    @Test fun candidateListsAndJsonLengthHaveUpperBounds() {
        val media = (1..80).joinToString { """{"kind":"video","url":"$page/$it.mp4"}""" }
        val pictures = (1..80).joinToString { """{"kind":"poster","url":"$page/$it.jpg"}""" }
        val source = parseBrowserSources("""{"media":[$media],"pictures":[$pictures]}""", page)
        assertEquals(32, source.media.size)
        assertEquals(60, source.pictures.size)
        assertEquals(BrowserSources(), parseBrowserSources("""{"media":[$media]}""" + " ".repeat(500_000), page))
        assertEquals(BrowserSources(), parseBrowserSources(null, page))
        assertEquals(BrowserSources(), parseBrowserSources("{", page))
    }
}
