package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class LibrarySelectionTest {
    private fun item(index: Int) = Transfer(index.toString(), "Música $index", "",
        Format("MP3", "local", true), stage = Stage.DONE, uri = "content://fixture/$index",
        size = index.toLong(), extension = "mp3")

    @Test fun selectedFilesRemainInVisibleOrderAcrossLargeBatches() {
        val rows = (1..50_000).map(::item)
        val choices = LibraryChoices(rows + rows.last(), setOf(rows.last().uri, "content://missing/file"))
        assertEquals(rows.size, choices.items.size)
        assertEquals(rows.lastIndex, choices.first)
        assertEquals(50_000L, choices.bytes)
        choices.toggleAll()
        assertTrue(choices.all)
        assertEquals(1_250_025_000L, choices.bytes)
        choices.toggle(rows.first())
        assertEquals(1_250_024_999L, choices.bytes)
        choices.toggle(rows.first())
        assertEquals(rows, choices.chosen())
        choices.toggleAll()
        assertEquals(0, choices.selected.size)
        assertNull(choices.bytes)
    }

    @Test fun refusePrivateUnfinishedAndUnusableFilesAndDoNotEstimateUnknownSize() {
        val first = item(1)
        val second = item(2).copy(size = 0)
        val choices = LibraryChoices(listOf(first, item(3).copy(privateDownload = true),
            item(4).copy(stage = Stage.RUNNING), item(5).copy(uri = "file:///tmp/x"), second))
        choices.toggleAll()
        assertEquals(listOf(first, second), choices.chosen())
        assertNull(choices.bytes)
        choices.toggle(second)
        assertEquals(1L, choices.bytes)
    }

    @Test fun visibleSelectionKeepsOtherTypesAndHiddenSearchMatchesIntact() {
        val music = item(1)
        val first = item(2).copy(extension = "mp4", format = Format("MP4", "local", false))
        val second = item(3).copy(extension = "mp4", format = Format("MP4", "local", false))
        val photo = item(4).copy(extension = "png", format = Format("PNG", "local", false))
        val choices = LibraryChoices(listOf(first, music, photo, second))
        val videos = choices.items.filter { it.matchesKind(1) }
        assertEquals(listOf(first, second), videos)
        choices.toggleVisible(choices.items.filter { it.matchesKind(2) })
        choices.toggleVisible(choices.items.filter { it.matchesKind(3) })
        choices.toggleVisible(listOf(first))
        assertEquals(listOf(first, music, photo), choices.chosen())
        choices.toggleVisible(videos)
        assertTrue(choices.all)
        choices.toggleVisible(emptyList())
        choices.toggleVisible(videos)
        assertEquals(listOf(music, photo), choices.chosen())
        assertEquals(5L, choices.bytes)
    }

    @Test fun smallRemovalKeepsNearbyItemsAndLargeOrExhaustedSelectionsClose() {
        val rows = (1..10).map(::item)
        fun removeFirst(n: Int, source: List<Transfer> = rows): LibraryChoices? {
            val chosen = source.take(n).mapTo(hashSetOf()) { it.uri }
            return LibraryChoices(source, chosen).afterRemoval { it.uri !in chosen }
        }
        val four = checkNotNull(removeFirst(4))
        assertEquals(rows.drop(4), four.items)
        assertTrue(four.selected.isEmpty())
        assertNull(removeFirst(5))
        assertNull(removeFirst(2, rows.take(4)))
        assertEquals(3, removeFirst(2, rows.take(5))?.items?.size)
    }

    @Test fun interruptedRemovalRetainsFailedItemsAndUnchangedTemporarySelection() {
        val rows = (1..8).map(::item)
        val marked = rows.take(6).mapTo(hashSetOf()) { it.uri }
        val previous = LibraryChoices(rows, marked)
        val retry = checkNotNull(previous.afterRemoval { it.size >= 6 })
        assertEquals(rows.takeLast(3), retry.items)
        assertEquals(listOf(item(6)), retry.chosen())
        assertEquals(6L, retry.bytes)
        assertEquals(marked, previous.selected)
        assertTrue(checkNotNull(previous.afterRemoval { true }).selected == marked)
    }

    @Test fun replacingMovedFilesPreservesQueueOrderAndDeduplicatesTargets() {
        val rows = (1..6).map { item(it).uri }
        val (a, b, c, d, e) = rows
        val target = item(10).uri
        val moved = mapOf(b to target, c to e, d to "file:///unsupported")
        assertEquals(listOf(a, target, e, rows.last()), remapPlaylist(rows, setOf(b, c, d), moved))
        assertEquals(rows, remapPlaylist(rows, emptySet(), emptyMap()))
    }
}
