package org.snapseal.nativeapp

import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OnlineCapacityHostTest {
    private fun clip(i: Int) = Clip("https://example.org/media/$i", "Item $i")

    @Test fun fullListsRejectAnExtraItemAndAllowRemovalOrRefresh() = testScreen {
        val old = List(LIST_CAPACITY) { clip(it) }
        for (key in listOf("list:Full", "subscriptions", "likes", "later")) {
            writeOnline(key, old)
            assertFalse(saveOnlineItem(key, clip(LIST_CAPACITY)))
            assertEquals(old, onlineItems(key))
            assertTrue(saveOnlineItem(key, old.last().copy(title = "Change")))
            assertEquals("Change", onlineItems(key).first().title)
            assertTrue(saveOnlineItem(key, old.last(), false))
            assertTrue(saveOnlineItem(key, clip(LIST_CAPACITY)))
            assertEquals(listOf(clip(LIST_CAPACITY)) + old.dropLast(1), onlineItems(key))
        }
    }

    @Test fun batchPreservesOrderAndOnlyAddsDistinctNewItemsThatFit() = testScreen {
        val old = List(LIST_CAPACITY - 2) { clip(it) }
        writeOnline("later", old)
        val incoming = listOf(old.first(), clip(2001), clip(2001), clip(2002), clip(2003))
        val row = collectionButtons(incoming)
        push(row)
        render()
        val options = row.nodes().first { it.contentDescription == uiText("Opciones de reproducción") }
        assertTrue(options.performClick())
        render()
        var item: View = textView("Añadir a Ver más tarde")
        while (!item.isClickable) item = item.parent as View
        assertTrue(item.performClick())
        assertEquals(listOf(clip(2001), clip(2002)) + old, onlineItems("later"))
    }

    @Test fun recentHistoryStillRollsOver() = testScreen {
        val old = List(200) { clip(it) }
        writeOnline("watched", old)
        assertTrue(saveOnlineItem("watched", clip(200)))
        assertEquals(listOf(clip(200)) + old.take(199), onlineItems("watched"))
    }
}
