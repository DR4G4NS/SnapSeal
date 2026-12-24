package org.snapseal.nativeapp

import java.io.IOException
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test

class PlayerSeekFramesTest {
    private val video = Transfer("test", "Video", "", Format("MP4", "a", false), Stage.DONE,
        uri = "content://media/external/video/media/42", extension = "mp4")

    @Test fun opensOnlyFinishedPublicOnDeviceVideos() {
        for (uri in listOf(video.uri, "content://media/external_primary/downloads/42",
            "content://com.android.externalstorage.documents/document/primary%3AMovies%2Ffile.mp4",
            "content://com.android.providers.media.documents/document/video%3A42")) {
            assertEquals(uri, PlayEntry(local = video.copy(uri = uri)).localFrameUri())
        }
        for (uri in listOf("", "file:///tmp/test.mp4", "https://example.org/video.mp4",
            "content://cloud.example/video", "content://media/picker/0/cloud.example/42",
            "content://user@media/stream", "content://media/invalid id", "content://vault/document/42")) {
            assertNull(uri, PlayEntry(local = video.copy(uri = uri)).localFrameUri())
        }
        for (file in listOf(video.copy(privateDownload = true), video.copy(sealedInput = "private"),
            video.copy(extension = "jpg"), video.copy(format = video.format.copy(audio = true)),
            video.copy(stage = Stage.PAUSED), video.copy(stage = Stage.RUNNING))) {
            assertNull(PlayEntry(local = file).localFrameUri())
        }
        assertNull(PlayEntry(local = video, recordHistory = false).localFrameUri())
        assertNull(PlayEntry(local = video, music = true).localFrameUri())
        assertNull(PlayEntry(local = video, short = true).localFrameUri())
        assertNull(PlayEntry(local = video).apply { markLive() }.localFrameUri())
        assertNull(PlayEntry().localFrameUri())
    }

    private class Worker : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { pending.add(block) }
        fun drain() {
            var count = 0
            while (pending.isNotEmpty()) {
                check(++count < 50) { "Unexpected decode loop" }
                pending.removeFirst().run()
            }
        }
    }

    private class Harness {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val worker = Worker()
        val shown = mutableListOf<Long?>()
        val reads = mutableListOf<Long>()
        var closeCount = 0
        var duringRead: () -> Unit = {}
        val preview = PlayerSeekFrames(scope, worker, {
            object : SeekFrameReader<Long> {
                override fun read(timeUs: Long): Long {
                    reads.add(timeUs)
                    duringRead()
                    return timeUs
                }
                override fun close() { closeCount++ }
            }
        }, { shown.add(it) }, intervalMs = 0)

        fun frame(position: Long) {
            preview.seek(position, 60_000)
            worker.drain()
        }

        fun stop() {
            preview.stop()
            worker.drain()
        }
    }

    @Test fun coalescesMovesAndNeverDisplaysStaleOutput() = with(Harness()) {
        preview.seek(1000, 60_000)
        assertTrue(reads.isEmpty())
        for (i in 2..12) preview.seek(i * 1000L, 60_000)
        worker.drain()
        assertEquals(listOf(1_000_000L, 12_000_000L), reads)
        assertEquals(listOf(12_000_000L), shown)
        stop()
        stop()
        assertEquals(1, closeCount)
        assertNull(shown.last())
    }

    @Test fun cancellingWithinReadDoesNotLeakIntoANewDrag() = with(Harness()) {
        duringRead = {
            duringRead = {}
            preview.stop()
            preview.seek(4400, 60_000)
        }
        frame(2800)
        assertEquals(listOf(null, 4_400_000L), shown)
        assertEquals(1, closeCount)
        stop()
        assertEquals(2, closeCount)
    }

    @Test fun stoppingBeforeFirstReadAndCancellingOwnerBothReleaseReaders() = with(Harness()) {
        preview.seek(8000, 60_000)
        stop()
        assertTrue(reads.isEmpty())
        assertEquals(1, closeCount)
        preview.seek(1500, 60_000)
        scope.cancel()
        worker.drain()
        assertEquals(2, closeCount)
        assertTrue(shown.none { it != null })
    }

    @Test fun cacheIsBoundedAndLivesOnlyForTheCurrentDrag() = with(Harness()) {
        for (i in 1..5) frame(i * 1000L)
        frame(1100)
        assertEquals(5, reads.size)
        frame(6000)
        frame(1000)
        frame(2000)
        assertEquals(7, reads.size)
        assertEquals(2_000_000L, reads.last())
        stop()
        frame(2000)
        assertEquals(8, reads.size)
        stop()
    }

    @Test fun clampsTimesAndUsesFinerStepsOnShortClips() = with(Harness()) {
        preview.seek(1, 0)
        preview.seek(100, Long.MAX_VALUE)
        preview.seek(-15, 1000)
        worker.drain()
        preview.seek(57, 1000)
        worker.drain()
        preview.seek(1500, 1000)
        worker.drain()
        assertEquals(listOf(0L, 50_000L, 950_000L), reads)
        stop()
    }

    @Test fun unreadableVideoFallsBackWithoutRetryLoop() = with(Harness()) {
        duringRead = { throw IOException("Removed") }
        frame(3200)
        frame(4200)
        assertTrue(shown.none { it != null })
        assertEquals(1, reads.size)
        assertEquals(1, closeCount)
        stop()
        duringRead = {}
        frame(4200)
        assertEquals(4_200_000L, shown.last())
        stop()
    }
}
