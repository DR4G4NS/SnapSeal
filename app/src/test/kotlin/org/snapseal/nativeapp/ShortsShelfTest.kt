package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ShortsShelfTest {
    private val shelf = Clip("https://www.youtube.com/shorts/a23b56C89_X", "Shelf")
    private val queue = listOf(PlayEntry(clip = shelf, short = true))
    private val from = ShortsContinuation(query = "science", from = 0)

    @Test fun theExistingShelfDoesNotEndTheVerticalPlayerAtPageZero(): Unit = runBlocking {
        val seen = mutableListOf<Int>()
        val other = Clip("https://www.youtube.com/shorts/00000000042", "Next")
        val result = from.nextDistinct(queue) {
            seen += it.from
            val items = if (it.from == 0) listOf(shelf) else listOf(shelf, other)
            ShortPage(items, it.copy(from = it.from + 1))
        }
        assertEquals(listOf(0, 1), seen)
        assertEquals(2, result.next?.from)
        assertEquals(other, result.newEntries(queue).single().clip)
    }

    @Test fun duplicateOrBrokenProviderPaginationHasAFixedLimit(): Unit = runBlocking {
        var calls = 0
        val same = shelf.copy(url = "https://www.youtube.com/watch?v=a23b56C89_X")
        val bottom = from.nextDistinct(queue) {
            calls++
            ShortPage(listOf(same), it.copy(from = it.from + 1))
        }
        assertEquals(3, calls)
        assertNull(bottom.next)
        assertTrue(bottom.newEntries(queue).isEmpty())
        calls = 0
        assertNull(from.nextDistinct(queue) { calls++; ShortPage(listOf(same), it) }.next)
        assertEquals(1, calls)
    }
}
