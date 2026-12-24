package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MusicSearchTest {
    private val item = """{"musicResponsiveListItemRenderer":{
        "playlistItemData":{"videoId":"abcdefghijk"},
        "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[
            {"url":"https://yt3.googleusercontent.com/thumb","width":120},
            {"url":"https://tracker.example.com/huge","width":8192},
            {"url":"https://i.ytimg.com/vi/abcdefghijk/sample.jpg","width":640}
        ]}}},
        "flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Un título"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
                {"text":"Autora","navigationEndpoint":{"browseEndpoint":{"browseId":"UC1234567890123456789012"}}},
                {"text":" • "},{"text":"Álbum","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_sample"}}},
                {"text":" • "},{"text":"1:20:39"}
            ]}}}
        ]
    }}"""
    private fun shelf(rows: String, cursor: String = "page_2") = """{
        "contents":[$rows],
        "continuations":[{"nextContinuationData":{"continuation":"$cursor"}}]
    }"""

    @Test fun publicRowsPreserveCreatorTimestampAndBestPermittedCover() {
        val s = shelf("$item,$item")
        val page = checkNotNull(parseSongPage(JSONObject("""{"contents":{"tabbedSearchResultsRenderer":{
            "tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
               {"otherRenderer":{}},{"musicShelfRenderer":$s}
            ]}}}}]}}}""")))
        val clip = page.songs.single()
        assertEquals("Un título", clip.title)
        assertEquals("Autora", clip.author)
        assertEquals("https://www.youtube.com/channel/UC1234567890123456789012", clip.channelUrl)
        assertEquals(4839, clip.seconds)
        assertEquals("https://i.ytimg.com/vi/abcdefghijk/sample.jpg", clip.cover)
        assertEquals("https://music.youtube.com/watch?v=abcdefghijk", clip.url)
        assertEquals("page_2", page.cursor)
    }

    @Test fun continuationIgnoresBrokenRowsAndOversizedTokens() {
        val s = shelf(item.replace("abcdefghijk", "bad/identifier") + "," + item, "s".repeat(8193))
        val result = parseSongPage(JSONObject("""{"continuationContents":{"musicShelfContinuation":$s}}"""))
        assertNull(result?.cursor)
        assertEquals(1, result?.songs?.size)
        assertNull(parseSongPage(JSONObject("""{"contents":{"unexpected":true}}""")))
    }

    @Test fun fallbackImageOnlyForValidMusicId() {
        val clip = Clip("https://music.youtube.com/watch?v=abcdefghijk", "Overview")
        assertTrue(songCoverFallback(clip).cover.endsWith("/abcdefghijk/hqdefault.jpg"))
        assertEquals("", songCoverFallback(clip.copy(url = clip.url + "bad")).cover)
        assertEquals("", songCoverFallback(clip.copy(url = "https://example.com/?v=abcdefghijk")).cover)
    }
}
