package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerShortsTest {
    @Test fun shortResultsKeepTheFirstOccurrenceAndIgnoreTheCurrentPage() {
        val first = Clip("https://www.youtube.com/shorts/00000000001", "Primero")
        val current = listOf(PlayEntry(clip = first, short = true))
        val second = Clip("https://youtube.com/watch?t=200&v=00000000002", "Segundo")
        val third = Clip("https://www.youtube.com/shorts/00000000003", "Tercero")
        val page = ShortPage(listOf(
            first,
            Clip("https://m.youtube.com/watch?v=00000000001&feature=share", "Copia"),
            second,
            Clip("https://youtu.be/00000000002?t=5", "Otra copia"),
            Clip("https://youtube.com/@Canal/shorts", "Canal"),
            Clip("https://www.youtube.com/playlist?list=PL123", "Lista", playlist = true),
            third
        ), null)
        val fresh = page.newEntries(current)
        assertEquals(listOf(second, third), fresh.map { it.clip })
        assertTrue(fresh.all { it.short && !it.music })
        assertTrue(page.newEntries(current + fresh).isEmpty())
    }

    @Test fun aPostPartOrAnotherProviderIsNotTheSameVideo() {
        val first = Clip("https://www.youtube.com/shorts/00000000001", "Primero")
        val others = listOf(
            first.copy(itemIndex = 2), first.copy(url = "https://example.org/shorts/00000000001"),
            first.copy(url = "https://youtube.com.example.org/watch?v=00000000001")
        )
        val queued = listOf(PlayEntry(clip = first, short = true))
        val page = ShortPage(others, null)
        assertEquals(others, page.newEntries(queued).map { it.clip })
    }

    @Test fun pagingUsesTheSourceAndStartsAfterItsFirstPage() {
        assertEquals(1, ShortsContinuation(query = "arte").from)
        assertEquals(51, ShortsContinuation(channel = "https://youtube.com/@test/shorts", from = 51).from)
        assertEquals(Category.SHORTS, ShortsContinuation(query = "arte", from = 0).filters.category)
        assertThrows(IllegalArgumentException::class.java) { ShortsContinuation() }
        assertThrows(IllegalArgumentException::class.java) { ShortsContinuation(channel = "a", query = "b") }
        assertThrows(IllegalArgumentException::class.java) { ShortsContinuation(channel = "a", from = 0) }
        assertThrows(IllegalArgumentException::class.java) {
            ShortsContinuation(query = "arte", filters = QueryFilters(Category.VIDEO))
        }
    }

    @Test fun swipesRespectSpeedDistanceAndDirection() {
        assertEquals(0, shortSwipe(-52f, 1920, 3f, 80))
        assertEquals(0, shortSwipe(141f, 1920, 3f, 900))
        assertEquals(-1, shortSwipe(141f, 1920, 3f, 170))
        assertEquals(1, shortSwipe(-141f, 1920, 3f, 170))
        assertEquals(1, shortSwipe(-440f, 1920, 3f, 780))
        assertEquals(-1, shortSwipe(141f, 640, 3f, 800))
        assertEquals(0, shortSwipe(Float.NaN, 800, 1f, 70))
        assertEquals(0, shortSwipe(800f, 0, 1f, 390))
    }

    @Test fun musicCoverSnapsToTheNearestSideAndStaysInsideAfterRotation() {
        val right = MusicAnchor.snap(520f, 600, 320f, 20, 620)
        assertTrue(right.right)
        assertEquals(280f, right.x(280), 0f)
        assertEquals(100f, right.y(10, 190), 0f)
        val left = MusicAnchor.snap(10f, 900, -200f, 14, 780)
        assertFalse(left.right)
        assertEquals(0f, left.x(900), 0f)
        assertEquals(14f, left.y(14, 780), 0f)
        assertEquals(90f, MusicAnchor.snap(5f, 5, 1030f, 14, 900).y(10, 90), 0f)
        assertEquals(6f, right.y(6, -55), 0f)
        assertEquals(0f, right.x(-8), 0f)
    }
}
