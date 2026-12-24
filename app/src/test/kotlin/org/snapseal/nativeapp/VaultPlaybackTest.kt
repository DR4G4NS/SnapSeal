package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultPlaybackTest {
    @Test fun referenceRatesAndLocalizedNumbers() {
        assertEquals(listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f), VaultRate.entries.map { it.speed })
        assertEquals("1,25×", VaultRate.ONE_AND_QUARTER.label("es"))
        assertEquals("1.25×", VaultRate.ONE_AND_QUARTER.label("en"))
        assertEquals("0,5×", VaultRate.HALF.label("pt-BR"))
        assertEquals("1×", VaultRate.NORMAL.label("es"))
    }

    @Test fun changingRateDuringPauseNeverStartsTheDecoder() {
        val writes = mutableListOf<Float>()
        val speed = VaultRateSession { writes.add(it) }
        assertTrue(speed.choose(VaultRate.HALF, playing = false))
        assertTrue(speed.choose(VaultRate.ONE_AND_HALF, playing = false))
        assertFalse(speed.hold(playing = false))
        assertTrue(writes.isEmpty())
        assertTrue(speed.onPlay())
        assertTrue(speed.onPlay())
        assertEquals(listOf(1.5f), writes)
        assertTrue(speed.choose(VaultRate.NORMAL, playing = false))
        assertEquals(listOf(1.5f), writes)
        assertTrue(speed.onPlay())
        assertEquals(listOf(1.5f, 1f), writes)
    }

    @Test fun releaseCancelPauseAndReplacementRestoreTheChosenRate() {
        val writes = mutableListOf<Float>()
        val speed = VaultRateSession { writes.add(it) }
        assertTrue(speed.choose(VaultRate.THREE_QUARTERS, playing = true))
        assertTrue(speed.hold(playing = true))
        assertTrue(speed.release(playing = true))
        assertTrue(speed.release(playing = true))
        assertEquals(listOf(.75f, 2f, .75f), writes)
        assertTrue(speed.hold(playing = true))
        assertTrue(speed.release(playing = false))
        assertEquals(2f, writes.last())
        assertTrue(speed.onPlay())
        assertEquals(.75f, writes.last())
        assertTrue(speed.hold(playing = true))
        speed.newDecoder()
        assertEquals(2f, writes.last())
        assertTrue(speed.onPlay())
        assertEquals(.75f, writes.last())
        assertEquals(VaultRate.NORMAL, VaultRateSession { false }.chosen)
    }

    @Test fun unsupportedRatesKeepTheLastKnownSpeedAndDoNotStopOtherTracks() {
        val speed = VaultRateSession { it < 1f }
        assertTrue(speed.choose(VaultRate.HALF, playing = true))
        assertFalse(speed.choose(VaultRate.ONE_AND_HALF, playing = true))
        assertFalse(speed.hold(playing = true))
        assertEquals(VaultRate.HALF, speed.chosen)
        speed.newDecoder()
        assertTrue(speed.choose(VaultRate.DOUBLE, playing = false))
        assertFalse(speed.onPlay())
        assertEquals(VaultRate.NORMAL, speed.chosen)
        assertTrue(speed.onPlay())
    }

    @Test fun aspectModesKeepTheVideoRatioExceptForExplicitStretch() {
        fun frame(aspect: VaultAspect) = aspect.size(360, 640, 320, 240)
        assertNull(VaultAspect.FIT.size(0, 640, 320, 240))
        assertEquals(360 to 270, frame(VaultAspect.FIT))
        assertEquals(360 to 270, frame(VaultAspect.WIDTH))
        assertEquals(853 to 640, frame(VaultAspect.HEIGHT))
        assertEquals(320 to 240, frame(VaultAspect.ORIGINAL))
        assertEquals(853 to 640, frame(VaultAspect.CROP))
        assertEquals(360 to 640, frame(VaultAspect.STRETCH))
        assertEquals(480 to 360, VaultAspect.HEIGHT.size(640, 360, 320, 240))
        assertEquals(VaultAspect.FIT, VaultAspect.STRETCH.next())
    }
}
