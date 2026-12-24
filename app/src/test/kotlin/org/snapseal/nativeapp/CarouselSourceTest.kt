package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CarouselSourceTest {
    @Test fun webDeclarationsRespectDisabledDownloadsAndAccessFlags() {
        val html = """<video src="https://example.org/film.mp4"></video>"""
        val page = "https://example.org/post"
        for (denied in listOf(
            html.replace("<video", """<video controlslist="nofullscreen NoDownload""""),
            """<input type="password">""" + html,
            """<meta itemprop="isAccessibleForFree" content="false">""" + html,
            """<script type="application/ld+json">{"isAccessibleForFree": false}</script>""" + html
        )) assertThrows(ProtectedMedia::class.java) { PageMedia.parse(denied, page) }
        assertTrue(PageMedia.parse(html, "https://example.org/account").isEmpty())
        assertEquals(1, PageMedia.parse(html, page).size)
        val json = """<script type="application/ld+json">{"@type":["Thing","VideoObject"],"contentUrl":"/file.mp4"}</script>"""
        assertEquals("https://example.org/file.mp4", PageMedia.parse(json, page).single().url)
    }

    @Test fun videosInMixedCarouselUseOriginalPositionsEvenWhenDownloadingInBulk() {
        val page = "https://www.threads.com/@sample/post/Post1"
        fun video(number: Int) = JSONObject().put("media_type", 2)
            .put("video_versions", JSONArray().put(JSONObject().put("url",
                "https://public.fbcdn.net/$number.mp4?expires=42").put("height", 1280)))
        val post = JSONObject().put("user", JSONObject().put("username", "sample"))
            .put("code", "Post1")
            .put("carousel_media", JSONArray().put(video(1)).put(JSONObject().put("media_type", 1)).put(video(3)))
        val sources = PageMedia.parse("""<script type="application/json">{"require":[$post]}</script>""", page)
        val resolved = ThreadMedia.carousel(sources, page, 0, true)!!
        assertEquals(listOf(1, 3), resolved.parts.map { it.clip.itemIndex })
        val part = ThreadMedia.carousel(sources, page, 3, true)!!
        val local = decodeClip(part.clip.encodeClip())
        assertEquals("threads-2", local.pageSource)
        assertEquals(3, local.itemIndex)
        assertFalse(local.encodeClip().toString().contains("expires"))
        assertNull(ThreadMedia.carousel(sources, page, 2, true))
        assertTrue(part.streams.single().url.contains("3.mp4"))
        assertEquals(3, part.formats.first().playlistIndex)
        assertEquals("threads-2", batchFormats(true).first().forClip(local).pageSource)
        assertNull(ThreadMedia.carousel(sources, "https://other.example/@sample/post/Post1", 0, true))
    }
}
