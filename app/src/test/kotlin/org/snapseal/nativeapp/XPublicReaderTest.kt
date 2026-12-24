package org.snapseal.nativeapp

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class XPublicReaderTest {
    private val post = checkNotNull(xPermalink("https://x.com/Clip/status/123456"))

    @Test fun playerEventsWakeOnlyCurrentScansAndNeverReplayOldState() = runBlocking {
        val signal = XPlayerSignal()
        signal.changed()
        val previous = async(start = CoroutineStart.UNDISPATCHED) { signal.await(60000, 0) }
        assertFalse(previous.isCompleted)
        previous.cancelAndJoin()
        val active = async(start = CoroutineStart.UNDISPATCHED) { signal.await(60000, 0) }
        assertFalse(active.isCompleted)
        signal.changed()
        withTimeout(1000) { active.await() }
        val later = async(start = CoroutineStart.UNDISPATCHED) { signal.await(60000, 0) }
        assertFalse(later.isCompleted)
        later.cancelAndJoin()
    }

    @Test fun theLastStabilityObservationDoesNotWaitForTheMaximumPollInterval() {
        val waits = (0..12).map { xNextCheck(it, false) }
        assertEquals(waits.sorted(), waits)
        assertTrue(waits.first() < 100)
        assertTrue(waits.last() in 300..500)
        assertTrue((0..12).all { xNextCheck(it, true) in 100..150 })
    }

    @Test fun anonymousPageRequestsStayOnTheSamePublicPost() {
        assertTrue(XPublicReader.allowed(post.url, true, post))
        assertTrue(XPublicReader.allowed("https://twitter.com/Clip/status/123456?s=20", true, post))
        for (target in listOf("https://x.com/home", "https://x.com/i/flow/login", "https://x.com/messages",
            "https://x.com/Other/status/888888", "https://x.com/Clip/status/123456/photo/1",
            post.url + "?access_token=example", post.url.replace("x.com", "x.com.example.org"),
            post.url.replace("https:", "http:"))) assertFalse(target, XPublicReader.allowed(target, true, post))
    }

    @Test fun theTemporaryReaderDoesNotPrefetchVideoBytesOrLeaveThePublisher() {
        for (file in listOf("https://abs.twimg.com/app.js", "https://video.twimg.com/ext_tw_video/123/pl/top.m3u8",
            "https://example.pscp.tv/Transcoding/hls/test/master.m3u8?type=replay"))
            assertTrue(file, XPublicReader.allowed(file, false, post))
        for (file in listOf("https://example.org/img.png", "https://x.com.example.org/data",
            "https://x.com@invalid.example/redirect", "https://x.com:9000/assets/script.js",
            "https://x.com/account", "https://x.com/oauth/verify", "https://x.com/i/flow/login",
            "https://video.twimg.com/movie.MP4", "https://video.twimg.com/segment.m4s?tag=1",
            "https://example.pscp.tv/clip.ts", "https://example.pscp.tv/a.aac", "file:///sdcard/local"))
            assertFalse(file, XPublicReader.allowed(file, false, post))
    }

    @Test fun onlyAFirstPartyLoginRouteCanBeCheckedForAPublicTransition() {
        assertTrue(xLoginEntry("https://x.com/i/flow/login"))
        assertTrue(xLoginEntry("https://twitter.com/login"))
        for (page in listOf("https://x.com/i/flow/login?access_token=test", "https://x.com/login#state",
            "https://x.com/messages", "https://x.com/i/chat", "https://other.example/login",
            "https://other.example/x.com/login", "https://user@x.com/login", "http://x.com/login"))
            assertFalse(page, xLoginEntry(page))
    }
}
