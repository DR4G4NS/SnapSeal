package org.snapseal.nativeapp

import androidx.media3.common.PlaybackException
import org.junit.Assert.*
import org.junit.Test

class PlayerTracksTest {
    private val speech = PlayerTrackKey("a1", "es", "Principal", 1)
    private val extra = PlayerTrackKey("a2", "es", "Comentario", 8)

    @Test fun trackRestorationDoesNotCrossLanguageOrRole() {
        val translated = extra.copy(language = "fr")
        val anotherRole = extra.copy(roles = 16)
        val otherLabel = extra.copy(label = "Doblaje")
        assertNull(extra.find(listOf(speech, translated, anotherRole, otherLabel)) { it })
        val changedId = extra.copy(id = "b2")
        assertSame(changedId, extra.find(listOf(speech, changedId)) { it })
        assertSame(extra, extra.find(listOf(changedId, extra)) { it })
        assertNull(extra.find(listOf(changedId, changedId.copy(id = "c1"))) { it })
    }

    @Test fun unlabelledTextNeedsAnExactAndUnambiguousMatch() {
        val unknown = PlayerTrackKey("text", null, null, 0)
        assertNull(unknown.find(listOf(unknown.copy(id = "changed"))) { it })
        assertNull(unknown.find(listOf(unknown, unknown.copy())) { it })
        assertSame(unknown, unknown.find(listOf(unknown)) { it })
    }

    @Test fun turningSubtitlesOffKeepsTheLastChoiceUntilAnEntryChange() {
        val memory = PlayerTracks()
        memory.chooseText(speech, null)
        assertTrue(memory.hasText)
        memory.chooseText(null, speech)
        assertFalse(memory.hasText)
        assertSame(speech, memory.lastEmbedded)
        memory.chooseText(extra, null)
        memory.prepare(audioOnly = true)
        assertSame(extra, memory.lastEmbedded)
        memory.reset()
        assertNull(memory.lastEmbedded)
        assertFalse(memory.hasText)
    }

    @Test fun rejectedRequestsDoNotTryAnotherQualityEvenOnAnAutomaticSelection() {
        val http = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        for (status in listOf(401, 403, 429, 451)) assertTrue(terminalPlayback(http, status))
        assertTrue(terminalPlayback(PlaybackException.ERROR_CODE_AUTHENTICATION_EXPIRED, null))
        assertTrue(terminalPlayback(PlaybackException.ERROR_CODE_NOT_AVAILABLE_IN_REGION, null))
        assertTrue(terminalPlayback(PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR, null))
        assertFalse(terminalPlayback(http, 503))
        assertFalse(terminalPlayback(http, 404))
        assertFalse(terminalPlayback(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null))
    }
}
