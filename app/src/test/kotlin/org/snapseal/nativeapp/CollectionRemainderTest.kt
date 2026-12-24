package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CollectionRemainderTest {
    private fun clip(id: Int) = Clip("https://example.org/video/$id", "$id")
    private fun page(vararg clips: Clip, received: Int = clips.size) =
        CollectionPage("Movies", "", "", "", clips.toList(), received = received)

    @Test fun advancesBySourcePositionsNotPublicResultCount() = runBlocking {
        val review = CollectionRemainder(listOf(clip(1), clip(2)), 3, 3)
        val requests = mutableListOf<Int>()
        review.fetch({ from, size ->
            assertEquals(3, size)
            requests += from
            when (from) {
                3 -> page(clip(3), clip(3), received = 3)
                6 -> page(clip(6).copy(live = true), clip(7).copy(playlist = true), clip(8))
                9 -> page(clip(9))
                else -> error("Requested an extra page")
            }
        })
        assertEquals(listOf(3, 6, 9), requests)
        assertEquals(listOf(1, 2, 3, 8, 9), review.items.map { it.title.toInt() })
        assertNull(review.next)
    }

    @Test fun retriesFromTheFailedPageAndStopsOnRepeatedData() = runBlocking {
        val review = CollectionRemainder(listOf(clip(1)), 2, 2)
        val result = runCatching { review.fetch({ from, _ ->
            if (from == 4) throw IOException("network")
            page(clip(2), clip(3))
        }) }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(4, review.next)
        assertEquals(3, review.count)
        review.fetch({ from, _ ->
            assertEquals(4, from)
            page(clip(2), clip(3))
        })
        assertNull(review.next)
        assertEquals(3, review.count)
    }
}
