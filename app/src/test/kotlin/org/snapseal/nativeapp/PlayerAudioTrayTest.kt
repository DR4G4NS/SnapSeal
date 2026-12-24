package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAudioTrayTest {
    @Test fun compactLyricsFollowTheSameTimestampBeforeAndAfterSeeking() {
        val lines = parseLyrics((1..6).joinToString("\n") { "[00:0$it.00]Verso $it" })
        assertEquals(-1, lines.verseAt(999L))
        assertEquals(0, lines.verseAt(1000L))
        assertEquals(2, lines.verseAt(3999L))
        assertEquals(5, lines.verseAt(12_000L))
        assertEquals(1, lines.verseAt(2100L))
        for (n in lines.indices) {
            val start = lines.excerptStart(n)
            assertTrue(n in start until start + 3)
            assertTrue(start >= 0 && start + 3 <= lines.size)
        }
        assertEquals(0, lines.excerptStart(-1))
        assertEquals(2, lines.excerptStart(3))
        assertEquals(3, lines.excerptStart(5))
    }

    @Test fun plainLyricsKeepTheFirstLinesWithoutFalseSynchronization() {
        val lines = parseLyrics("Una\nOtra")
        assertEquals(-1, lines.verseAt(4000L))
        assertEquals(0, lines.excerptStart(-1))
        assertEquals(-1, emptyList<LyricLine>().verseAt(1000L))
    }

    @Test fun upwardGripDistinguishesFlickDragAndCancellationDistance() {
        assertTrue(opensAudioQueue(0f, -136f, 3f, 1100))
        assertTrue(opensAudioQueue(6f, -42f, 2f, 120))
        assertFalse(opensAudioQueue(2f, -40f, 2f, 650))
        assertFalse(opensAudioQueue(128f, -110f, 2f, 220))
        assertFalse(opensAudioQueue(0f, 155f, 2f, 160))
    }
}
