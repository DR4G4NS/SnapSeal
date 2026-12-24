package org.snapseal.nativeapp

import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTrashTest {
    @get:Rule val temp = TemporaryFolder()
    private val bytes = ByteArray(8191) { index -> (index and 255).toByte() }
    private fun task(name: String = "Canción") = Transfer(
        UUID.randomUUID().toString(), name, "https://example.invalid/private-query",
        Format("MP3", "local", true), stage = Stage.DONE, uri = "content://synthetic/media",
        size = bytes.size.toLong(), extension = "mp3", destination = "content://synthetic/tree/local",
        unread = true, sealedInput = "discard-this"
    )

    @Test fun stagedReaderAndFreshReaderAgreeOnAllRestorableFields() = runBlocking {
        val bin = RecycleBin(temp.newFolder())
        val source = task()
        val staged = bin.save(source) { bytes.inputStream() }
        val listed = bin.listing()
        assertEquals(0, listed.unreadable)
        val row = listed.entries.single()
        assertEquals(staged.task, row.task)
        assertEquals(source.title, row.task.title)
        assertEquals(source.destination, row.task.destination)
        assertEquals(source.extension, row.task.extension)
        assertFalse(row.task.unread)
        assertTrue(row.task.uri.isEmpty() && row.task.url.isEmpty() && row.task.sealedInput.isEmpty())
        assertTrue(row.proof().matches(bytes.inputStream().measureCopy(source.size)))
        assertArrayEquals(bytes, row.data.readBytes())
    }

    @Test fun onlyLocalMetadataSurvivesEvenWhenSelectorsIdentifyTheOriginalPost() = runBlocking {
        val bin = RecycleBin(temp.newFolder())
        val token = "private-" + "fixture-123456"
        val remote = task().copy(
            format = Format(token, token, true, selectedAudio = token, pageSource = "spotlight-$token",
                playlistIndex = 7, subtitle = token, audioLanguage = token, conversion = token),
            automaticName = true, previewCover = "https://example.invalid/$token"
        )
        val stored = bin.save(remote) { bytes.inputStream() }
        val record = File(stored.dir, "record")
        val text = record.readText()
        assertFalse(text.contains(token))
        assertFalse(text.contains("https://"))
        assertEquals(0, JSONObject(text).getInt("index"))
        assertEquals(Format("MP3", "local", true), stored.task.format)
        assertFalse(stored.task.automaticName)

        // Previous versions could leave player identifiers in a recoverable local
        // entry. The restored row must never reintroduce them into the public queue.
        record.writeText(JSONObject(text).put("url", remote.url).put("source", token)
            .put("selector", token).put("index", 7).put("selectedAudio", token).toString())
        val legacy = bin.list().single()
        assertEquals(stored.task, legacy.task)
        assertArrayEquals(bytes, legacy.data.readBytes())
    }

    @Test fun rejectedSourceOrOversizedRecordCannotProduceAnUnlistableCommit() = runBlocking {
        val root = temp.newFolder()
        val bin = RecycleBin(root)
        val oversized = task("á".repeat(131_072))
        assertTrue(runCatching { bin.save(oversized) { bytes.inputStream() } }.isFailure)
        var opened = false
        for (bad in listOf(task("a".repeat(262_145)), task().copy(privateDownload = true),
            task().copy(stage = Stage.RUNNING))) {
            assertTrue(runCatching { bin.save(bad) { opened = true; bytes.inputStream() } }.isFailure)
        }
        assertFalse(opened)
        assertTrue(runCatching { bin.save(task()) { bytes.inputStream(0, 5) } }.isFailure)
        assertTrue(bin.listing().entries.isEmpty())
        assertEquals(0, bin.listing().unreadable)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test fun unreadableRowsSurviveBulkRemovalOfReadableOnes() = runBlocking {
        val root = temp.newFolder()
        val bin = RecycleBin(root)
        val good = bin.save(task("Legible")) { bytes.inputStream() }
        val damaged = bin.save(task("Cortado")) { bytes.inputStream() }
        val missing = bin.save(task("Incompleto")) { bytes.inputStream() }
        val old = bin.save(task("Antiguo")) { bytes.inputStream() }
        val legacy = File(old.dir, "record")
        legacy.writeText(JSONObject(legacy.readText()).apply { remove("sha256") }.toString())
        val damagedRecord = File(damaged.dir, "record")
        damagedRecord.writeText("{")
        missing.data.writeBytes(bytes.copyOf(10))
        assertTrue(File(root, ".unfinished.tmp").mkdir())
        val result = bin.listing()
        assertEquals(2, result.unreadable)
        assertEquals(setOf(good.dir, old.dir), result.entries.map { it.dir }.toSet())
        assertNull(result.entries.single { it.dir == old.dir }.savedHash)
        result.entries.forEach(Trashed::erase)
        assertTrue(bin.list().isEmpty())
        assertEquals(2, bin.listing().unreadable)
        assertArrayEquals(bytes, damaged.data.readBytes())
        assertTrue(missing.data.exists())
    }
}
