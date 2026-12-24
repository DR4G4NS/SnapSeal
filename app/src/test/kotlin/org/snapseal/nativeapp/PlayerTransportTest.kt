package org.snapseal.nativeapp

import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTransportTest {
    private val source = Clip("https://example.org/watch", "Pista", "Autor", itemIndex = 2)
    private val first = PlayEntry(clip = source, short = true)
    private val second = PlayEntry(clip = source.copy(itemIndex = 3), short = true)

    @Test fun automaticAdvanceRequiresContinuousPlayback() {
        val ready = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        assertTrue(allowQueueTransition(true, ready, locked = false, playWhileLocked = false))
        assertTrue(allowQueueTransition(true, ready, locked = true, playWhileLocked = true))
        assertFalse(allowQueueTransition(false, ready, locked = false, playWhileLocked = true))
        assertFalse(allowQueueTransition(true, ready, locked = true, playWhileLocked = false))
        assertFalse(allowQueueTransition(true, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS,
            locked = false, playWhileLocked = true))
    }

    @Test fun pauseWhileResolvingAndStopCannotBeUndoneByAResult() {
        val loading = PendingPlayback()
        assertFalse(loading.update(true))
        loading.begin(first, true)
        assertTrue(loading.active)
        assertTrue(loading.update(false))
        assertFalse(loading.update(false))
        assertFalse(loading.playWhenReady)
        assertEquals(false, loading.take(first))
        assertFalse(loading.active)
        assertNull(loading.take(first))
        loading.begin(first, true)
        loading.clear()
        assertFalse(loading.active)
        assertNull(loading.take(first))
    }

    @Test fun delayedCompletionCannotConsumeTheNextEntriesPlayIntent() {
        val loading = PendingPlayback()
        loading.begin(first, true)
        loading.begin(second, false)
        assertNull(loading.take(first))
        assertTrue(loading.active)
        assertFalse(loading.playWhenReady)
        assertTrue(loading.update(true))
        assertNull(loading.take(PlayEntry(clip = second.clip)))
        assertEquals(true, loading.take(second))
        assertFalse(loading.playWhenReady)
    }

    @Test fun sessionHidesPrivateTitlesAndAddresses() {
        val resolved = source.copy(title = "Título del proveedor", author = "Canal")
        assertEquals("Título del proveedor" to "Canal", first.sessionLabel(resolved))
        val preview = PlayEntry(clip = source, recordHistory = false)
        assertEquals("SnapSeal" to null, preview.sessionLabel(resolved))
        assertEquals("Pista" to null,
            first.sessionLabel(source.copy(title = "https://example.org/player.mp4", author = "/local/path")))
        val local = Transfer("local", "Archivo", "", Format("WAV", "best", true),
            stage = Stage.DONE, uri = "content://media/external/audio/media/52")
        assertEquals("Archivo" to null, PlayEntry(local = local).sessionLabel())
        assertEquals("SnapSeal" to null, PlayEntry(local = local.copy(privateDownload = true)).sessionLabel())
        assertEquals("SnapSeal" to null, PlayEntry(local = local.copy(title = local.uri)).sessionLabel())
    }

    @Test fun selectedPreloadRemainsPendingUntilItsControllerDecisionIsKnown() = runBlocking {
        val loading = PendingPlayback()
        val values = CompletableDeferred<Media>()
        val cache = ShortPreload(this) { 50L }
        val calls = mutableListOf<Int>()
        cache.offer(first) { calls.add(it.itemIndex); values.await() }
        cache.offer(first) { error("Duplicado") }
        yield()
        assertEquals(listOf(2), calls)
        val selected = checkNotNull(cache.take(first))
        cache.clear()
        assertFalse(selected.isCancelled)
        assertNull(cache.take(first))
        loading.begin(first, true)
        loading.update(false)
        val ready = Media(source, emptyList(), listOf(Source("file:///sample", emptyMap(), "file")))
        values.complete(ready)
        assertSame(ready, selected.await())
        assertEquals(false, loading.take(first))
    }

    @Test fun aPolicyChangeDiscardsEvenACompletedShortAndAllowsAFreshRequest() = runBlocking {
        val cache = ShortPreload(this) { 10L }
        val ready = Media(source, emptyList(), listOf(Source("file:///sample", emptyMap(), "file")))
        var revision = 1L
        val policy = { revision }
        val calls = mutableListOf<Long>()
        fun preload() = cache.offer(first, policy) { calls.add(revision); ready }
        preload()
        yield()
        revision++
        assertNull(cache.take(first))
        preload()
        yield()
        revision++
        preload()
        preload()
        yield()
        assertEquals(listOf(1L, 2L, 3L), calls)
        assertSame(ready, cache.take(first)?.await())
    }

    @Test fun changingPolicyWhileSelectedShortIsLoadingCannotReuseItsResult() = runBlocking {
        val cache = ShortPreload(this) { 50L }
        val loading = CompletableDeferred<Media>()
        var revision = 0L
        cache.offer(first, { revision }) { loading.await() }
        yield()
        val selected = checkNotNull(cache.take(first))
        revision++
        loading.complete(Media(source, emptyList(), listOf(Source("file:///sample", emptyMap(), "file"))))
        assertNull(selected.await())
    }

    @Test fun staleOrPrivatePreloadsDoNotResolveAnotherQueueEntry() = runBlocking {
        var now = 0L
        val cache = ShortPreload(this) { now }
        val ready = Media(source, emptyList(), listOf(Source("file:///sample", emptyMap(), "file")))
        var requests = 0
        cache.offer(PlayEntry(clip = source, short = true, recordHistory = false)) { requests++; ready }
        cache.offer(PlayEntry(clip = source)) { requests++; ready }
        yield()
        assertEquals(0, requests)
        cache.offer(first) { requests++; ready }
        yield()
        assertNull(cache.take(second))
        cache.offer(first) { requests++; ready }
        yield()
        now += 120_000L
        assertNull(cache.take(first))
        assertEquals(2, requests)
    }
}
