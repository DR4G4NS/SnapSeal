package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class LyricsCatalogTest {
    @Test fun noPrivateSourceOrPathInLyricsSearch() {
        val movie = Clip("https://example.org/track", "Example")
        assertFalse(PlayEntry(clip = movie, recordHistory = false).canLookUpLyrics())
        assertFalse(PlayEntry(clip = movie.copy(live = true)).canLookUpLyrics())
        assertFalse(PlayEntry(local = Transfer("a", "hidden", "", Format("", "", true),
            privateDownload = true)).canLookUpLyrics())
        assertTrue(PlayEntry(clip = movie).canLookUpLyrics())
        for (bad in listOf("content://hidden/a", "/private/path/file.mp3", "user@example.org",
            "c:\\Music\\folder", "Título\nLínea", "https://example.org/song", "x".repeat(181)))
            assertNull(lyricQuery(bad))
        assertEquals("Tú & yo", lyricQuery(" Tú & yo "))
    }

    @Test fun matchingDurationComesFirstAndThenSynchronization() {
        val response = """[
            {"id":1,"trackName":"Not available"},
            {"id":2,"trackName":"Extended","duration":331,"hasSyncedLyrics":true},
            {"id":3,"trackName":"Radio","duration":201,"hasPlainLyrics":true},
            {"id":4,"trackName":"Live","duration":202,"hasSyncedLyrics":true,"artistName":"Test"},
            {"id":4,"trackName":"Duplicate","duration":202,"hasSyncedLyrics":true},
            {"id":5,"trackName":"No words","instrumental":true,"hasSyncedLyrics":true}
        ]"""
        assertEquals(listOf(4L, 3L, 2L), lyricResults(response, 200).map { it.id })
        assertEquals(listOf(2L, 4L, 3L), lyricResults(response, 0).map { it.id })
    }

    @Test fun readsOnlyTheChosenRecordAndUsesThePlainTextFallback() {
        val response = """{"id":42,"syncedLyrics":"[00:01.51]Prueba\n[00:02]Dos","plainLyrics":"Uno"}"""
        assertTrue(readLyricRecord(response, 41).isEmpty())
        val result = readLyricRecord(response, 42)
        assertEquals(1510L, result.first().ms)
        assertEquals("Dos", result.last().words)
        val plain = readLyricRecord("""{"id":1,"syncedLyrics":null,"plainLyrics":"Prueba"}""", 1)
        assertEquals(LyricLine(null, "Prueba"), plain.single())
    }
}
