package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.snapseal.nativeapp.NativeYouTube.Purpose

class NativeYouTubeAccessTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val page = NativeYouTubeDocumentSamples.WATCH
    private val requests = listOf(Purpose.PLAYBACK, Purpose.SELECTOR, Purpose.CHECK_ACCESS)

    private fun html(data: String) = "<script>var ytInitialPlayerResponse = {$data};</script>"
    private val details = """"videoDetails":{"videoId":"$id","title":"Visible"}"""
    private val stream = """"streamingData":{"formats":[{"itag":18,"mimeType":"video/mp4","url":"https://file.googlevideo.com/public.mp4"}]}"""

    private suspend fun read(html: String, requested: Purpose, restricted: Boolean): JSONObject? =
        NativeYouTube.read(page, restricted, requested) { url, _, headers, allow ->
            assertTrue(allow(url))
            assertEquals(if (restricted) "Strict" else null, headers["YouTube-Restrict"])
            html
        }

    private suspend fun blocked(html: String, reason: YouTubeRestriction, restricted: Boolean = false) {
        for (requested in requests) {
            val error = runCatching { read(html, requested, restricted) }.exceptionOrNull()
            assertTrue("$requested expected $reason, got $error", error is YouTubeAccessDenied)
            assertSame(reason, (error as YouTubeAccessDenied).reason)
            assertEquals(reason.label, error.message)
        }
        assertNull(read(html, Purpose.DETAILS, restricted))
    }

    @Test fun explicitDenialIsTerminalWithoutDetailsEvenForQueuedSelections() = runBlocking {
        for ((code, reason) in mapOf("LOGIN_REQUIRED" to YouTubeRestriction.LOGIN,
                "AGE_VERIFICATION_REQUIRED" to YouTubeRestriction.AGE, "AGE_CHECK_REQUIRED" to YouTubeRestriction.AGE,
                "CONTENT_CHECK_REQUIRED" to YouTubeRestriction.CONFIRM, "RESTRICTED_MODE" to YouTubeRestriction.RESTRICTED)) {
            blocked(html(""""playabilityStatus":{"status":"$code"}"""), reason)
            blocked(html("""$details, $stream, "playabilityStatus":{"status":"$code"}"""), reason)
        }
    }

    @Test fun privateAndAgeUseSpecificMessagesWhenSignInIsAlsoRequired() = runBlocking {
        val login = """"playabilityStatus":{"status":"LOGIN_REQUIRED"}"""
        blocked(html(""""videoDetails":{"isPrivate":true,"videoId":"$id"}, $login"""), YouTubeRestriction.PRIVATE)
        blocked(html(""""microformat":{"playerMicroformatRenderer":{"isAgeRestricted":true}}, $login"""), YouTubeRestriction.AGE)
        blocked(html(""""playabilityStatus":{"status":"LOGIN_REQUIRED","requiresAgeVerification":true}"""), YouTubeRestriction.AGE)
    }

    @Test fun enablingRestrictedModeAfterSelectionSuppressesUnsafeOffersOnly() = runBlocking {
        val unsafe = html("""$details, $stream, "playabilityStatus":{"status":"OK"},
            "microformat":{"playerMicroformatRenderer":{"isFamilySafe":false}}""")
        assertEquals(1, read(unsafe, Purpose.PLAYBACK, false)!!.getJSONArray("formats").length())
        blocked(unsafe, YouTubeRestriction.RESTRICTED, restricted = true)
        val safe = unsafe.replace("false", "true")
        assertNotNull(read(safe, Purpose.PLAYBACK, true))
        assertNull(read(safe, Purpose.CHECK_ACCESS, true))
    }

    @Test fun onlyAnExplicitMatchingPreviewCardCanSignalAnUnsafeVideo() = runBlocking {
        val unsafe = """<head><meta property="og:url" content="$page"><meta property="og:type" content="video.other">
            <meta property="og:title" content="Título"><meta itemprop="isFamilyFriendly" content="false"></head>"""
        blocked(unsafe, YouTubeRestriction.RESTRICTED, restricted = true)
        val safe = unsafe.replace("false", "true")
        assertEquals("Título", read(safe, Purpose.DETAILS, true)?.text("title"))
        for (requested in requests) {
            assertNull(read(safe, requested, true))
            assertNull(read(unsafe.replace(id, "22222222222"), requested, true))
            assertNull(read(unsafe.replace("false", ""), requested, true))
        }
    }

    @Test fun missingOfflineAndUnrelatedResponsesDoNotBecomeDenials() = runBlocking {
        for (data in listOf("", details, "$details, $stream",
            """"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"}""",
            """$details, $stream, "playabilityStatus":{"status":"UNPLAYABLE","reason":"Private video"}""",
            """"videoDetails":{"isPrivate":true,"videoId":"22222222222"}, "playabilityStatus":{"status":"LOGIN_REQUIRED"}""",
            """$details, "playabilityStatus":{"status":"OK"}, "other":{"isPrivate":true}""")) {
            for (requested in requests) assertNull(read(html(data), requested, true))
        }
    }

    @Test fun drmRemainsDistinctFromLoginEvenWithoutVideoDetails() = runBlocking {
        for (data in listOf(""""hasDrm":true""", """"streamingData":{"formats":[{"drmFamilies":["sample"]}]}""")) {
            for (requested in requests) assertTrue(
                runCatching { read(html(data), requested, false) }.exceptionOrNull() is ProtectedMedia)
        }
    }

    @Test fun redirectsToSignInAreNotFollowedOrMistakenForOtherDomains() = runBlocking {
        for (requested in requests) {
            val error = runCatching {
                NativeYouTube.read(page, true, requested) { _, _, _, allow ->
                    assertFalse(allow("https://accounts.google.com/"))
                    assertFalse(allow("https://accounts.google.com.invalid/ServiceLogin"))
                    assertFalse(allow("https://example.org/signin"))
                    allow("https://accounts.google.com/v3/signin/identifier")
                    fail("Should have stopped before following a sign-in redirect")
                    ""
                }
            }.exceptionOrNull()
            assertSame(YouTubeRestriction.LOGIN, (error as? YouTubeAccessDenied)?.reason)
        }
    }

    @Test fun aConsentPageStopsBeforeTheRedirectOrCompatibilityStage() = runBlocking {
        for (requested in requests) for (host in listOf("consent.youtube.com", "consent.google.com")) {
            val error = runCatching {
                NativeYouTube.read(page, false, requested) { _, _, _, allow ->
                    assertFalse(allow("https://$host.invalid/m"))
                    allow("https://$host/m")
                    fail("Must stop without following the redirect")
                    ""
                }
            }.exceptionOrNull()
            assertSame(YouTubeRestriction.CONFIRM, (error as? YouTubeAccessDenied)?.reason)
        }
    }
}
