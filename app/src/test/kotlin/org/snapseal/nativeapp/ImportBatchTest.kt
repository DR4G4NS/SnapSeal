package org.snapseal.nativeapp

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ImportBatchTest {
    private fun row(uri: String, stage: Stage = Stage.DONE) = Transfer(
        UUID.randomUUID().toString(), uri.substringAfterLast('/'), "", Format("MP4", "best", false),
        stage, uri = uri
    )

    @Test fun oneWriteMergesCompletedDocumentsWithoutReplacingActiveTransfers() {
        val running = row("", Stage.RUNNING)
        val other = row("content://media/music/2")
        val first = row("content://media/music/3").copy(id = running.id)
        val duplicate = row("content://media/music/4")
        val last = duplicate.copy(id = "invalid", title = "New")
        val old = listOf(running, duplicate, other)
        val merged = mergeLocalTransfers(old, listOf(first, duplicate, row("", Stage.WAITING), last,
            row("content://media/skipped").copy(privateDownload = true), row("content://media/error", Stage.ERROR)))
        assertEquals(listOf("New", "3", "", "2"), merged.map { it.title })
        assertEquals(4, merged.map { UUID.fromString(it.id) }.distinct().size)
        assertEquals(running, merged[2])
        assertTrue(merged.take(2).all { it.progress == 100 && it.stage == Stage.DONE })
    }

    @Test fun acceptsTenThousandLocalDocumentsInReverseImportOrder() {
        val imported = List(10000) { row("content://media/video/$it") }
        val rows = mergeLocalTransfers(emptyList(), imported)
        assertEquals(10000, rows.size)
        assertEquals(imported.asReversed().map { it.id }, rows.map { it.id })
        assertEquals(rows, mergeLocalTransfers(rows, imported))
    }
}
