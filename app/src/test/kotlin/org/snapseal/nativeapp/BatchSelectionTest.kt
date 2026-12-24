package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class BatchSelectionTest {
    private fun video(i: Int) = Clip("https://example.org/posts/${i / 2}", "Vídeo $i", itemIndex = i % 2)
    private val list = Clip("https://www.youtube.com/playlist?list=PLexample", "Lista")
    private val channel = Clip("https://www.youtube.com/@example/videos", "Canal")
    private val live = video(81).copy(live = true)
    private val flagged = video(82).copy(playlist = true)
    private val invalid = Clip("file:///video", "Archivo")
    private val badIndex = video(83).copy(itemIndex = -1)

    @Test fun startsFromTheTopForTheFirstFiveAndLeavesContextFurtherDown() {
        val rows = List(60, ::video)
        for (index in listOf(0, 1, 2, 3, 4, 5, 27, rows.lastIndex)) {
            val chosen = BatchSelection(rows, rows[index])
            assertEquals(index, chosen.focus)
            assertEquals(if (index <= 4) 0 else index - 2, chosen.initialRow)
            assertEquals(1, chosen.size)
            assertEquals(listOf(rows[index]), chosen.active())
        }
    }

    @Test fun mixedPagesFilterBeforePositioningAndKeepDistinctPartsAtOneUrl() {
        val rows = List(16, ::video)
        val input = listOf(live, list, video(0), channel, flagged, invalid, badIndex) +
            rows + rows[11].copy(title = "Repetido")
        val selected = BatchSelection(input, rows[11].copy(title = "Otro título", views = 1250))
        assertEquals(rows, selected.items)
        assertEquals(11, selected.focus)
        assertEquals(9, selected.initialRow)
        assertTrue(selected.selected(rows[11]))
        assertFalse(selected.selected(rows[10]))
        assertEquals(listOf(rows[11]), selected.active())
    }

    @Test fun unavailablePressedRowsNeverFallBackToDownloadingEverything() {
        val rows = List(10, ::video)
        for (pressed in listOf(live, channel, list, invalid, flagged, badIndex, video(95),
            video(0).copy(live = true), video(1).copy(playlist = true))) {
            val selected = BatchSelection(rows, pressed)
            assertEquals(-1, selected.focus)
            assertEquals(0, selected.initialRow)
            assertTrue(selected.active().isEmpty())
        }
        assertTrue(BatchSelection(emptyList(), video(0)).active().isEmpty())
    }

    @Test fun editingAndTogglingKeepOriginalOrderWithoutChangingTheSearchPage() {
        val source = MutableList(7, ::video)
        val selection = BatchSelection(source, source[6])
        selection.toggle(2)
        selection.items[6] = source[6].copy(title = "Nuevo")
        assertEquals(video(6), source[6])
        source.clear()
        assertEquals(listOf(video(2), video(6).copy(title = "Nuevo")), selection.active())
        selection.toggleAll()
        assertTrue(selection.all)
        assertEquals(7, selection.size)
        selection.toggleAll()
        assertFalse(selection.all)
        assertEquals(0, selection.size)
        selection.toggle(4)
        assertEquals(listOf(video(4)), selection.active())
    }

    @Test fun explicitBatchButtonPreservesAllEligibleLinksAndSharedCollections() {
        val choice = BatchSelection(listOf(video(1), live, invalid, video(0), video(1), list))
        assertEquals(-1, choice.focus)
        assertTrue(choice.all)
        assertEquals(listOf(video(1), video(0), list), choice.active())
        assertFalse(BatchSelection(listOf(live, invalid)).all)
    }
}
