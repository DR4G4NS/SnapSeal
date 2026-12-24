package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class PreparedAdapterTest {
    private val public = "https://www.youtube.com/watch?v=abcdefghijk"

    @Test fun onlyTheExplicitFallbackWritesOneLineAndObservesTheAnswer(): Unit = runBlocking {
        val launched = CompletableDeferred<Unit>()
        val out = ByteArrayOutputStream()
        val response = withTimeout(4_000) {
            PreparedAdapter.during(start = {
                launched.complete(Unit)
                it.submit(public, out) { true }
                "formats"
            }) { pending ->
                launched.await()
                assertEquals(0, out.size())
                val result = checkNotNull(pending).read()
                assertTrue(runCatching { pending.read() }.exceptionOrNull() is IllegalStateException)
                result
            }
        }
        assertEquals("formats", response)
        assertEquals("$public\n", out.toString("UTF-8"))
    }

    @Test fun aNativeOfferAccessBarrierAndCancellationAllCloseTheUnusedWorker(): Unit = runBlocking {
        for (failure in listOf(null, ProtectedMedia(), CancellationException())) {
            val launched = CompletableDeferred<Unit>()
            val out = ByteArrayOutputStream()
            var closed = false
            val result = runCatching {
                withTimeout(4_000) {
                    PreparedAdapter.during(start = {
                        try {
                            launched.complete(Unit)
                            it.submit(public, out) { true }
                            error("No request expected")
                        } finally { closed = true }
                    }) {
                        launched.await()
                        if (failure != null) throw failure
                        "native"
                    }
                }
            }
            assertEquals(failure?.javaClass, result.exceptionOrNull()?.javaClass)
            if (failure == null) assertEquals("native", result.getOrThrow())
            assertTrue(closed)
            assertEquals(0, out.size())
        }
    }

    @Test fun anExpiredWaitAndAnUninstalledAdapterReturnToTheNormalPath(): Unit = runBlocking {
        val out = ByteArrayOutputStream()
        assertTrue(runCatching { AdapterInput(20).submit(public, out) { true } }.exceptionOrNull() is AdapterInput.Expired)
        for (unavailable in listOf(true, false)) {
            val value = PreparedAdapter.during(start = { if (unavailable) null else throw AdapterInput.Expired() }) {
                checkNotNull(it).read()
            }
            assertNull(value)
        }
        assertEquals(0, out.size())
    }

    @Test fun aFinishedProcessReleasesItsSlotEvenIfThePageIsStillBeingInspected(): Unit = runBlocking {
        withTimeout(4_000) {
            for (mode in listOf("unused", "expired", "short")) {
                PreparedAdapter.during(start = {
                    when (mode) {
                        "unused" -> null
                        "expired" -> throw AdapterInput.Expired()
                        else -> {
                            it.submit(public, ByteArrayOutputStream()) { true }
                            "short"
                        }
                    }
                }) { first ->
                    assertEquals(mode.takeIf { it == "short" }, checkNotNull(first).read())
                    PreparedAdapter.during(start = { "other" }) { second ->
                        assertEquals("other", checkNotNull(second).read())
                    }
                }
            }
        }
    }

    @Test fun aSecondRequestDoesNotPrepareAnotherProcessOrTakeTheFirstSlot(): Unit = runBlocking {
        withTimeout(4_000) {
            PreparedAdapter.during(start = { awaitCancellation() }) { first ->
                assertNotNull(first)
                PreparedAdapter.during(start = { error("Unexpected second worker") }) { assertNull(it) }
            }
            PreparedAdapter.during(start = { "ready" }) { assertEquals("ready", checkNotNull(it).read()) }
        }
    }

    @Test fun anUnusedStartFailureDoesNotMaskTheNativeResultAndAnActiveFailureIsPropagated(): Unit = runBlocking {
        val first = PreparedAdapter.during(start = { throw IOException("offline") }) { "native" }
        assertEquals("native", first)
        val failure = runCatching {
            PreparedAdapter.during(start = { throw IOException("offline") }) { checkNotNull(it).read() }
        }
        assertTrue(failure.exceptionOrNull() is IOException)
    }

    @Test fun settingsChangesAndExtraLinesNeverReachStandardInput(): Unit = runBlocking {
        for (url in listOf(public, "$public\n$public", "$public\rhttps://example.org/file", "http://example.org")) {
            val out = ByteArrayOutputStream()
            val input = AdapterInput()
            input.request()
            val error = runCatching { input.submit(url, out) { url != public } }.exceptionOrNull()
            assertTrue(error is IllegalStateException || error is IllegalArgumentException)
            assertEquals(0, out.size())
        }
    }

    @Test fun cancellationFromTheReaderDoesNotLeaveTheWorkerRunning(): Unit = runBlocking {
        withTimeout(4_000) {
            val active = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()
            val job = async {
                PreparedAdapter.during(start = {
                    try {
                        active.complete(Unit)
                        awaitCancellation()
                    } finally { done.complete(Unit) }
                }) { checkNotNull(it).read() }
            }
            active.await()
            job.cancel()
            job.join()
            assertTrue(done.isCompleted)
        }
    }
}
