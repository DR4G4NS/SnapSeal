package org.snapseal.nativeapp

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class NativeRequestsTest {
    private val url = "https://www.youtube.com/watch?v=abcdefghijk"
    private val result = Media(Clip(url, "test"), listOf(Format("Original", "v1", false)), emptyList())
    private val sizes = YouTubePreview(13, 35, mapOf(360 to 128L))

    @Test fun playerAndLaterSelectorReceiveOneResponseAndReplayTheFirstEstimate() = runBlocking {
        withTimeout(5000) {
            val clients = NativeRequests()
            val count = AtomicInteger()
            val available = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val player = async {
                clients.load(url, 0, "strict") { notify ->
                    count.incrementAndGet()
                    checkNotNull(notify)(sizes)
                    available.complete(Unit)
                    resume.await()
                    result
                }
            }
            available.await()
            val delivered = CompletableDeferred<YouTubePreview>()
            val selector = async {
                clients.load(url, 0, "strict", { delivered.complete(it) }) { error("duplicate") }
            }
            assertEquals(sizes, delivered.await())
            player.cancelAndJoin()
            resume.complete(Unit)
            assertSame(result, selector.await())
            assertEquals(1, count.get())
        }
    }

    @Test fun lastCancellationReleasesWorkerAndNextOpenStartsFresh() = runBlocking {
        withTimeout(5000) {
            val clients = NativeRequests()
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val one = async {
                clients.load(url, 0, "A") {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
            }
            started.await()
            one.cancelAndJoin()
            cancelled.await()
            assertSame(result, clients.load(url, 0, "A") { result })
        }
    }

    @Test fun differentIndicesAndPoliciesAreIndependent() = runBlocking {
        withTimeout(5000) {
            val clients = NativeRequests()
            val blocker = CompletableDeferred<Unit>()
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                clients.load(url, 0, "A") { blocker.await(); result }
            }
            val other = result.copy(clip = result.clip.copy(itemIndex = 1))
            assertSame(other, clients.load(url, 1, "A") { other })
            assertSame(other, clients.load(url, 0, "B") { other })
            blocker.complete(Unit)
            assertSame(result, first.await())
        }
    }

    @Test fun privateAndTransientLinksDoNotShareOrEmitMetadata() = runBlocking {
        withTimeout(5000) {
            val clients = NativeRequests()
            val private = listOf("https://example.org/private/1", "https://example.org/v?session=9",
                "https://example.org/movie.mp4?sig=test", "https://example.org/oauth",
                "https://example.org/view#secret", NativeMature.homes.values.first())
            private.forEach { page ->
                assertFalse(shareablePage(page))
                val blocker = CompletableDeferred<Unit>()
                val first = async(start = CoroutineStart.UNDISPATCHED) {
                    clients.load(page, 0, "A") { assertNull(it); blocker.await(); result }
                }
                assertSame(result, clients.load(page, 0, "A") { assertNull(it); result })
                blocker.complete(Unit)
                first.await()
            }
        }
    }

    @Test fun twoConcurrentErrorsLeaveNoCachedFailure() = runBlocking {
        withTimeout(5000) {
            val clients = NativeRequests()
            val blocker = CompletableDeferred<Unit>()
            val readers = List(2) {
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { clients.load(url, 0, "A") { blocker.await(); error("failed") } }.exceptionOrNull()
                }
            }
            blocker.complete(Unit)
            readers.forEach { assertEquals("failed", it.await()?.message) }
            assertSame(result, clients.load(url, 0, "A") { result })
        }
    }
}
