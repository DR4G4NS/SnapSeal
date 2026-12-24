package org.snapseal.nativeapp

import android.view.View
import android.widget.EditText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LyricsHostTest {
    private val song = PlayEntry(clip = Clip("https://example.org/track", "Demo"), music = true)
    private class Catalog : LyricsCatalog {
        var query: String? = null
        var choice = 0L
        override suspend fun search(query: String, duration: Int): List<LyricsRecord> {
            this.query = query
            return listOf(LyricsRecord(123, "Track 123", "Test", "", duration, true))
        }
        override suspend fun load(id: Long): List<LyricLine> {
            choice = id
            return listOf(LyricLine(1500, "Test"))
        }
    }

    private fun MainActivity.tapSearch() {
        val views = window.decorView.nodes()
        assertTrue(views.last { it.contentDescription == uiText("Buscar letra") }.performClick())
        render()
    }

    private fun MainActivity.pick() {
        var item: View = textView("Track 123  ·  3:20")
        while (!item.isClickable) item = item.parent as View
        assertTrue(item.performClick())
        render()
    }

    @Test fun typingDoesNotRequestAnyDataAndPickingIsRequired() = testScreen {
        val catalog = Catalog()
        var line: LyricLine? = null
        findLyrics(song, "demo", 200, { true }, catalog) { line = it.single() }
        render()
        val input = window.decorView.nodes().filterIsInstance<EditText>().last()
        input.setText("Public sample")
        assertNull(catalog.query)
        tapSearch()
        assertEquals("Public sample", catalog.query)
        assertEquals(0L, catalog.choice)
        pick()
        assertEquals(123L, catalog.choice)
        assertEquals(LyricLine(1500L, "Test"), line)
    }

    @Test fun changingSongsPreventsApplyingThePreviousResult() = testScreen {
        var sameSong = true
        val catalog = Catalog()
        findLyrics(song, "demo", 200, { sameSong }, catalog) { fail("A stale result replaced the new song") }
        render()
        tapSearch()
        sameSong = false
        pick()
        assertEquals(0L, catalog.choice)
        textView("La canción ha cambiado. Abre la letra de la pista actual.")
    }
}
