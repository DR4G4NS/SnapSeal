package org.snapseal.nativeapp

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The context redirects only two preference files to unique test names.
 * No app singleton, real queue, vault, service or content provider is used. */
internal class QueueStartupFixture(
    private val target: Context = InstrumentationRegistry.getInstrumentation().targetContext
) : ContextWrapper(target), java.io.Closeable {
    private val prefix = "queue-startup-${UUID.randomUUID()}-"
    private val stores = setOf("downloads", "preferences")
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        check(name in stores)
        return target.getSharedPreferences(prefix + name, mode)
    }

    override fun getNoBackupFilesDir() = File(target.cacheDir, prefix)
    private val data get() = getSharedPreferences("downloads", Context.MODE_PRIVATE)

    fun store(rows: List<Transfer>, history: Boolean = true) {
        check(prefs.edit().putBoolean("sourceHistory", history).commit())
        check(data.edit().putString("items", JSONArray(rows.map { it.encode() }).toString()).commit())
    }

    fun read() = Downloads(this) { error("Fixture has no private files") }

    override fun close() {
        // Flush asynchronous writes before removing the fixture.
        check(data.edit().commit())
        stores.forEach { target.deleteSharedPreferences(prefix + it) }
    }
}

internal fun startupRows(count: Int) = List(count) { index ->
    Transfer(UUID(234, index.toLong() + 1).toString(), "Test row $index",
        "https://example.org/test/$index", Format("MP4", "best", false),
        stage = Stage.DONE, uri = "content://fixture/$index", size = 2_000_000L + index,
        extension = "mp4", unread = index % 8 == 0)
}

@RunWith(AndroidJUnit4::class)
class QueueStartupTest {
    private fun onMain(change: () -> Unit) {
        if (Looper.getMainLooper() === Looper.myLooper()) change()
        else InstrumentationRegistry.getInstrumentation().runOnMainSync { change() }
    }

    @Test fun badgeNeverWaitsForParsingAndConcurrentConsumersShareOneCompleteQueue() = runBlocking {
        QueueStartupFixture().use { fixture ->
            val rows = startupRows(250)
            fixture.store(rows)
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val calls = AtomicInteger()
            val caller = Thread.currentThread()
            val loader = QueueLoader {
                calls.incrementAndGet()
                check(caller !== Thread.currentThread() && Looper.myLooper() !== Looper.getMainLooper())
                entered.complete(Unit)
                check(release.await(3, TimeUnit.SECONDS))
                fixture.read()
            }
            assertNull(loader.loaded)
            assertEquals(0, calls.get())
            val first = async(start = CoroutineStart.UNDISPATCHED) { loader.await() }
            val observer: Deferred<Downloads>
            val service: Deferred<Downloads>
            try {
                withTimeout(5_000) { entered.await() }
                // A recreation can cancel the first observer while another
                // activity and a synchronous service request the same state.
                observer = async(start = CoroutineStart.UNDISPATCHED) { loader.await() }
                service = async(Dispatchers.Default) { loader.queue }
                first.cancel()
                assertNull(loader.loaded)
                assertFalse(observer.isCompleted)
            } finally { release.countDown() }
            val queue = observer.await()
            first.join()
            assertSame(queue, service.await())
            assertSame(queue, loader.loaded)
            assertEquals(1, calls.get())
            assertEquals(rows, queue.items.value)
            assertEquals(rows.count { it.unread }, queue.unread.value)
            onMain { queue.markOpened() }
            assertEquals(0, loader.await().unread.value)
            assertEquals(rows.map { it.id }, fixture.read().items.value.map { it.id })
        }
    }

    @Test fun immediateLibraryAccessAndLaterObservationPreserveEditsAndRestoredStages() = runBlocking {
        QueueStartupFixture().use { fixture ->
            val rows = startupRows(5)
            val pending = rows[0].copy(stage = Stage.RUNNING, unread = false, uri = "")
            val waiting = rows[1].copy(stage = Stage.RUNNING, waitingForNetwork = true, uri = "")
            val paused = rows[2].copy(stage = Stage.PAUSED, progress = 73, uri = "")
            val original = listOf(pending, waiting, paused, rows[3])
            fixture.store(original, history = false)
            val loader = QueueLoader(fixture::read)
            val queue = loader.queue
            assertEquals(listOf(Stage.PAUSED, Stage.WAITING, Stage.PAUSED, Stage.DONE),
                queue.items.value.map { it.stage })
            assertTrue(queue.items.value[1].waitingForNetwork)
            assertEquals(73, queue.items.value[2].progress)
            assertEquals(pending.url, queue.items.value[0].url)
            assertTrue(queue.items.value.last().url.isEmpty())
            onMain { queue.registerLocal(rows[4]) }
            assertSame(queue, loader.await())
            assertEquals(listOf(rows[4].id) + original.map { it.id }, loader.loaded!!.items.value.map { it.id })
            assertEquals(queue.items.value.map { it.id }, fixture.read().items.value.map { it.id })
        }
    }
}
