package org.snapseal.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryConversionTest {
    @Test fun timestampsAndEmptyEndDoNotConfuseZeroWithTheWholeFile() {
        assertEquals(Cut(1234L, 0L), audioCut("1,234", "", 3000L))
        assertEquals(1766L, Cut(1234L, 0L).length(3000L))
        assertEquals(1500L, Cut(1500L, 3025L).length(3000L))
        assertEquals(1750L, Cut(500L, 2250L).length(0L))
        assertEquals(0L, Cut(500L, 0L).length(0L))
        assertNull(audioCut("0", "0", 3000L))
        assertNull(audioCut("2.5", "2,50", 3000L))
        assertNull(audioCut("3", "", 3000L))
        assertNull(audioCut("0", "3.1", 3000L))
        assertNull(audioCut("10:90", "123", 0L))
        assertEquals(Cut(3723004L, 0L), audioCut("1:02:03.004", "", 0L))
    }

    @Test fun ffmpegMicrosecondsOnlyAdvanceAndIgnoreDiagnosticText() {
        val readings = mutableListOf<Long>()
        val meter = LibraryAudioClock { readings.add(it) }
        listOf("out_time_us=-42", "diagnostic out_time_us=999999999", "progress=continue",
            "out_time_us=0", "out_time_ms=0", "out_time_us=1000001", "out_time_ms=1000001",
            "out_time_us=N/A", "out_time_us=500000", "out_time_ms=2181000",
            "out_time_us=999999999999999999999", "progress=end").forEach(meter::read)
        assertEquals(listOf(0L, 1000L, 2181L), readings)
    }

    @Test fun fractionsNeverClaimPublicationBeforeRegistration() {
        assertEquals(-1, AudioUpdate(AudioStep.READING).percent)
        assertEquals(25, AudioUpdate(AudioStep.READING, 250L, 1000L).percent)
        assertEquals(99, AudioUpdate(AudioStep.CONVERTING, 2040L, 2000L).percent)
        assertEquals(99, AudioUpdate(AudioStep.READING, Long.MAX_VALUE, Long.MAX_VALUE).percent)
        assertEquals(-1, AudioUpdate(AudioStep.SAVING).percent)
        assertEquals(100, AudioUpdate(AudioStep.DONE).percent)
    }

    @Test fun spaceEstimatesUseMillisecondsBitsAndTheSelectedInterval() {
        assertEquals(32000L, expectedAudioBytes(2000L, 128))
        assertEquals(0L, expectedAudioBytes(0L, 192))
        assertTrue(audioSpaceFits(50000L, 16000L, 32000L))
        assertFalse(audioSpaceFits(45000L, 16000L, 32000L))
        assertFalse(audioSpaceFits(Long.MAX_VALUE, Long.MAX_VALUE - 1, 1024))
        assertFalse(audioSpaceFits(50000L, 12L, expectedAudioBytes(Long.MAX_VALUE, 192)))
    }

    @Test fun outputLengthAllowsEncoderPaddingAndRejectsTruncation() {
        assertTrue(validAudioLength(2000, 2052))
        assertTrue(validAudioLength(2000, 1997))
        assertTrue(validAudioLength(0, 3000))
        assertFalse(validAudioLength(2000, 1100))
        assertFalse(validAudioLength(2000, 3000))
        assertFalse(validAudioLength(220, 50))
        assertFalse(validAudioLength(0, 0))
    }

    @Test fun retriesPreserveSuccessfulRowsEvenIfTheNamesAreRepeated() = runBlocking {
        val batch = LibraryAudioBatch(listOf("a", "a", "b"))
        val processed = mutableListOf<Int>()
        val issue = batch.run { index, _ ->
            processed.add(index)
            if (index == 1) error("codec")
        }
        assertEquals("codec", issue?.message)
        assertEquals(2, batch.saved)
        assertNull(batch.run { index, _ -> processed.add(index) })
        assertEquals(listOf(0, 1, 2, 1), processed)
        assertEquals(3, batch.saved)
    }

    @Test fun cancellationStopsFurtherInputsAndLeavesTheRemainderRetryable() = runBlocking {
        val batch = LibraryAudioBatch(listOf(0, 1, 2))
        val processed = mutableListOf<Int>()
        val result = runCatching {
            batch.run { index, _ ->
                processed.add(index)
                if (index == 1) throw CancellationException()
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, batch.saved)
        assertNull(batch.run { _, item -> processed.add(item) })
        assertEquals(listOf(0, 1, 1, 2), processed)
    }

    @Test fun cancellationAfterRegistrationCannotDuplicateTheFinishedSong() = runBlocking {
        val batch = LibraryAudioBatch(listOf("canción", "canción", "canción"))
        val saved = mutableListOf<Int>()
        val cancelled = runCatching {
            batch.run { index, _ ->
                saved.add(index)
                batch.registered(index)
                if (index == 1) throw CancellationException()
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(2, batch.saved)
        assertNull(batch.run { index, _ ->
            saved.add(index)
            batch.registered(index)
        })
        assertEquals(listOf(0, 1, 2), saved)
        assertEquals(3, batch.saved)
    }

    @Test fun noSpaceStopsABatchInsteadOfCopyingAllRemainingSources() = runBlocking {
        val batch = LibraryAudioBatch(List(10000) { it })
        val processed = mutableListOf<Int>()
        val issue = batch.run { index, _ ->
            processed.add(index)
            if (index == 3) throw AudioOutOfSpace()
        }
        assertTrue(issue is AudioOutOfSpace)
        assertEquals(listOf(0, 1, 2, 3), processed)
        assertEquals(3, batch.saved)
    }
}
