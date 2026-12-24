package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerLanguageTest {
    @Test fun exactTagWinsBeforeRegionFallback() {
        val languages = listOf("en-orig", "es-419", "ES_mx", "es", "ja")
        assertEquals("es", languages.forPlaybackLanguage("es") { it })
        assertEquals("ES_mx", languages.forPlaybackLanguage("es-MX") { it })
        assertEquals("es-419", languages.forPlaybackLanguage("es-AR") { it })
        assertEquals("en-orig", languages.forPlaybackLanguage("en") { it })
    }

    @Test fun defaultsDoNotForceAnUnrelatedLanguage() {
        val languages = listOf("und", "de", "eng", "es")
        for (tag in listOf(null, "", " ", "und", "fr", "en")) {
            assertNull(languages.forPlaybackLanguage(tag) { it })
        }
    }

    @Test fun prefersPublishedCaptionsToAutomaticOnes() {
        val manual = Subtitle("pt-BR", "Português", "https://example.org/manual")
        val auto = Subtitle("pt", "Português", "https://example.org/auto", true)
        val english = Subtitle("en", "English", "https://example.org/en", true)
        val captions = listOf(auto, manual, english)
        assertEquals(manual, captions.preferredCaption("pt"))
        assertEquals(english, captions.preferredCaption("en"))
        assertNull(captions.preferredCaption("es"))
    }
}
