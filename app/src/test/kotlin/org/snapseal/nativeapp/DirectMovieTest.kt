package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DirectMovieTest {
    @Test fun acceptsOnlyCompleteAndConsistentLengths() {
        assertEquals(MovieResponse(0, 400, 400), movieResponse(200, "video/mp4; codecs=avc", 400, null))
        assertEquals(MovieResponse(5, 20, 15), movieResponse(206, "video/mp4", 15, "bytes 5-19/20"))
        assertNull(movieResponse(200, "text/html", 80, null))
        assertNull(movieResponse(200, "video/mp4", -1, null))
        assertNull(movieResponse(206, "video/mp4", 20, "bytes 0-18/20"))
        assertNull(movieResponse(206, "video/mp4", 21, "bytes 0-20/20"))
        assertNull(movieResponse(206, "video/mp4", 20, "bytes 0-19/*"))
        assertNull(movieResponse(206, "video/mp4", 20, "bytes 0-19/18446744073709551615"))
        assertNull(movieResponse(403, "video/mp4", 555, null))
    }

    @Test fun resumesOnlyWithTheSameStrongValidator() {
        val r = MovieResponse(100, 200, 100)
        assertTrue(r.canAppend(100, "\"id\"", "\"id\""))
        assertFalse(r.canAppend(100, "\"id\"", "\"new\""))
        assertFalse(r.canAppend(99, "\"id\"", "\"id\""))
        assertFalse(r.canAppend(100, null, null))
        assertFalse(r.canAppend(100, "W/\"id\"", "W/\"id\""))
        assertFalse(r.canAppend(100, "\"\n\"", "\"\n\""))
        assertFalse(r.copy(length = 1).canAppend(100, "\"id\"", "\"id\""))
    }

    @Test fun writesExactlyTheExpectedBytesAndReportsTotalAfterResume() = runBlocking {
        val output = ByteArrayOutputStream()
        val values = mutableListOf<TransferProgress>()
        val input = ByteArray(4) + "ftypisom".toByteArray() + ByteArray(188) { it.toByte() }
        input.inputStream().copyMovie(output, MovieResponse(0, 120, 120), 0) { values += it }
        input.inputStream(120, 80).copyMovie(output, MovieResponse(120, 200, 80), 0) { values += it }
        assertArrayEquals(input, output.toByteArray())
        assertEquals(200L, values.last().downloadedBytes)
        assertTrue(values.last().finishing)
        assertTrue(values.zipWithNext().all { it.first.downloadedBytes <= it.second.downloadedBytes })
    }

    @Test fun rejectsTruncatedAndDisguisedResponses() {
        fun read(data: ByteArray) = runBlocking {
            data.inputStream().copyMovie(ByteArrayOutputStream(), MovieResponse(0, 40, 40), 0) {}
        }
        assertThrows(IOException::class.java) { read(ByteArray(4) + "ftyp".toByteArray() + ByteArray(8)) }
        assertThrows(IllegalStateException::class.java) { read("<html>".repeat(10).toByteArray()) }
    }

    @Test fun selectorAndQueueRetainOnlyThePublicPageAndItsStableKey() {
        val post = "ABCDEFGH1234"
        val link = "https://www.snapchat.com/spotlight/$post"
        val src = PageSource("spotlight-$post", "https://cf-st.sc-cdn.net/d/abc?uc=1", "Video", "", "", height = 960)
        val item = Spotlight.metadata(link, src, 70000, true)
        assertEquals("960p · MP4", item.formats.first().label)
        assertEquals(70000L, item.formats.first().bytes)
        assertEquals(link, item.clip.url)
        assertEquals(src.url, item.streams.single().url)
        assertTrue((item.formats + item.additional).all { it.pageSource == src.key })
        assertTrue(item.additional.any { it.conversion == "opus" })
        assertTrue(Spotlight.metadata(link, src, 70000, false).formats.none { it.audio })
    }
}
