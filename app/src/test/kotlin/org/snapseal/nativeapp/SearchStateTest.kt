package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class SearchStateTest {
    private fun clip(id: Int, item: Int = 0) =
        Clip("https://example.invalid/$id", "Track $id", itemIndex = item)

    @Test fun filtersShareTheirOwnTabAndNeverAllocatePagesForExternalDestinations() {
        val tabs = SearchProvider.entries.flatMap { provider ->
            Category.entries.map { QueryFilters(it, provider = provider).searchTab }
        }.toSet()
        assertEquals(setOf(0, 1, 6, 7, 8), tabs.map { it.position }.toSet())
        for (category in listOf(Category.ALL, Category.VIDEO, Category.SHORTS))
            assertEquals(SearchTab.ALL, QueryFilters(category, duration = 1, hd = true).searchTab)
        assertEquals(SearchTab.MUSIC, QueryFilters(Category.MUSIC).searchTab)
        assertEquals(SearchTab.SOUNDCLOUD, QueryFilters(Category.MUSIC, provider = SearchProvider.SOUNDCLOUD).searchTab)
    }

    @Test fun firstOccurrenceWinsAcrossAndInsidePagesWithoutDroppingDifferentTracks() {
        val pages = SearchPages { false }
        val a = clip(1, 1)
        val b = clip(1, 2)
        val c = clip(2)
        assertEquals(listOf(a, b), pages.append(listOf(a, a.copy(title = "later"), b, b)))
        assertEquals(listOf(c), pages.append(listOf(b, a, c, c)))
        assertTrue(pages.append(listOf(b, a, c)).isEmpty())
        assertEquals(listOf(a, b, c), pages.items)
        assertEquals(pages.items, pages.playable())
        assertEquals(3, pages.downloadable)
    }

    @Test fun batchAndPlaybackSnapshotsAreIndependentOfFollowingRequests() {
        val pages = SearchPages { it.url.endsWith("/3") }
        val a = clip(1)
        val list = clip(2).copy(playlist = true)
        val channel = clip(3)
        val live = clip(4).copy(live = true)
        pages.append(listOf(list, channel))
        assertFalse(pages.hasTracks)
        assertTrue(pages.collection(list))
        assertTrue(pages.collection(channel))
        pages.append(listOf(a, live))
        val queue = pages.playable()
        assertEquals(listOf(a, live), queue)
        assertSame(queue, pages.playable())
        assertEquals(1, pages.downloadable)
        pages.append(listOf(a, live, clip(5)))
        assertEquals(2, pages.downloadable)
        assertEquals(listOf(a, live, clip(5)), pages.playable())
        pages.clear()
        assertEquals(listOf(a, live), queue)
        assertTrue(pages.items.isEmpty())
        assertFalse(pages.hasTracks)
        assertFalse(pages.collection(channel))
        assertEquals(0, pages.downloadable)
        assertEquals(listOf(a), pages.append(listOf(a)))
    }

    @Test fun classifiesEachItemOnceEvenWithManyOverlappingPages() {
        var classified = 0
        val pages = SearchPages { classified++; false }
        repeat(99) { page ->
            val batch = List(100) { index -> clip(page * 50 + index) }
            pages.append(batch + batch)
            assertEquals(100 + page * 50, pages.downloadable)
        }
        assertEquals(5_000, classified)
        assertEquals(5_000, pages.items.size)
        assertEquals(clip(4999), pages.items.last())
    }

    @Test fun soundCloudQueriesNeverGoToYoutubeSuggestions() {
        for (provider in SearchProvider.entries) {
            val filters = QueryFilters(Category.MUSIC, provider = provider)
            assertFalse(filters.permitsSuggestions(false, false))
            assertFalse(filters.permitsSuggestions(true, true))
            assertFalse(filters.permitsSuggestions(false, true))
            assertEquals(provider == SearchProvider.YOUTUBE, filters.permitsSuggestions(true, false))
        }
    }
}
