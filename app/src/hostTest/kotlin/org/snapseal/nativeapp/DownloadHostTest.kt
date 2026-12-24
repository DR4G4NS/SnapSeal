package org.snapseal.nativeapp

import java.io.File
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class DownloadHostTest {
    private val art = "https://covers.example.org/album.jpg"
    private val sample = Clip("https://example.org/media.mp4", "Synthetic video", cover = art)
    private val audio = Format("MP3", "ba/b", true, mp3 = true)
    private val video = Format("MP4", "b", false)
    private fun row(name: String, stage: Stage = Stage.WAITING) =
        Transfer(UUID.randomUUID().toString(), name, sample.url, video, stage = stage)

    @Test fun stackTracksOnlyTheFirstTwoAndNeverCreatesPrivateArtwork() = testScreen {
        val queue = app.queue
        val a = queue.prepare(listOf(sample), audio).single()
        val b = queue.prepare(listOf(sample), video).single()
        val secret = queue.prepare(listOf(sample), audio, privateDownload = true).single()
        assertEquals(art, a.previewCover)
        assertEquals("", secret.previewCover)
        assertFalse(a.encode().toString().contains("covers.example.org"))
        assertEquals("", Transfer.decode(JSONObject(a.encode().toString())).previewCover)
        val stack = TransferCovers(this)
        stack.show(a, b)
        val front = stack.view.getChildAt(1)
        assertEquals(dp(72), front.layoutParams.width)
        assertEquals(2, stack.view.childCount)
        assertEquals(2, stack.view.nodes().filterIsInstance<ArtworkView>().count())
        assertTrue(front.nodes().filterIsInstance<ArtworkView>().single().disc)
        stack.show(a.copy(progress = 75), b.copy(progress = 15))
        assertSame(front, stack.view.getChildAt(1))
        stack.show(b, secret.copy(previewCover = art))
        assertEquals(1, stack.view.nodes().filterIsInstance<ArtworkView>().count())
        assertFalse(stack.view.nodes().filterIsInstance<ArtworkView>().single().disc)
        stack.show(secret, null)
        assertEquals(1, stack.view.childCount)
        assertEquals(dp(80), stack.view.getChildAt(0).layoutParams.width)
        assertTrue(stack.view.nodes().none { it is ArtworkView })
    }

    @Test fun cancelSelectionRetainsAJustFinishedItemAndUnrelatedPendingFiles() = testScreen {
        val engineBefore = app.loadedEngine
        val queue = Downloads(this)
        val one = row("one")
        val two = row("two")
        val three = row("three")
        val four = row("four")
        queue.enqueue(listOf(one, two, three, four), null)
        val pending = Job()
        queue.active[one.id] = pending
        queue.change(one.id) { it.copy(stage = Stage.RUNNING) }
        queue.change(two.id) { it.copy(stage = Stage.DONE, uri = "content://fixture/two") }
        fun part(t: Transfer) = File(queue.dir(t.id), "media.mp4.part").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(100))
        }
        val partial = part(one)
        val independent = part(three)
        val paused = part(four)
        queue.pause(four.id)
        queue.cancelTransfers(setOf(one.id, two.id, four.id, "absent"))
        assertTrue(pending.isCancelled)
        assertEquals(setOf(two.id, three.id), queue.items.value.map { it.id }.toSet())
        assertEquals("content://fixture/two", queue.items.value.single { it.id == two.id }.uri)
        runBlocking {
            withTimeout(2000) { while (partial.exists() || paused.exists()) delay(10) }
        }
        assertTrue(independent.exists())
        assertSame(engineBefore, app.loadedEngine)
        val restored = Downloads(this)
        assertEquals(setOf(two.id, three.id), restored.items.value.map { it.id }.toSet())
        assertEquals(Stage.DONE, restored.items.value.single { it.id == two.id }.stage)
        assertEquals(Stage.PAUSED, restored.items.value.single { it.id == three.id }.stage)
    }
}
