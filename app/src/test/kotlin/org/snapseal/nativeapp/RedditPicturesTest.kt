package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class RedditPicturesTest {
    private val post = "https://www.reddit.com/r/nature/comments/abc123/park/"
    private val first = "https://i.redd.it/photo1.jpg"
    private val last = "https://preview.redd.it/photo2.webp?width=1000"
    private val carousel = """<shreddit-post id="t3_abc123" post-type="gallery" post-title="Parque" author="foto">
        <img src="https://i.redd.it/avatar.png">
        <gallery-carousel><img src="$first"><img src="$last">
          <img src="https://different.example/test.png"></gallery-carousel>
        <shreddit-comment><gallery-carousel><img src="https://i.redd.it/comment.png"></gallery-carousel></shreddit-comment>
        <aside><gallery-carousel><img src="https://i.redd.it/recommendation.jpg"></gallery-carousel></aside>
    </shreddit-post>"""

    private fun pictures(html: String, page: String = post): List<Clip> {
        val result = PostPictures()
        NativeBroadcast.inspect(page, html, result)
        return result.photos
    }

    @Test fun exactPostGalleryReadsOnlyFirstPartyMedia() {
        val files = pictures(carousel)
        assertEquals(listOf(first, last), files.map { it.cover })
        assertEquals(listOf(1, 2), files.map { it.itemIndex })
        assertEquals(setOf("Parque"), files.map { it.title }.toSet())
        assertEquals(setOf("foto"), files.map { it.author }.toSet())
        assertTrue(pictures(carousel.replace("t3_abc123", "t3_else")).isEmpty())
        assertTrue(pictures(carousel.replace("gallery\"", "video\"")).isEmpty())
    }

    @Test fun canonicalImageRouteAcceptsOnlyItsOwnOrigin() {
        val html = """<shreddit-post post-id="t3_abc123" post-type="image" post-title="Parque" content-href="$first">
            <img src="$last"></shreddit-post>"""
        assertEquals(first, pictures(html, "https://redd.it/abc123").single().cover)
        assertTrue(pictures(html.replace(first, "https://foreign.example/photo.jpg")).isEmpty())
        assertTrue(pictures(html.replace(first, "$first?token=example")).isEmpty())
        assertTrue(pictures(html.replace(first, "https://i.redd.it/clip.mp4")).isEmpty())
    }

    @Test fun hiddenBlockedAndAgeRestrictedMediaAreExcluded() {
        assertTrue(pictures(carousel.replace("<gallery-carousel>", "<gallery-carousel hidden>")).isEmpty())
        for (denial in listOf("data-download-enabled=\"false\"", "over-18", "data-requires-login", "nsfw")) {
            assertThrows(ProtectedMedia::class.java) { pictures(carousel.replace("post-type=", "$denial post-type=")) }
        }
    }
}
