package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryPublicationTest {
    @Test fun verifiesStoredBytesIncludingUnknownLengths(): Unit = runBlocking {
        val data = ByteArray(2 * 128 * 1024 + 43) { (it * 7).toByte() }
        val output = ByteArrayOutputStream()
        val proof = data.inputStream().measureCopy(0, output)
        assertEquals(data.size.toLong(), proof.bytes)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(data), proof.sha256)
        assertTrue(proof.matches(output.toByteArray().inputStream().measureCopy(proof.bytes)))
        val changed = data.copyOf().also { it[128 * 1024]++ }
        assertFalse(proof.matches(changed.inputStream().measureCopy(proof.bytes)))
    }

    @Test fun rejectsShortExcessStalledAndEmptyReads(): Unit = runBlocking {
        val data = ByteArray(1024) { 9 }
        val stalled = object : InputStream() {
            override fun read() = 0
            override fun read(bytes: ByteArray, offset: Int, length: Int) = 0
        }
        assertTrue(runCatching { stalled.measureCopy(0) }.isFailure)
        assertTrue(runCatching { ByteArrayInputStream(ByteArray(0)).measureCopy(0) }.isFailure)
        assertTrue(runCatching { data.inputStream().measureCopy(1025L) }.isFailure)
        val output = ByteArrayOutputStream()
        assertTrue(runCatching { data.inputStream().measureCopy(30L, output) }.isFailure)
        assertEquals(0, output.size())
    }

    @Test fun cancellationStopsBeforeAnotherChunk(): Unit = runBlocking {
        var written = 0
        val work = launch {
            val task = currentCoroutineContext().job
            val output = object : OutputStream() {
                override fun write(value: Int) = error("Expected block output")
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    written += length
                    task.cancel()
                }
            }
            ByteArray(1024 * 1024).inputStream().measureCopy(0, output)
            error("Cancelled publication must not finish")
        }
        work.join()
        assertTrue(work.isCancelled)
        assertEquals(128 * 1024, written)
    }

    @Test fun namesAvoidExistingSiblingsWithoutSplittingBaseNames() {
        val names = setOf("sesión.01.mp4", "sesión.01 (1).mp4")
        assertEquals("Sesión.01 (2).mp4", availableName("Sesión.01.mp4", names))
        assertEquals("Sesión.01.mp3", availableName("Sesión.01.mp3", names))
        assertEquals("Foto (1)", availableName("Foto", setOf("foto")))
    }
}
