package org.snapseal.nativeapp

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeSearchTest {
    private fun row(id: Int) = JSONObject().put("videoRenderer", JSONObject()
        .put("videoId", id.toString().padStart(11, '0'))
        .put("title", JSONObject().put("simpleText", "Clip $id")).put("lengthSeconds", 9))
    private fun section(start: Int, command: String = SEARCH_PATH) = JSONArray()
        .put(JSONObject().put("itemSectionRenderer", JSONObject().put("contents",
            JSONArray().put(row(start)).put(row(start + 1)).put(row(start)))))
        .put(JSONObject().put("continuationItemRenderer", JSONObject().put("continuationEndpoint", JSONObject()
            .put("commandMetadata", JSONObject().put("webCommandMetadata", JSONObject().put("apiUrl", command)))
            .put("continuationCommand", JSONObject().put("token", "more$start")))))
    private fun initial() = JSONObject().put("contents", JSONObject().put("sectionListRenderer",
        JSONObject().put("contents", section(1))))
    private fun page() = """<script>var config = {"INNERTUBE_CLIENT_VERSION":"test"}; var ytInitialData = ${initial()};</script>"""
    private fun next(command: String = SEARCH_PATH) = JSONObject().put("onResponseReceivedCommands",
        JSONArray().put(JSONObject().put("appendContinuationItemsAction", JSONObject().put("targetId", "search-feed")
            .put("continuationItems", section(2, command)))))

    @Test fun matchingRedirectsRequireTheSameOriginPathQueryAndFilter() {
        val source = "https://www.youtube.com/results?search_query=hi+there&sp=abc%3D"
        assertEquals("https://www.youtube.com/results?sp=abc%3D&search_query=hi%20there",
            equivalentSearch(source, "/results?sp=abc%3D&search_query=hi%20there"))
        for (location in listOf(source, "https://outside.example.org/results?search_query=hi+there&sp=abc%3D",
            "/login?search_query=hi+there&sp=abc%3D", "/results?search_query=hi+there", "/results?search_query=other&sp=abc",
            "/results?search_query=hi+there&sp=abc%3D&sp=abc%3D", "/results?search_query=hi%20there&sp=abc%3D#token"))
            assertNull(location, equivalentSearch(source, location))
    }

    @Test fun overlappingSearchesShareAPageButSeparateLanguageRestrictionAndFilters(): Unit = runBlocking {
        val search = NativeSearch()
        val calls = AtomicInteger()
        suspend fun load(language: String = "es", restricted: Boolean = false, page: Int = 0, hd: Boolean = false) =
            search.load("test", QueryFilters(hd = hd), page, 2, language, restricted) { _, _, _, body ->
                calls.incrementAndGet()
                delay(20)
                if (body == null) page() else next().toString()
            }
        val first = List(3) { async { load() } }.awaitAll()
        assertEquals(1, calls.get())
        assertTrue(first.all { it?.size == 2 })
        assertEquals(listOf("Clip 3"), load(page = 1)?.map { it.title })
        assertEquals(3, calls.get())
        load(page = 1)
        assertEquals(3, calls.get())
        load("pt")
        load(restricted = true)
        load(hd = true)
        assertEquals(6, calls.get())
    }

    @Test fun exactDurationLimitsReuseTheSameResultsAndFilterBeforePagination(): Unit = runBlocking {
        val search = NativeSearch()
        val lengths = listOf(0, 1, 239, 240, 900, 1200, 1201, 9800)
        val content = JSONArray()
        lengths.forEachIndexed { index, seconds ->
            content.put(row(index + 1).apply { getJSONObject("videoRenderer").put("lengthSeconds", seconds) })
        }
        val list = JSONArray().put(JSONObject().put("itemSectionRenderer", JSONObject().put("contents", content)))
        val response = JSONObject().put("contents", JSONObject().put("sectionListRenderer", JSONObject().put("contents", list)))
        var calls = 0
        suspend fun search(duration: Int, page: Int = 0, count: Int = 10): List<Int>? =
            search.load("movie", QueryFilters(duration = duration), page, count, "es", true) { url, _, restricted, body ->
                calls++
                assertEquals(QueryFilters().url("movie"), url)
                assertTrue(restricted)
                assertNull(body)
                "<script>var ytInitialData = $response;</script>"
            }?.map { it.seconds }
        assertEquals(lengths, search(0))
        assertEquals(listOf(1, 239), search(1))
        assertEquals(listOf(240, 900, 1200), search(3))
        assertEquals(listOf(1201, 9800), search(2))
        assertEquals(listOf(1200), search(3, 1, 2))
        assertEquals(1, calls)
    }

    @Test fun adSlotsAndContinuationCommandsFromOtherSurfacesAreIgnored() {
        val home = initial().put("sidebar", JSONObject().put("videoRenderer", row(9)))
        val search = NativeSearch()
        assertEquals(2, search.parse(home, Category.VIDEO, false, false)?.clips?.size)
        assertNull(search.parse(next("/youtubei/v1/browse"), Category.VIDEO, false, true)?.next)
        assertEquals("more2", search.parse(next(), Category.VIDEO, false, true)?.next)
        assertNull(search.parse(JSONObject(), Category.VIDEO, false, false))
    }
}
