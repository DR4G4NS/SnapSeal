package org.snapseal.nativeapp

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ShortsPagesTest {
    private val filter = QueryFilters(Category.SHORTS)
    private val all = QueryFilters(Category.ALL)
    private val q = "Short movies"
    private fun id(n: Int) = n.toString().padStart(11, '0')
    private fun clip(n: Int) = Clip("https://www.youtube.com/shorts/${id(n)}", "Row $n")
    private fun row(n: Int, extra: String = "") =
        """{"shortsLockupViewModel":{"entityId":"shorts-shelf-item-${id(n)}","overlayMetadata":{"primaryText":{"content":"Row $n"}}$extra}}"""
    private fun cursor(value: String) =
        """{"continuationItemRenderer":{"continuationEndpoint":{"commandMetadata":{"webCommandMetadata":{"apiUrl":"$SEARCH_PATH"}},"continuationCommand":{"request":"CONTINUATION_REQUEST_TYPE_SEARCH","token":"$value"}}}}"""
    private fun direct(vararg rows: String) =
        """{"INNERTUBE_CLIENT_VERSION":"local-test","contents":[${rows.joinToString(",")}]}"""
    private fun mixed(): String {
        val items = listOf(row(1), row(1), row(2), row(3, ""","isPrivate":true"""),
            row(4, ""","isFamilySafe":false"""), row(5, ""","isPlayable":false""")).joinToString(",")
        val video = """{"videoRenderer":{"videoId":"${id(9)}","title":{"simpleText":"Main"}}}"""
        val shelf = """{"reelShelfRenderer":{"items":[$items]}}"""
        val ad = """{"adSlotRenderer":{"items":[${row(6)}]}}"""
        val section = """{"itemSectionRenderer":{"contents":[$video,$shelf,$ad]}}"""
        return """<script>var ytInitialData = {"contents":{"sectionListRenderer":{"contents":[$section]}}};</script>"""
    }

    @Test fun onlyTheVisibleShelfCanSeedTheMatchingSearch() = runBlocking {
        val search = NativeSearch()
        assertEquals("Main", search.load(q, all, 0, 1, "es", true) { _, _, _, _ -> mixed() }?.single()?.title)
        val seed = search.shorts(q, filter, "es", true)
        assertEquals(listOf("Row 1", "Row 2"), seed.map { it.title })
        assertTrue(search.shorts("other", filter, "es", true).isEmpty())
        assertTrue(search.shorts(q, filter, "en", true).isEmpty())
        assertTrue(search.shorts(q, filter, "es", false).isEmpty())
        assertTrue(search.shorts(q, filter.copy(hd = true), "es", true).isEmpty())
        assertTrue(search.shorts(q, filter.copy(duration = 1), "es", true).isEmpty())
        val pages = ShortsPages(fetch = { _, _, _, _ -> error("Unexpected network") })
        assertEquals(seed, pages.load(q, filter, 0, "es", true, seed))
    }

    @Test fun showMoreStartsANewRequestWithoutReusingTheAllCursorOrRepeatingRows() = runBlocking {
        val calls = mutableListOf<String?>()
        val pages = ShortsPages(fetch = { url, lang, strict, body ->
            assertTrue(strict)
            assertEquals(filter.url(q), url)
            assertEquals("es", lang)
            calls.add(body?.getString("continuation"))
            if (body == null) direct(row(1), row(2), cursor("a"))
            else direct(row(2), row(3), row(4, ""","isFamilySafe":false"""), cursor("a"))
        })
        val a = listOf(clip(1), clip(2))
        assertEquals(a, pages.load(q, filter, 0, "es", true, a))
        assertTrue(calls.isEmpty())
        val more = pages.load(q, filter, 1, "es", true)
        assertEquals(listOf("Row 3"), more.map { it.title })
        assertEquals(more, pages.load(q, filter, 1, "es", true))
        assertTrue(pages.load(q, filter, 2, "es", true).isEmpty())
        assertEquals(listOf(null, "a"), calls)
    }

    @Test fun firstPageSharesOnlyRecentIdenticalQueriesAndExpires() = runBlocking {
        val calls = AtomicInteger()
        var clock = 0L
        val pages = ShortsPages({ _, _, _, _ ->
            delay(15)
            direct(row(calls.incrementAndGet()))
        }) { clock }
        val pair = listOf(async { pages.load(q, filter, 0, "es", false) },
            async { pages.load(q, filter, 0, "es", false) }).awaitAll()
        assertEquals(pair.first(), pair.last())
        assertEquals(1, calls.get())
        pages.load(q, filter, 0, "en", false)
        pages.load(q, filter, 0, "es", true)
        pages.load(q, filter.copy(hd = true), 0, "es", false)
        assertEquals(4, calls.get())
        clock = 20_000_000_001L
        pages.load(q, filter, 0, "es", false)
        assertEquals(5, calls.get())
        clock = 200_000_000_002L
        assertTrue(pages.load(q, filter, 1, "es", false).isEmpty())
    }

    @Test fun anExplicitDenialDoesNotFetchMoreOrReplaceTheLoadedPage() = runBlocking {
        var calls = 0
        val pages = ShortsPages(fetch = { _, _, _, _ -> calls++; throw NativeHttpError(403) })
        pages.load(q, filter, 0, "es", false, listOf(clip(1)))
        val fault = runCatching { pages.load(q, filter, 1, "es", false) }.exceptionOrNull()
        assertEquals(403, (fault as NativeHttpError).status)
        assertEquals(listOf(clip(1)), pages.load(q, filter, 0, "es", false))
        assertEquals(1, calls)
    }

    @Test fun rejectedRedirectsAreClassifiedWithoutStoringTheirContents() {
        val page = filter.url(q)
        assertEquals(SearchRedirect.SAME_PAGE, searchRedirect(page, page))
        assertEquals(SearchRedirect.PARAMETERS, searchRedirect(page, "/results?other=1"))
        assertEquals(SearchRedirect.PAGE, searchRedirect(page, "/channel"))
        assertEquals(SearchRedirect.EXTERNAL, searchRedirect(page, "https://example.org/verify"))
        assertEquals(SearchRedirect.UNKNOWN, searchRedirect(page, "%"))
        for (target in listOf("https://consent.youtube.com/", "https://accounts.google.com/",
            "/verify?q=private", "https://www.google.com/sorry/index")) {
            assertNull(equivalentSearch(page, target))
            val error = NativeHttpError(302, searchRedirect(page, target))
            assertEquals(SearchRedirect.VERIFICATION, error.redirect)
            assertFalse(error.message.orEmpty().contains("private"))
        }
    }
}
