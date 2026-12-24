package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AdapterOutputTest {
    private class Chunks(text: String, private val step: Int) : ByteArrayInputStream(text.toByteArray()) {
        var closed = false
        override fun available() = 0
        override fun read(bytes: ByteArray, off: Int, len: Int) = super.read(bytes, off, minOf(len, step))
        override fun close() { closed = true }
    }

    /** A producer with no newline or EOF. Fail the test instead of hanging
     * if the reader ever stops checking the bound or cancellation. */
    private class Endless(val onRead: (Int) -> Unit = {}) : InputStream() {
        var reads = 0
        var closed = false
        override fun read(): Int = error("Unexpected byte-by-byte read")
        override fun read(bytes: ByteArray, off: Int, len: Int): Int {
            onRead(++reads)
            check(reads <= 32) { "Reader did not stop" }
            bytes.fill(120, off, off + len)
            return len
        }
        override fun close() { closed = true }
    }

    @Test fun splitUtf8AndEveryLineEndingMatchTheOriginalReader(): Unit = runBlocking {
        for (text in listOf("", "{}", "\r\n", "\n\r\r\n", "a\r\nb\n\nc\r", "á🎞中\r\nÑ\rd\n☀",
                "x".repeat(8191) + "\r\nlast", """{"hello":"🌏"}""".repeat(2400))) {
            val lines = text.reader().buffered().useLines { it.toList() }
            for (size in listOf(1, 3, 17, 8192)) {
                val json = Chunks(text, size)
                assertEquals(lines.joinToString(""), json.readAdapterJson())
                assertTrue(json.closed)
                if (lines.all { it.length <= 8192 }) {
                    val tool = Chunks(text, size)
                    val observed = mutableListOf<String>()
                    tool.readToolLines { observed.add(it) }
                    assertEquals(lines, observed)
                    assertTrue(tool.closed)
                }
            }
        }
    }

    @Test fun accumulatedLimitIsExclusiveCountsUtf16AndStopsBeforeTheEndOfALine(): Unit = runBlocking {
        val text = "A\r\n😀\nñ"
        assertEquals("A😀ñ", Chunks(text, 1).readAdapterJson(limit = 5))
        for (source in listOf(Chunks(text, 1), Chunks("abcd", 20))) {
            val failure = runCatching { source.readAdapterJson(limit = 4) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals("Respuesta demasiado grande.", failure?.message)
            assertTrue(source.closed)
        }
        val stream = Endless()
        val error = runCatching { stream.readAdapterJson(limit = 12_000) }.exceptionOrNull()
        assertEquals("Respuesta demasiado grande.", error?.message)
        assertTrue(stream.closed)
        assertTrue(stream.reads in 1..4)
    }

    @Test fun traceMarkersCanCrossBlocksAndDoNotCountTowardsJson(): Unit = runBlocking {
        val messages = "[start]\r[load] m3u8\n[load] manifest\r\n[load] manifest then API JSON\n" +
            "[load] API JSON " + "x".repeat(20_000) + " webpage\r\n[info] webpage\r"
        val body = "{\"name\":\r\n\"Vídeo\"}"
        val expected = body.replace("\r\n", "")
        for (size in listOf(1, 5, 8192)) {
            val steps = mutableListOf<String>()
            val result = Chunks(messages + body, size).readAdapterJson(
                trace = { stage, elapsed -> assertTrue(elapsed >= 0); steps.add(stage) },
                limit = expected.length + 1)
            assertEquals(expected, result)
            assertEquals(listOf("adapter-step", "adapter-playlist", "adapter-playlist", "adapter-data",
                "adapter-page", "adapter-selection", "adapter-output"), steps)
        }
        assertEquals("[1,2]", Chunks("[1,\n2]", 1).readAdapterJson())
    }

    private val sample = "snap:50.0%|200|400|NA|42.5|downloading"
    private val done = "snap:100%|400|400|NA|NA|finished"

    @Test fun transferAndDiagnosticsSeparateValidProgressAndPreserveTheFirstTitle(): Unit = runBlocking {
        val title = "snap-title:\"🥁 Música\""
        val text = "intro\r\n$sample\r$title\nsnap:bad\r\nsnap-title:later\n$done"
        val expected = listOf(TransferProgress.parse(sample), TransferProgress.parse(done))
        for (size in listOf(1, 7, 8192)) {
            val samples = mutableListOf<TransferProgress>()
            assertEquals("\"🥁 Música\"", Chunks(text, size).readAdapterMessages(false) { samples.add(it) })
            assertEquals(expected, samples)
            samples.clear()
            assertEquals("\nintro\n$title\nsnap:bad\nsnap-title:later",
                Chunks(text, size).readAdapterMessages(true) { samples.add(it) })
            assertEquals(expected, samples)
            assertEquals("\nintro\n$sample\n$title\nsnap:bad\nsnap-title:later\n$done",
                Chunks(text, size).readAdapterMessages(stderr = true))
        }
    }

    @Test fun oversizedMessagesNeverBecomeProgressOrTitlesAndKeepTheErrorTail(): Unit = runBlocking {
        val giant = "x".repeat(210_000)
        val line = "snap-title:$giant$sample"
        val maximum = "a".repeat(8192 - "snap-title:".length)
        val stdout = "$line\nsnap-title:$maximum!\rsnap-title:$maximum\r\n$sample\nsnap:$giant$done"
        val samples = mutableListOf<TransferProgress>()
        val result = Chunks(stdout, 137).readAdapterMessages(false) { samples.add(it) }
        assertEquals(maximum, result)
        assertEquals(listOf(TransferProgress.parse(sample)), samples)
        val diagnostic = "intro\r$line\n$giant ERROR HTTP Error 429"
        val error = Chunks(diagnostic, 8192).readAdapterMessages(true) { fail("False progress") }
        assertEquals(diagnostic.takeLast(3072), error)
        assertTrue(adapterFailure(error).stopFormatLookup)
        val many = "diagnostic\r\n".repeat(600) + "$sample\r\nlast"
        assertEquals(("\ndiagnostic".repeat(600) + "\nlast").takeLast(3072),
            Chunks(many, 31).readAdapterMessages(true) {})
    }

    @Test fun toolPipesDrainLongDiagnosticsAndResumeAtTheNextCompleteLine(): Unit = runBlocking {
        val text = "x".repeat(100_000) + "out_time_us=900\r\nout_time_us=1024\nprogress=end"
        val lines = mutableListOf<String>()
        Chunks(text, 15).readToolLines { lines.add(it) }
        assertEquals(listOf("out_time_us=1024", "progress=end"), lines)
        val unused = Chunks(text, 29)
        unused.readToolLines()
        assertTrue(unused.closed)
        assertEquals(-1, unused.read())
    }

    @Test fun interruptedPipePreservesCancellationOrTheOriginalIoError(): Unit = runBlocking {
        val error = InterruptedIOException("pipe")
        val failed = Endless { throw error }
        assertSame(error, runCatching { failed.readAdapterJson() }.exceptionOrNull())
        assertTrue(failed.closed)
        for (interrupt in listOf(false, true)) {
            lateinit var stream: Endless
            val failure = runCatching {
                coroutineScope {
                    val reader = coroutineContext.job
                    stream = Endless { count ->
                        if (count == 12) {
                            reader.cancel()
                            if (interrupt) throw error
                        }
                    }
                    stream.readAdapterMessages(stderr = true)
                }
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertEquals(12, stream.reads)
            assertTrue(stream.closed)
        }
    }
}
