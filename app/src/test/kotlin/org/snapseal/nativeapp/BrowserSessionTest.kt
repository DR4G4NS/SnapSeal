package org.snapseal.nativeapp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSessionTest {
    @Test fun aCompletedAuthenticationFlowCheckpointsOnceEvenWithRedirects() {
        val state = BrowserSession(false)
        assertFalse(state.checkpoint("https://example.org/watch", true))
        assertFalse(state.checkpoint("https://accounts.example.org/login", false))
        assertFalse(state.checkpoint("https://example.org/oauth/callback?code=example", true))
        assertFalse(state.checkpoint("https://example.org/watch", false))
        assertTrue(state.checkpoint("https://example.org/watch", true))
        assertFalse(state.checkpoint("https://example.org/watch", true))
        assertFalse(state.checkpoint("https://example.org/watch/2", true))
        assertFalse(state.checkpoint("https://example.org/logout", true))
        assertTrue(state.checkpoint("https://example.org/", true))
    }

    @Test fun xCanReturnViaHistoryOrWithoutASeparateLoginNavigation() {
        val state = BrowserSession(false)
        assertFalse(state.checkpoint("https://notx.com/home", true))
        assertTrue(state.checkpoint("https://x.com/home", true))
        assertFalse(state.checkpoint("https://x.com/home/", true))
        assertFalse(state.checkpoint("https://x.com/i/flow/login", true))
        assertFalse(state.checkpoint("about:blank", true))
        assertFalse(state.checkpoint("https://x.com/home", false))
        assertTrue(state.checkpoint("https://x.com/home", true))
        assertFalse(state.checkpoint("https://x.com/home", true))
        assertFalse(state.checkpoint("https://x.com/i/flow/login", true))
        assertTrue(state.checkpoint("https://x.com/NASA/status/1902118174591521056", true))
    }

    @Test fun privateTabsNeverScheduleWritesOrPersistAuthRoutesInHistory() {
        val state = BrowserSession(true)
        for (url in listOf("https://x.com/i/flow/login", "https://x.com/home",
                "https://example.org/account", "https://example.org/video")) {
            assertFalse(state.checkpoint(url, false))
            assertFalse(state.checkpoint(url, true))
        }
        assertFalse(screenPageAllowed("https://x.com/i/flow/login"))
        assertFalse(screenPageAllowed("https://example.org/callback?code=example"))
    }
}
