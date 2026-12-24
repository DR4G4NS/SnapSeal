package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class BatchNamingTest {
    @Test fun publicNamesAreCleanAndBounded() {
        assertEquals("Flor de prueba", resolvedFileTitle(""""Flor /: de\n prueba""""))
        assertEquals(70, resolvedFileTitle("\"" + "ñ".repeat(130) + "\"")?.length)
        for (invalid in listOf("\"\"", "\"NA\"", "null", "42", "{}", "\"https://example.org/file\""))
            assertNull(resolvedFileTitle(invalid))
        assertEquals("YouTube · YE7VzlLtp-4", suggestedName("https://www.youtube.com/watch?v=YE7VzlLtp-4"))
        assertEquals("flower", suggestedName("https://example.org/flower.mp4"))
    }

    @Test fun onlyMatchingAutomaticSourceKeepsDuplicateFlagAfterTitleResolution() {
        val source = "https://example.org/flower.mp4"
        val clip = Clip(source, "flower", automaticName = true)
        val option = batchFormats(true).first { it.label == "Hasta 720p" }
        val row = Transfer("500e1ee6-fb4f-42dd-b056-8f363f661cde", "Public title", source, option,
            Stage.DONE, uri = "content://media/test", automaticName = true)
        assertTrue(Transfer.decode(row.encode()).matchesDownload(clip, option, ""))
        assertFalse(row.matchesDownload(clip.copy(automaticName = false), option, ""))
        assertFalse(row.matchesDownload(clip.copy(url = "https://example.org/second.mp4"), option, ""))
        assertFalse(row.copy(privateDownload = true).matchesDownload(clip, option, ""))
        assertFalse(row.copy(url = "").matchesDownload(clip, option, ""))
    }
}
