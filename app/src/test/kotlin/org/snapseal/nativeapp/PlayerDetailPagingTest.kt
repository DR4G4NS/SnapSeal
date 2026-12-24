package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class PlayerDetailPagingTest {
    private val related = DetailSection.RELATED

    @Test fun eachTapRevealsAtMostOneLocalBlockAndRedrawNeverAdvances() {
        val pages = DetailPages(null, 0)
        assertEquals(4, pages.end(related, 9))
        assertEquals(8, pages.end(related, 9, true))
        repeat(5) { assertEquals(8, pages.end(related, 9)) }
        assertEquals(9, pages.end(related, 9, true))
        assertEquals(9, pages.end(related, 9, true))
    }

    @Test fun queueAndChapterTabsKeepTheirOwnLimitsDuringPlaybackUpdates() {
        val pages = DetailPages(related.name, 36)
        assertEquals(0, pages.end(related, 0))
        assertEquals(36, pages.end(related, 90))
        assertEquals(12, pages.end(DetailSection.QUEUE, 140))
        assertEquals(24, pages.end(DetailSection.QUEUE, 140, true))
        assertEquals(20, pages.end(DetailSection.CHAPTERS, 40))
        assertEquals(36, pages.end(related, 90))
        assertEquals(6, pages.end(DetailSection.QUEUE, 6))
        assertEquals(40, pages.end(related, 90, true))
    }

    @Test fun searchByTitleCannotSilentlyTurnIntoDownloadOrBrowserNavigation() {
        assertEquals("", relatedSearchTerm("Clip https://example.org/media.mp4"))
        assertEquals("", relatedSearchTerm("file:///path/video"))
        assertEquals("Voz y música", relatedSearchTerm(" Voz\t y\n música "))
        assertEquals(140, relatedSearchTerm("a".repeat(300)).length)
    }
}
