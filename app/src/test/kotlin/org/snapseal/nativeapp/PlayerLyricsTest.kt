package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLyricsTest {
    @Test fun repeatedTimestampsAndFractions() {
        val lines = parseLyrics("""
            [ar:Artista]
            [00:03.25][00:01.5]Estribillo
            [00:02.125]Estrofa
            [01:02:03.4]Final
        """.trimIndent())
        assertEquals(listOf(1500L, 2125L, 3250L, 3723400L), lines.map { it.ms })
        assertEquals(listOf("Estribillo", "Estrofa", "Estribillo", "Final"), lines.map { it.words })
    }

    @Test fun offsetAppliesToEarlierRowsAndCoalescesTranslations() {
        val lines = parseLyrics("[00:00.1]Inicio\n[00:03.00]Uno\n[00:03.0]One\n[offset:-300]")
        assertEquals(listOf(LyricLine(0, "Inicio"), LyricLine(2700, "Uno\nOne")), lines)
    }

    @Test fun readsPlainTextAndBom() {
        val lines = parseLyrics("\uFEFFPrimera\r\n\r\n[ar:Artista]\nSegunda")
        assertEquals(listOf(LyricLine(null, "Primera"), LyricLine(null, "Segunda")), lines)
    }

    @Test fun ignoresOversizedOrBinaryFiles() {
        assertTrue(parseLyrics("x".repeat(256 * 1024 + 1)).isEmpty())
        assertTrue(parseLyrics("\u0000archivo").isEmpty())
        assertTrue(parseLyrics(" \n").isEmpty())
    }
}
