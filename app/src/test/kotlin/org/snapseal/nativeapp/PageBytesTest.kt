package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.UncheckedIOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.io.ByteArrayOutputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class PageBytesTest {
    private val target = requireNotNull(NativeYouTube.page(NativeYouTubeDocumentSamples.WATCH))
    private val prefix = "<script>var ytInitialPlayerResponse = "
    private val suffix = ";</script><body>" + "x".repeat(500_000)

    @Test fun exactSizeAndPartialBuffers() {
        val stream = PageBytes("abcdefg".byteInputStream(), 7, EmptyCoroutineContext)
        assertEquals(7, stream.available())
        assertEquals('a'.code, stream.read())
        assertEquals(2L, stream.skip(2))
        val dst = ByteArray(9)
        assertEquals(4, stream.read(dst, 2, 7))
        assertEquals("defg", dst.decodeToString(2, 6))
        assertEquals(0, stream.read(dst, 9, 0))
        assertEquals(0, stream.available())
        assertEquals(-1, stream.read(dst))
        assertEquals(-1, stream.read())
        assertThrows(IndexOutOfBoundsException::class.java) { stream.read(dst, 8, 2) }
    }

    @Test fun oversizedResponsesAreRejectedAfterDecompressionAndOnSingleByteReads() {
        val raw = ByteArrayOutputStream()
        GZIPOutputStream(raw).use { it.write(ByteArray(2048)) }
        assertTrue(raw.size() < 256)
        val input = PageBytes(GZIPInputStream(raw.toByteArray().inputStream()), 256, EmptyCoroutineContext)
        assertThrows(NativeLimit::class.java) { input.readBytes() }
        val bytes = PageBytes("abc".byteInputStream(), 2, EmptyCoroutineContext)
        assertEquals(2, bytes.read(ByteArray(2)))
        assertThrows(NativeLimit::class.java) { bytes.read() }
    }

    @Test fun cancellationDoesNotReadAhead() {
        val job = Job()
        val source = "unchanged".byteInputStream()
        val stream = PageBytes(source, 10, job)
        job.cancel()
        assertThrows(CancellationException::class.java) { stream.read() }
        assertThrows(CancellationException::class.java) { stream.read(ByteArray(4)) }
        assertEquals(9, source.available())
    }

    @Test fun streamingStopsAtThePublicResponseWithoutFetchingTheRestOfTheDocument() {
        val player = """{"videoDetails":{"videoId":"${target.id}","lengthSeconds":"14"},"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","contentLength":"30001"}]}}"""
        val source = (prefix + player + suffix).byteInputStream()
        val input = PageBytes(source, 128000, EmptyCoroutineContext)
        var bytes = 0L
        val result = NativeYouTube.parseDocument(target, input.bufferedReader(), false, NativeYouTube.Purpose.PLAYBACK) {
            bytes = it.audioBytes
        }
        assertNull(result)
        assertEquals(30001L, bytes)
        assertTrue(source.available() > 400000)
    }

    @Test fun denialIsTerminalBeforeLargeTrailingRecommendations() {
        val player = """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
        val source = (prefix + player + suffix).byteInputStream()
        assertThrows(YouTubeAccessDenied::class.java) {
            val reader = PageBytes(source, 128000, EmptyCoroutineContext).bufferedReader()
            NativeYouTube.parseDocument(target, reader, true, NativeYouTube.Purpose.CHECK_ACCESS)
        }
        assertTrue(source.available() > 400000)
    }

    @Test fun aPageWithoutAPlayerCannotOutgrowTheTransportBudget() {
        val bad = PageBytes(ByteArrayInputStream(("a".repeat(600000)).toByteArray()), 50000, EmptyCoroutineContext)
        val failure = runCatching {
            NativeYouTube.parseDocument(target, bad.bufferedReader(), false, NativeYouTube.Purpose.DETAILS)
        }.exceptionOrNull()
        assertTrue(failure is NativeLimit || failure is UncheckedIOException && failure.cause is NativeLimit)
    }
}
