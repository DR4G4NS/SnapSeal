package org.snapseal.nativeapp

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CommentRepliesTest {
    private fun child(n: Int, parent: String = "top") =
        Comment("Example", "Message $n", 0, 0, "", "$parent.$n", parent)

    private fun source(read: suspend (String) -> CommentReplies.Batch?) =
        CommentReplies("aaaaaaa1111", "top", "en", false, emptyList(), "one", read)

    @Test fun concurrentTapsShareOneBatchAndTheDisplayIsBounded() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val replies = source {
            calls.incrementAndGet()
            started.complete(Unit)
            release.await()
            CommentReplies.Batch((1..45).map { child(it) }, null)
        }
        val first = async { replies.read(0) }
        started.await()
        val other = async { replies.read(0) }
        release.complete(Unit)
        assertEquals(first.await(), other.await())
        assertEquals((1..20).map { child(it) }, first.await().items)
        assertEquals((21..40).map { child(it) }, replies.read(20).items)
        val last = replies.read(40)
        assertEquals(5, last.items.size)
        assertFalse(last.more)
        assertEquals(1, calls.get())
    }

    @Test fun denialDoesNotOfferAnotherReadOrReplaceTheThread() = runBlocking {
        val calls = AtomicInteger()
        val replies = source {
            if (calls.incrementAndGet() == 1) CommentReplies.Batch(listOf(child(1), child(1, "other")), "two")
            else throw NativeHttpError(403)
        }
        assertEquals(listOf(child(1)), replies.read(0).items)
        try { replies.read(1); fail() } catch (e: NativeHttpError) { assertEquals(403, e.status) }
        assertFalse(replies.read(0).more)
        assertTrue(replies.read(1).items.isEmpty())
        assertEquals(2, calls.get())
    }

    @Test fun cancellationPreservesThePreviousCursorAndAnEmptyBatchEndsTheConversation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val replies = source { cursor ->
            assertEquals("one", cursor)
            if (calls.incrementAndGet() == 1) {
                started.complete(Unit)
                awaitCancellation()
            }
            CommentReplies.Batch(listOf(child(1, "other")), "two")
        }
        val pending = async { replies.read(0) }
        started.await()
        pending.cancelAndJoin()
        val last = replies.read(0)
        assertFalse(last.more)
        assertTrue(last.items.isEmpty())
        assertEquals(last, replies.read(0))
        assertEquals(2, calls.get())
    }
}
