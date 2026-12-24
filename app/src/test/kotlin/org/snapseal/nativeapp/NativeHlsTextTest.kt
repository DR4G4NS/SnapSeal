package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic, in-memory responses are used, including failure paths. */
class NativeHlsTextTest {
    private val base = "https://media.example.org/vod/"
    private val index = base + "es.m3u8"
    private val sample = "WEBVTT\n\n00:00.125 --> 00:01.500\nEspañol\n\n"

    private fun vod(vararg names: String, duration: String = "5", extra: String = "") =
        "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n$extra\n" +
            names.joinToString("\n") { "#EXTINF:$duration,\n$it" } + "\n#EXT-X-ENDLIST\n"

    private fun mapped(ticks: Long, text: String, local: String = "00:00:00.000") =
        "WEBVTT\nX-TIMESTAMP-MAP=LOCAL:$local,MPEGTS:$ticks\n\n$text\n\n"

    private suspend fun deliver(vararg files: String): String {
        var at = 0
        return NativeHlsText.read(index, emptyMap()) { _, _, _ ->
            check(at < files.size) { "Unexpected extra request" }
            files[at++]
        }.also { assertEquals(files.size, at) }
    }

    private suspend inline fun <reified T : Throwable> rejected(action: () -> Unit) {
        try {
            action()
        } catch (error: Throwable) {
            if (error is T) return
            throw error
        }
        fail("Expected ${T::class.simpleName}")
    }

    @Test fun standaloneVttKeepsStylesIdentifiersSettingsAccentsAndMultilineContent(): Unit = runBlocking {
        val source = "\uFEFFWEBVTT - pistas\nKind: captions\nLanguage: es\n\n" +
            "NOTE comment\nnot a cue\n\nSTYLE\n::cue { color: white; }\n\n" +
            "línea 1\n00:00.123 --> 00:02.000 line:70% align:start\n<v Ana>¡Qué tal! 🎵\nSí, niño\n\n"
        val result = deliver(source.replace("\n", "\r\n"))
        assertEquals("WEBVTT\n\nSTYLE\n::cue { color: white; }\n\n" +
            "línea 1\n00:00:00.123 --> 00:00:02.000 line:70% align:start\n<v Ana>¡Qué tal! 🎵\nSí, niño\n\n", result)
        assertEquals("WEBVTT\n\n00:00:00.125 --> 00:00:01.500\nEspañol\n\n", deliver(sample.trimEnd()))
    }

    @Test fun fixedMapsKeepGlobalTimesAndIgnoreDifferentIdsOnTheSameBoundaryCue(): Unit = runBlocking {
        val left = mapped(900_000, "1\n00:04.000 --> 00:06.500\nPuente")
        val right = mapped(900_000, "49\n00:04.000 --> 00:06.500\nPuente\n\n00:07.125 --> 00:09.999\nFin")
            .replace("LOCAL:00:00:00.000,MPEGTS:900000", "MPEGTS:900000, LOCAL:00:00.000")
        val result = deliver("\uFEFF" + vod("a.vtt", "b.vtt").replace("\n", "\r\n"), left,
            "\uFEFF" + right.replace("\n", "\r\n"))
        assertEquals("WEBVTT\n\n1\n00:00:04.000 --> 00:00:06.500\nPuente\n\n" +
            "00:00:07.125 --> 00:00:09.999\nFin\n\n", result)
    }

    @Test fun aWebVttMapSuppliesTheHeaderClockAndStylesOnce(): Unit = runBlocking {
        val list = vod("a", "b", extra = "#EXT-X-MAP:URI=\"shared.vtt?rev=1\"")
        val shared = "WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:900000\n\nSTYLE\n::cue { color: lime; }\n\n"
        val first = "00:00.000 --> 00:01.500\nHola\n"
        val last = "00:05.000 --> 00:06.000\nAdiós\n"
        val text = deliver(list, shared, first, last)
        assertEquals("WEBVTT\n\nSTYLE\n::cue { color: lime; }\n\n00:00:00.000 --> 00:00:01.500\nHola\n\n" +
            "00:00:05.000 --> 00:00:06.000\nAdiós\n\n", text)
        assertTrue(deliver(list, shared, "", last).contains("Adiós"))
    }

    @Test fun aSubtitleMapCannotContainMediaCuesOrASecondPlaylist(): Unit = runBlocking {
        val list = vod("a", extra = "#EXT-X-MAP:URI=\"shared.webvtt\"")
        rejected<IOException> { deliver(list, sample) }
        rejected<IOException> { deliver(list, vod("other")) }
        rejected<IOException> { deliver(list, "WEBVTT\n\n", sample) }
        rejected<IOException> { deliver(list, "WEBVTT\n\n", vod("other")) }
        rejected<IOException> { deliver(list, "WEBVTT\n\n", "\u0000mdat") }
    }

    @Test fun completedBoundaryDuplicatesDoNotShiftTheFirstNewGlobalLine(): Unit = runBlocking {
        val before = "WEBVTT\n\n15\n00:03.000 --> 00:05.000\nVieja"
        val after = "WEBVTT\n\n1\n00:03.000 --> 00:05.000\nVieja\n\n2\n00:06.000 --> 00:08.000\nNueva"
        assertEquals("WEBVTT\n\n15\n00:00:03.000 --> 00:00:05.000\nVieja\n\n" +
            "2\n00:00:06.000 --> 00:00:08.000\nNueva\n\n", deliver(vod("a", "b"), before, after))
        rejected<IOException> { deliver(vod("a", "b"), before, after.replace("Vieja", "Distinta")) }
    }

    @Test fun aNonzeroLocalMarkerEqualToTheTransportClockKeepsGlobalCueTimes(): Unit = runBlocking {
        val first = mapped(90_000, "00:01.250 --> 00:02.000\nLista", "00:01.000")
        val second = mapped(540_000, "00:06.250 --> 00:07.000\nPista", "00:06.000")
        assertEquals("WEBVTT\n\n00:00:01.250 --> 00:00:02.000\nLista\n\n" +
            "00:00:06.250 --> 00:00:07.000\nPista\n\n", deliver(vod("a", "b"), first, second))
    }

    @Test fun movingMapsRebaseNonzeroLocalTimeAndInlineKaraokeMarkers(): Unit = runBlocking {
        val first = mapped(900_000, "00:10.100 --> 00:11.900\nHola", "00:10.000")
        val second = mapped(1_350_000, "00:20.500 --> 00:22.000\nAntes <00:21.250>después", "00:20.000")
        val result = deliver(vod("a", "b"), first, second)
        assertEquals("WEBVTT\n\n00:00:00.100 --> 00:00:01.900\nHola\n\n" +
            "00:00:05.500 --> 00:00:07.000\nAntes <00:00:06.250>después\n\n", result)
    }

    @Test fun wrapOfTheMpegClockAdvancesAndAnEmptyVttSegmentStillCounts(): Unit = runBlocking {
        val first = mapped((1L shl 33) - 90_000L, "")
        val second = mapped(90_000L, "00:00.000 --> 00:01.500\nDespués")
        val third = mapped(270_045L, "00:00.000 --> 00:01.000\nFinal")
        val result = deliver(vod("a", "b", "c", duration = "2"), first, second, third)
        assertEquals("WEBVTT\n\n00:00:02.000 --> 00:00:03.500\nDespués\n\n" +
            "00:00:04.001 --> 00:00:05.001\nFinal\n\n", result)
    }

    @Test fun unmappedGlobalTimesWinOverLocalAndResetClocksUseUnroundedExtinf(): Unit = runBlocking {
        val playlist = vod("a", "b", "c", "d", duration = "2.3334", extra = "#EXT-X-MEDIA-SEQUENCE:12")
        val result = deliver(playlist, sample, "WEBVTT\n\n00:02.500 --> 00:03.500\nGlobal\n\n",
            "WEBVTT\n\n", "WEBVTT\n\n00:00.000 --> 00:00.250\nLocal\n\n")
        assertTrue(result.contains("00:00:02.500 --> 00:00:03.500\nGlobal"))
        assertTrue(result.contains("00:00:07.000 --> 00:00:07.250\nLocal"))
        assertEquals(1, result.lineSequence().count { it == "WEBVTT" })
    }

    @Test fun clippedLinesJoinAcrossOneEdgeButPreservePausesAndSimultaneousVoices(): Unit = runBlocking {
        val left = "WEBVTT\n\n00:04.100 --> 00:05.000\nSí\n\n"
        val right = "WEBVTT\n\n00:00.000 --> 00:01.000\nSí\n\n" +
            "00:00.000 --> 00:01.000 line:20%\nSí\n\n00:01.100 --> 00:01.500\nSí"
        val result = deliver(vod("a", "b"), left, right)
        assertEquals("WEBVTT\n\n00:00:04.100 --> 00:00:06.000\nSí\n\n" +
            "00:00:05.000 --> 00:00:06.000 line:20%\nSí\n\n00:00:06.100 --> 00:00:06.500\nSí\n\n", result)
    }

    @Test fun eachPublicRequestHasItsOwnBudgetAndSanitizedHeaders(): Unit = runBlocking {
        val headers = mapOf("Accept" to "text/vtt", "User-Agent" to "SnapSeal", "Range" to "bytes=0-1",
            "Cookie" to "test", "Authorization" to "test", "If-Range" to "\"sample\"", "Origin" to "file:///test")
        val playlist = vod("es/á.vtt", "https://static.example.org/second.vtt?part=2",
            extra = "#EXT-X-KEY:METHOD=NONE")
        val paths = mutableListOf<String>()
        val limits = mutableListOf<Int>()
        val result = NativeHlsText.read("$index?part=1#local", headers) { address, limit, props ->
            paths += address
            limits += limit
            assertEquals(mapOf("Accept" to "text/vtt", "User-Agent" to "SnapSeal"), props)
            if (paths.size == 1) playlist else sample
        }
        assertEquals(listOf("$index?part=1", base + "es/á.vtt", "https://static.example.org/second.vtt?part=2"), paths)
        val remaining = 8_000_000 - playlist.toByteArray().size
        assertEquals(listOf(8_000_000, remaining, remaining - sample.toByteArray().size), limits)
        assertTrue(result.contains("00:00:05.125 --> 00:00:06.500"))
    }

    @Test fun protectedTagsAreTerminalEvenAfterAPlayableEntry(): Unit = runBlocking {
        val tags = listOf("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES", "#EXT-X-SESSION-KEY:METHOD=AES-128",
            "#EXT-X-PROTECTION:ABC", "#EXT-X-DRM:ABC")
        for (tag in tags) rejected<ProtectedMedia> {
            deliver("#EXTM3U\n#EXTINF:1,\na.vtt\n$tag\n#EXTINF:1,\nb.vtt\n#EXT-X-ENDLIST")
        }
        var calls = 0
        rejected<NativeHttpError> {
            NativeHlsText.read(index, emptyMap()) { _, _, _ ->
                if (++calls == 1) vod("a", "b") else throw NativeHttpError(403)
            }
        }
        assertEquals(2, calls)
    }

    @Test fun preflightRejectsUnidentifiedRangesLiveMastersGapsAndClockChangesBeforeAnySegment(): Unit = runBlocking {
        val tags = listOf("#EXT-X-BYTERANGE:10@2", "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXT-X-DISCONTINUITY", "#EXT-X-DISCONTINUITY-SEQUENCE:1",
            "#EXT-X-PART:DURATION=0.1,URI=\"low\"", "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"low\"",
            "#EXT-X-GAP", "#EXT-X-SKIP:SKIPPED-SEGMENTS=5", "#EXT-X-PLAYLIST-TYPE:EVENT")
        for (tag in tags) rejected<IOException> { deliver(vod("a", "b", extra = tag)) }
        rejected<IOException> { deliver("#EXTM3U\n#EXTINF:1,\na.vtt") }
        rejected<IOException> { deliver("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100\nmedia.m3u8") }
        rejected<IOException> { deliver(vod("a", "b"), vod("nested")) }
    }

    @Test fun invalidUrlsAreNotFetchedAndInvalidLaterUrisPreventReadingEarlierOnes(): Unit = runBlocking {
        for (url in listOf("http://example.org/file", "https://localhost/track", "https://127.0.0.1/local",
            "file:///secret", "https://name@example.org/page", "https://example.org/sub?access_token=test")) {
            rejected<IOException> { NativeHlsText.read(url, emptyMap()) { _, _, _ -> error("Invalid URL fetched") } }
            rejected<IOException> { deliver(vod("a", url)) }
        }
    }

    @Test fun emptyMalformedAndIncoherentTracksCannotProducePartialOutput(): Unit = runBlocking {
        for (bad in listOf("", "  ", "WEBVTT", "WEBVTT\n\nNOTE vacío\n\n", "WEBVTTbad\n\n", "HTML",
            sample.replace("Español", "\u0000"), sample.replace("Español", "\uFFFD"),
            sample.replace("00:00.125", "00:60.125"), sample.replace("00:01.500", "00:00.125"),
            sample.replace("00:01.500", "00:00.100"), sample.replace("Español", ""),
            sample.replace("Español", "Primera\n00:02.000 --> 00:03.000\nOtra"),
            mapped(1L shl 33, "00:00.000 --> 00:01.000\nmal"),
            mapped(-1, "00:00.000 --> 00:01.000\nmal"),
            mapped(90, "00:00.000 --> 00:01.000\nmal").replace("LOCAL", "MPEGTS"),
            mapped(90, "00:00.000 --> 00:01.000\nmal").replace("MPEGTS", "OTHER"))) {
            rejected<IOException> { deliver(bad) }
        }
        rejected<IOException> { deliver(vod("a", "b"), "WEBVTT\n\n", "WEBVTT\n\n") }
        rejected<IOException> { deliver(vod("a", "b", "c"), sample, "") }
        rejected<IOException> { deliver(vod("a", "b"), sample, sample.replace("00:00.125", "00:30.125")) }
        val fixed = mapped(0, "00:00.000 --> 00:01.000\nFrase")
        rejected<IOException> { deliver(vod("a", "b"), fixed, fixed) }
    }

    @Test fun acceptsAtMostOneThousandSegmentsAndCountsCombinedUtf8Bytes(): Unit = runBlocking {
        val names = Array(1_000) { "$it.vtt" }
        rejected<NativeLimit> { deliver(vod(*names, "extra.vtt")) }
        var calls = 0
        val result = NativeHlsText.read(index, emptyMap()) { _, _, _ ->
            if (++calls == 1) vod(*names, duration = "2") else sample
        }
        assertEquals(1_001, calls)
        assertTrue(result.contains("00:33:18.125 --> 00:33:19.500"))
        val document = sample + "NOTE\n" + ("á".repeat(25_000) + "\n").repeat(159)
        val over = sample + "NOTE\n" + "á".repeat(25_000)
        assertTrue(document.toByteArray().size < 8_000_000)
        rejected<NativeLimit> { deliver(vod("a", "b", "c"), document, over) }
        rejected<NativeLimit> { deliver("WEBVTT\n\n" + "x".repeat(8_000_000)) }
    }

    @Test fun cancellationAfterFetchOrDuringAnOutstandingReadStopsAllFurtherRequests(): Unit = runBlocking {
        var calls = 0
        rejected<CancellationException> {
            NativeHlsText.read(index, emptyMap()) { _, _, _ ->
                if (++calls == 1) vod("a", "b") else {
                    currentCoroutineContext().cancel(CancellationException("stop"))
                    sample
                }
            }
        }
        assertEquals(2, calls)
        rejected<CancellationException> {
            NativeHlsText.read(index, emptyMap()) { _, _, _ ->
                currentCoroutineContext().cancel(CancellationException("closed"))
                throw IOException("closed stream")
            }
        }
        val waiting = CompletableDeferred<Unit>()
        var released = false
        calls = 0
        val job = launch {
            NativeHlsText.read(index, emptyMap()) { _, _, _ ->
                if (++calls == 1) vod("a", "b") else {
                    waiting.complete(Unit)
                    try { awaitCancellation() } finally { released = true }
                }
            }
        }
        withTimeout(5_000) { waiting.await(); job.cancelAndJoin() }
        assertTrue(released)
        assertEquals(2, calls)
    }
}
