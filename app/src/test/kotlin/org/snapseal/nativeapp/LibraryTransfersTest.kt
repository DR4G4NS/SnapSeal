package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTransfersTest {
    private fun task(id: Int, stage: Stage) = Transfer("t$id", "common", "",
        Format("MP3", "fixture", true), stage = stage, uri = if (stage == Stage.DONE) "content://fixture/$id" else "")

    @Test fun queuePriorityAndCombinedActionFollowTransferState() {
        val index = LibraryTransfers()
        val done = task(0, Stage.DONE)
        val running = task(1, Stage.RUNNING)
        val waiting = task(2, Stage.WAITING).copy(waitingForNetwork = true)
        val paused = task(3, Stage.PAUSED)
        val error = task(4, Stage.ERROR)
        val more = task(5, Stage.RUNNING)
        val hidden = task(6, Stage.DONE).copy(privateDownload = true)
        val invalid = task(7, Stage.DONE).copy(uri = "")
        val state = index.read(listOf(error, waiting, done, running, paused, hidden, more, invalid))
        assertEquals(listOf(done), state.downloaded)
        assertEquals(listOf(running, more, waiting, paused, error), state.queued)
        assertTrue(state.hasStopped)
        assertFalse(index.read(listOf(waiting, running)).hasStopped)
        assertTrue(index.read(listOf(error)).hasStopped)
    }

    @Test fun progressRetainsTheExistingLargeLibraryUntilACompletedRecordChanges() {
        val files = (1..50_000).map { task(it, Stage.DONE) }
        val pending = task(0, Stage.RUNNING)
        val index = LibraryTransfers()
        val initial = index.read(files + pending)
        val nextRows = files + pending.copy(progress = 44)
        val sample = index.read(nextRows)
        assertSame(sample, index.read(nextRows))
        assertSame(initial.downloaded, sample.downloaded)
        assertEquals(44, sample.queued.single().progress)
        val changed = files.toMutableList().apply { set(lastIndex, last().copy(title = "new")) }
        val updated = index.read(changed)
        assertNotSame(initial.downloaded, updated.downloaded)
        assertEquals("new", updated.downloaded.last().title)
        assertEquals(49_999, index.read(changed.drop(1)).downloaded.size)
    }

    @Test fun selectionSurvivesReorderingButNeverCatchesANewOrCompletedTask() {
        val a = task(1, Stage.WAITING)
        val b = task(2, Stage.ERROR)
        val c = task(3, Stage.PAUSED)
        val d = task(4, Stage.RUNNING)
        val index = LibraryTransfers()
        val selection = LibraryQueueChoices()
        selection.update(index.read(listOf(a, b, c)).queued)
        selection.start()
        selection.toggle(a.id)
        selection.toggle(c.id)
        selection.update(index.read(listOf(d, a.copy(stage = Stage.DONE),
            b.copy(stage = Stage.RUNNING), c)).queued)
        assertEquals(listOf(c.id, b.id, d.id), selection.rows.map { it.id })
        assertEquals(setOf(c.id), selection.selected)
        assertFalse(selection.all)
        selection.toggle(a.id)
        assertEquals(setOf(c.id), selection.selected)
        selection.toggleAll()
        assertTrue(selection.all)
        selection.toggleAll()
        assertTrue(selection.selected.isEmpty())
        selection.update(emptyList())
        assertFalse(selection.selecting)
        assertFalse(selection.all)
    }

    @Test fun cancellationUsesSnapshotAndRechecksCurrentStateEvenForEqualNames() {
        val records = (1..10_000).map { task(it, Stage.RUNNING) }
        val choices = LibraryQueueChoices()
        choices.update(records)
        choices.start()
        choices.toggleAll()
        val targets = pendingCancellations(choices.selected, records)
        choices.clear()
        val finished = records[20].copy(stage = Stage.DONE)
        val fresh = task(-1, Stage.RUNNING)
        val kept = records.last().copy(stage = Stage.ERROR)
        val latest = listOf(fresh, finished, kept)
        assertEquals(setOf(kept.id), pendingCancellations(targets, latest))
        assertTrue(pendingCancellations(targets, listOf(fresh, finished)).isEmpty())
    }
}
