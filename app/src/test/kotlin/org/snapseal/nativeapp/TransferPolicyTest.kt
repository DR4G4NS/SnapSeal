package org.snapseal.nativeapp

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class TransferPolicyTest {
    @Test fun networkConstraintsHonorTheExplicitMobilePreference() {
        assertEquals("Esperando la red", networkPauseReason(false, false, false, true))
        assertNull(networkPauseReason(true, true, true, true))
        assertNull(networkPauseReason(true, false, false, false))
        assertEquals("Esperando una red sin coste", networkPauseReason(true, true, false, false))
        assertEquals("Esperando una red sin coste", networkPauseReason(true, false, true, false))
    }

    @Test fun onlyAnExplicitlyPausedPublicTransferKeepsItsLastPercentage() {
        val task = Transfer(UUID.randomUUID().toString(), "Video", "https://example.org/movie.mp4",
            Format("MP4", "best", false), stage = Stage.PAUSED, progress = 39)
        for (p in listOf(0, 39, 100)) assertEquals(p, Transfer.decode(task.copy(progress = p).encode()).progress)
        for (p in listOf(-1, 101, Int.MAX_VALUE, 4294967321L, "x")) {
            assertEquals(-1, Transfer.decode(task.encode().put("progress", p)).progress)
        }
        assertEquals(-1, Transfer.decode(task.encode().apply { remove("progress") }).progress)
        for (sample in Stage.entries.filter { it != Stage.PAUSED }.map { task.copy(stage = it) } +
            task.copy(privateDownload = true)) {
            assertFalse(sample.encode().has("progress"))
            assertEquals(-1, Transfer.decode(sample.encode().put("progress", 39)).progress)
        }
    }

    @Test fun deferredWorkSurvivesRestartButInterruptedWorkNeedsManualResume() {
        val task = Transfer(UUID.randomUUID().toString(), "Video", "https://example.org/movie.mp4",
            Format("MP4", "best", false), waitingForNetwork = true, error = "Esperando la red")
        assertEquals(task, Transfer.decode(task.encode()))
        val interrupted = task.copy(stage = Stage.RUNNING, waitingForNetwork = false)
        assertEquals(Stage.PAUSED, Transfer.decode(interrupted.encode()).stage)
        for (stage in listOf(Stage.ERROR, Stage.DONE, Stage.PAUSED)) {
            val manual = Transfer.decode(task.copy(stage = stage).encode())
            assertFalse(manual.waitingForNetwork)
            assertEquals(stage, manual.stage)
        }
    }
}
