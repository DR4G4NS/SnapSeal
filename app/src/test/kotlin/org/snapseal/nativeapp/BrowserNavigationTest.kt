package org.snapseal.nativeapp

import android.webkit.WebViewClient
import org.junit.Assert.*
import org.junit.Test

class BrowserNavigationTest {
    private val url = "https://example.org"
    private val dns = WebViewClient.ERROR_HOST_LOOKUP
    private val timeout = WebViewClient.ERROR_TIMEOUT

    @Test fun acceptsAddressesPastedFromTheWebWithoutSendingAnInsecureRequest() {
        assertEquals(url, browserInput("  example.org "))
        assertEquals("$url/", browserInput("http://example.org:80/"))
        assertEquals("$url:8443/some%20video?q=my%20video#clip", browserInput("HTTP://example.org:8443/some video?q=my video#clip"))
        assertEquals("https://xn--maana-pta.es/día", browserInput("mañana.es/día"))
        assertEquals("$url/?to=https://example.net", browserInput("example.org/?to=https://example.net"))
        assertNull(webUrl("http://example.org/"))
        assertNull(publicAsset("http://example.org/"))
    }

    @Test fun continuesToRejectConfusingCredentialsAndNonWebSchemes() {
        listOf("localhost", "http://127.0.0.1", "ß.internal", "intent://example.org", "example.org:",
            "example.org:0", "a.com:65536", "http://example.org:80:123", "https://user@example.org",
            "https://user:pass@example.org", "data:text/plain,example.org", "user%40example.org",
            "a.b\u200bc", "https://example.org/path\n.com", "javascript:alert(1)",
            "file:///tmp/pic", "example.org/unsafe.apk", "example .org", "//example.org").forEach {
            assertNull(it, browserInput(it))
        }
    }

    @Test fun domainsFromSearchBypassSuggestionsAndSharedLinksKeepTheFormatAction() {
        for (term in listOf("example.org", "mañana.es/día", "http://example.org/cover art",
                "https://example.org/video name", "example.org/clip?other=https://example.net")) {
            assertNotNull(term, typedSearchAddress(term, linksIn(term)))
            assertEquals(browserInput(term), typedSearchAddress(term, linksIn(term)))
        }
        for (term in listOf("https://example.org/watch", "https://example.org https://example.net",
                "Busca en https://example.org", "música en directo", "user@example.org")) {
            assertNull(term, typedSearchAddress(term, linksIn(term)))
        }
    }

    @Test fun doNotOfferWebSearchForCredentialsAddressesOrPrivateArguments() {
        assertEquals("música 東京", addressSearchQuery(" música 東京  "))
        for (text in listOf("https://example.org/", "example.org", "a@b", "token=abc", "test#code",
                "some%20word", "unterminated:", "test\nword", "a\u200bb", "x".repeat(300))) {
            assertNull(text, addressSearchQuery(text))
        }
    }

    @Test fun onlyTheTestedLandingPageGetsDesktopUntilTheUserMakesAChoice() {
        val tab = BrowserTab()
        val main = "https://www.tudou.com/"
        assertFalse(tab.displayFor("https://www.tudou.com.evil.net/"))
        assertFalse(tab.displayFor(main + "watch"))
        assertTrue(tab.displayFor(main))
        assertTrue(tab.displayFor(main + "news"))
        assertFalse(tab.displayFor("https://example.com/"))
        assertTrue(tab.displayFor(main.dropLast(1)))
        tab.chooseDesktop(false)
        assertFalse(tab.displayFor(main))
        tab.chooseDesktop(true)
        assertTrue(tab.displayFor("https://example.com/"))
    }

    @Test fun chromiumConstructorDifferencesDoNotDropRealErrors() {
        assertTrue(sameWebDocument(url, "https://EXAMPLE.org:443/"))
        assertTrue(sameWebDocument("$url/día?q=1#abc", "$url/d%C3%ADa?q=1"))
        assertFalse(sameWebDocument("$url/x?video=1", "$url/x?video=2"))
        assertFalse(sameWebDocument(url, "https://example.org.evil.test"))
        assertFalse(sameWebDocument("$url/old", "$url/new"))
        assertFalse(sameWebDocument("$url:8443", url))
        assertFalse(sameWebDocument(null, null))
    }

    @Test fun onlyExplicitPublicGetsCanBeRetriedAfterConnectivityReturns() {
        val link = "https://x.com/NASA/status/1902118174591521056"
        assertEquals(link, browserRetryTarget(link, link, dns, "GET", false, false))
        assertEquals(url, browserRetryTarget(url, "$url/", timeout, "GET", false, false))
        for (other in listOf("$url/checkout", "$url/login", "$url/private/file", "$url/clip.mp4",
            "$url/?access_token=temp", "$url/#token", "$url/?id=foo")) {
            assertNull(other, browserRetryTarget(other, other, dns, "GET", false, false))
        }
        assertNull(browserRetryTarget(null, url, dns, "GET", false, false))
        assertNull(browserRetryTarget(url, "$url/redirect", dns, "GET", false, false))
        assertNull(browserRetryTarget(url, url, dns, "POST", false, false))
        assertNull(browserRetryTarget(url, url, dns, "GET", true, false))
        assertNull(browserRetryTarget(url, url, dns, "GET", false, true))
        assertNull(browserRetryTarget(url, url, WebViewClient.ERROR_FAILED_SSL_HANDSHAKE, "GET", false, false))
        assertNull(browserRetryTarget(url, url, WebViewClient.ERROR_UNSAFE_RESOURCE, "GET", false, false))
    }

    @Test fun networkMessagesKeepSecurityAndTimeoutErrorsDistinct() {
        assertNotEquals(browserError(dns, false), browserError(timeout, false))
        assertEquals(browserError(dns, true), browserError(timeout, true))
        assertNotEquals(browserError(dns, true), browserError(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE, true))
        assertNotEquals(browserError(dns, false), browserError(WebViewClient.ERROR_UNSAFE_RESOURCE, false))
    }

    @Test fun aStoredPublicQueryCanSurviveFailureButNeverAuthorizesAnAutomaticGet() {
        val page = "$url/watch?v=123"
        val saved = BrowserEntry(page, "Saved", desktop = true)
        fun keep(entry: BrowserEntry? = saved, attempted: String = page, code: Int = dns,
                 method: String = "GET", privateTab: Boolean = false, sensitive: Boolean = false,
                 redirected: Boolean = false) =
            retainedBrowserTab(entry, attempted, code, method, privateTab, sensitive, redirected)
        assertSame(saved, keep())
        assertSame(saved, keep(code = timeout))
        assertSame(saved, keep(code = WebViewClient.ERROR_CONNECT))
        assertNull(browserRetryTarget(page, page, dns, "GET", false, false))
        assertNull(keep(entry = null))
        assertNull(keep(attempted = "$url/watch?v=456"))
        assertNull(keep(attempted = "$page#code=temporary"))
        assertNull(keep(method = "POST"))
        assertNull(keep(privateTab = true))
        assertNull(keep(sensitive = true))
        assertNull(keep(redirected = true))
        assertNull(keep(code = WebViewClient.ERROR_FAILED_SSL_HANDSHAKE))
        assertNull(keep(code = WebViewClient.ERROR_UNSAFE_RESOURCE))
        for (other in listOf("$url/login", "$url/messages", "$url/clip.mp4", "$url/?access_token=temp",
            "$page&signature=temporary", "$url/#code=temporary", "$url/checkout")) {
            assertNull(other, keep(entry = saved.copy(url = other), attempted = other))
        }
    }
}
