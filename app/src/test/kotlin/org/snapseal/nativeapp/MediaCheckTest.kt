package org.snapseal.nativeapp

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaCheckTest {
    @get:Rule val work = TemporaryFolder()
    private val audio = Format("M4A", "140", true)
    private val video = Format("MP4", "18", false)
    private val both = Format("MP4", "134+140", false)
    private fun box(type: String, body: ByteArray = ByteArray(0), size: Int = 8 + body.size) =
        ByteBuffer.allocate(8 + body.size).putInt(size).put(type.toByteArray()).put(body).array()
    private fun wide(size: Long) = ByteBuffer.allocate(8).putLong(size).array()
    private fun track(type: String) =
        box("trak", box("mdia", box("hdlr", ByteArray(8) + type.toByteArray())))
    private val head = box("ftyp", "isom0000".toByteArray())
    private val chunk = box("mdat", ByteArray(55))
    private val sound = box("moov", track("soun"))
    private val silent = box("moov", track("vide"))
    private val movie = box("moov", track("soun") + track("vide"))
    private fun sample(bytes: ByteArray): File = work.newFile().apply { writeBytes(bytes) }
    private fun check(bytes: ByteArray, format: Format = video) = inspectDownload(sample(bytes), format)

    @Test fun onlyValidatedTopLevelMovieFragmentsTriggerIndexing() {
        var calls = 0
        fun checkMovie(content: ByteArray) = inspectDownload(sample(content), both) { calls++ }
        assertNull(checkMovie(head + movie + box("mdat", box("moof"))))
        assertNull(checkMovie(head + movie + box("free", box("moof")) + chunk))
        assertEquals(MediaDefect.INVALID, checkMovie(head + movie + box("moof")))
        assertEquals(MediaDefect.TRACK, checkMovie(head + silent + box("moof") + chunk))
        assertEquals(0, calls)
        assertNull(checkMovie(head + movie + box("moof") + chunk + box("moof") + chunk))
        assertEquals(1, calls)
    }

    @Test fun handlesTopLevelOrderLargeSizeAndOpenEndedPayload() {
        assertNull(check(head + movie + chunk, both))
        assertNull(check(head + chunk + movie, both))
        val extended = box("mdat", wide(24) + ByteArray(8), 1)
        assertNull(check(head + extended + sound, audio))
        assertNull(check(head + sound + box("mdat", ByteArray(90), 0), audio))
        assertNull(check(head + movie + box("moof") + chunk + box("moof") + chunk, both))
    }

    @Test fun checksOnlyTracksPromisedByTheSelector() {
        assertNull(check(head + silent + chunk, video))
        assertNull(check(head + sound + chunk, audio))
        assertNull(check(head + silent + chunk, video.copy(selector = "bv+ba/b")))
        assertEquals(MediaDefect.TRACK, check(head + silent + chunk, audio))
        assertEquals(MediaDefect.TRACK, check(head + sound + chunk, both))
        assertEquals(MediaDefect.TRACK, check(head + silent + chunk, both))
        assertEquals(MediaDefect.TRACK, check(head + box("moov") + chunk))
    }

    @Test fun rejectsMissingOrBrokenBoxesWithoutUsingDeclaredSizesForAllocation() {
        for (bad in listOf(
                head + movie, head + chunk, head + movie + box("mdat"),
                head + movie + box("mdat", size = -1),
                head + movie + box("mdat", size = 1),
                head + movie + box("mdat", wide(Long.MAX_VALUE), 1),
                head + movie + box("mdat", wide(-100L), 1),
                head + chunk + box("moov", box("trak", size = 2000)),
                head + chunk + box("moov", box("trak", box("mdia", box("hdlr")))),
                head + chunk + box("moov", size = 3),
                head + movie + chunk.dropLast(1).toByteArray()
        )) assertEquals(MediaDefect.INVALID, check(bad))
    }

    @Test fun ignoresOtherContainersAndDiscardsOnlyInvalidFinishedOutput() {
        assertNull(check("ID3".toByteArray() + ByteArray(300), audio))
        assertNull(check(ByteArray(376) { if (it % 188 == 0) 0x47 else 0x00 }))
        val other = sample(head + movie + chunk)
        val page = sample("\uFEFF  <!DOCTYPE html><title>Gone</title>".toByteArray())
        assertEquals(MediaDefect.PAGE, inspectDownload(page, video))
        assertThrows(IllegalStateException::class.java) { validateDownload(page, video) }
        assertFalse(page.exists())
        assertEquals(other, validateDownload(other, both))
        assertTrue(other.exists())
    }
}
