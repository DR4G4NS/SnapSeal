package org.snapseal.nativeapp

import androidx.media3.common.PlaybackException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class PlayerNetworkRecoveryTest {
    private val offline = NetworkReadiness.OFFLINE
    private val online = NetworkReadiness.READY
    private val error = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
    private val clip = Clip("https://example.org/page", "Public test")

    @Test fun deniedAndUnrelatedErrorsOrPrivateViewsNeverStartAWait() {
        val item = PlayEntry(clip = clip)
        assertTrue(item.canResumeNetwork(error, null, true))
        assertTrue(item.canResumeNetwork(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null, true))
        assertFalse(item.canResumeNetwork(error, null, false))
        assertFalse(PlayEntry(clip = clip, recordHistory = false).canResumeNetwork(error, null, true))
        assertFalse(PlayEntry().canResumeNetwork(error, null, true))
        for (code in listOf(401, 403, 404, 429, 451, 500, 503)) assertFalse(item.canResumeNetwork(error, code, true))
        for (code in listOf(PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_AUTHENTICATION_EXPIRED,
            PlaybackException.ERROR_CODE_NOT_AVAILABLE_IN_REGION))
            assertFalse(item.canResumeNetwork(code, null, true))
    }

    @Test fun needsValidatedUnmeteredNetworkAndHonorsWifiOnly() {
        assertEquals(offline, networkReadiness(false, false, true, false))
        assertEquals(NetworkReadiness.UNSUITABLE, networkReadiness(true, true, true, false))
        assertEquals(NetworkReadiness.UNSUITABLE, networkReadiness(true, false, false, true))
        assertEquals(online, networkReadiness(true, false, true, true))
        assertEquals(online, networkReadiness(true, false, false, false))
    }

    @Test fun respondsOnceToRestorationAndReleasesTheListener() = runBlocking {
        var route = offline
        var resumed = 0
        var changes = 0
        var closed = false
        val monitor = NetworkRecovery(this, { route }, {
            flow {
                try {
                    emit(Unit)
                    route = NetworkReadiness.UNSUITABLE
                    emit(Unit)
                    assertEquals(0, resumed)
                    route = online
                    emit(Unit)
                    fail("Must unsubscribe on the first valid signal")
                } finally { closed = true }
            }
        }, { changes++ })
        assertTrue(monitor.schedule({ true }, { resumed++ }))
        assertTrue(monitor.waiting)
        assertFalse(monitor.schedule({ true }, { resumed++ }))
        yield()
        assertEquals(1, resumed)
        assertEquals(2, changes)
        assertTrue(closed)
        assertFalse(monitor.waiting)
        route = offline
        assertFalse(monitor.schedule({ true }, { resumed++ }))
        monitor.reset()
        assertTrue(monitor.schedule({ true }, { resumed++ }))
        monitor.cancel()
        yield()
        assertEquals(1, resumed)
    }

    @Test fun pausesStaleOwnersAndRouteChangesTakePriority() = runBlocking {
        var route = online
        var allowed = true
        val monitor = NetworkRecovery(this, { route }, {
            flow { route = online; allowed = false; emit(Unit) }
        }, {})
        assertFalse(monitor.schedule({ true }, { fail() }))
        route = offline
        assertFalse(monitor.schedule({ false }, { fail() }))
        assertTrue(monitor.schedule({ allowed }, { fail() }))
        yield()
        assertFalse(monitor.waiting)
        assertFalse(allowed)
        var reads = 0
        val replaced = NetworkRecovery(this, { if (++reads == 2) online else offline }, { flowOf(Unit) }, {})
        assertTrue(replaced.schedule({ true }, { fail() }))
        yield()
        assertEquals(3, reads)
        assertFalse(replaced.waiting)
    }

    @Test fun manualCancellationAndTimeoutBothReleaseLongRunningObservers() = runBlocking {
        for (manual in listOf(true, false)) {
            var closed = false
            var active = false
            val monitor = NetworkRecovery(this, { offline }, {
                flow {
                    active = true
                    try { awaitCancellation() } finally { closed = true }
                }
            }, {}, timeoutMs = if (manual) 45_000L else 30L)
            assertTrue(monitor.schedule({ true }, { fail() }))
            yield()
            assertTrue(active)
            if (manual) monitor.cancel()
            withTimeout(2_000L) {
                while (!closed || monitor.waiting) yield()
            }
            assertFalse(monitor.waiting)
        }
    }

    @Test fun changingQualityRebindsTheSelectedLanguageToTheNewHlsGroup() {
        fun track(id: String, language: String, video: String) = AudioTrack(language, language,
            Source("https://example.org/$id.m3u8", emptyMap(), "m3u8"), id, videos = setOf(video))
        val esA = track("es-a", "es", "a")
        val esB = track("es-b", "es-MX", "b")
        val enC = track("en-c", "en", "c")
        val data = Media(clip, emptyList(), emptyList(), esA.source, tracks = listOf(esA, esB, enC),
            playbackVideo = "a")
        val next = VideoVariant("720p", listOf(Source("https://example.org/m.m3u8", emptyMap(), "m3u8"),
            esB.source), videoId = "b")
        assertSame(esA, data.rebindAudio(esA, null))
        assertSame(esB, data.rebindAudio(esA, next))
        assertSame(esB.source, data.defaultAudio(next))
        assertNull(data.rebindAudio(esA, next.copy(videoId = "c")))
        assertNull(data.rebindAudio(null, next))
    }
}
