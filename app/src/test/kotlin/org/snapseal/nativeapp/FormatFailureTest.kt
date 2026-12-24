package org.snapseal.nativeapp

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class FormatFailureTest {
    private val players = PublicPlayers(listOf("https://www.example.org/watch"))

    @Test fun officialLinksCanExplainAnEmptyOfferButNeverHideRestrictionsOrOfflineErrors() {
        for (detail in listOf(NO_FORMATS, UNSUPPORTED, NO_PUBLIC_FORMATS)) {
            val failure = IllegalStateException(detail)
            assertSame(failure, failure.withOfficialPlayer(null))
            assertSame(players, failure.withOfficialPlayer(players))
        }
        for (failure in listOf(ProtectedMedia(), NativeDriveConfirmation(), YouTubeAccessDenied(YouTubeRestriction.AGE),
            IllegalStateException(NOT_FOUND), CancellationException(NO_FORMATS), adapterFailure("connection timed out"),
            adapterFailure("HTTP error 401: no formats"), adapterFailure("DRM content"), players)) {
            assertSame(failure, failure.withOfficialPlayer(players))
        }
    }

    @Test fun accessErrorsStopTheLookupButNetworkInterruptionsCanBeRetried() {
        for (status in listOf(401, 403, 429, 451)) assertTrue(NativeHttpError(status).stopFormatLookup)
        assertTrue(NativeHttpError(302, SearchRedirect.VERIFICATION).stopFormatLookup)
        assertTrue(ProtectedMedia().stopFormatLookup)
        assertTrue(NativeDriveConfirmation().stopFormatLookup)
        assertTrue(players.stopFormatLookup)
        for (reason in YouTubeRestriction.entries) assertTrue(YouTubeAccessDenied(reason).stopFormatLookup)
        for (status in listOf(408, 500, 503, 504)) assertFalse(NativeHttpError(status).stopFormatLookup)
        assertFalse(IOException("disconnected").stopFormatLookup)
        assertFalse(adapterFailure("network connection timed out").stopFormatLookup)
    }

    @Test fun rawProviderOutputNeverBecomesAUserMessageOrMasksAnAccessRestriction() {
        for (text in listOf("HTTP Error 403: Forbidden", "HTTP 401", "HTTP/2 451", "status code: 429",
            "Sign in to confirm", "Video is DRM protected", "private video", "Too Many Requests",
            "not available in your country", "This video requires authentication")) {
            val cause = adapterFailure("ERROR: https://site.example/private-value\n$text. No formats found")
            assertTrue(text, cause.stopFormatLookup)
            assertFalse(cause.message.orEmpty().contains("private-value"))
        }
        assertEquals(UNSUPPORTED, adapterFailure("unsupported URL: https://site.example/429077").message)
        assertEquals(NO_FORMATS, adapterFailure("Clip 4030123: Requested format is not available").message)
        assertEquals(NOT_FOUND, adapterFailure("unknown problem").message)
    }
}
