package org.snapseal.nativeapp

import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Detached rows and synthetic URIs. No content provider or transfer runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class LibraryRowsHostTest {
    private val track = Transfer("synthetic", "Pista", "", Format("WAV", "local", true), Stage.DONE,
        progress = 100, size = 88_244L, uri = "content://fixture/wave", extension = "wav")

    private fun View.measureRow() {
        measure(View.MeasureSpec.makeMeasureSpec(context.dp(360), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun View.captions() = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()

    @Test fun aPublicRowReusesItsCoverAndClearsSelectionAndCaptionsOnRebind() = testScreen {
        val movie = track.copy(title = "Vídeo", uri = "content://fixture/video", extension = "mp4",
            format = Format("MP4", "local", false, subtitle = "es"))
        val rows = MediaRows(this, {}, {}, {})
        rows.update(listOf(movie), setOf(movie.uri))
        val first = rows.getView(0, null, rows.list)
        first.measureRow()
        assertEquals(dp(96), first.height)
        assertTrue(first.isActivated)
        assertTrue(first.nodes().any { it.contentDescription == uiText("Subtítulos") })
        val cover = first.nodes().filterIsInstance<LibraryArtwork>().single()
        assertEquals(dp(80), cover.width)
        assertEquals(dp(80), cover.height)
        assertFalse(cover.disc)
        rows.update(listOf(track))
        val other = rows.getView(0, first, rows.list)
        other.measureRow()
        assertSame(first, other)
        assertFalse(other.isActivated)
        assertTrue(cover.disc)
        assertTrue(other.nodes().none { it.contentDescription == uiText("Subtítulos") })
        assertTrue(other.captions().contains(track.title))
        assertFalse(other.captions().contains(movie.title))
        val button = other.nodes().single { it.contentDescription == uiFormat("Opciones de {0}", track.title) }
        assertEquals(dp(48), button.width)
        assertEquals(dp(24), button.width - button.paddingLeft - button.paddingRight)
    }

    @Test fun transferCardRestoresProgressAndRebindingToAPrivateErrorClearsThePublicLabels() = testScreen {
        val transfer = ProgressCard(this, {}, toggle = {})
        val paused = track.copy(stage = Stage.PAUSED, uri = "", progress = 36)
        transfer.bind(paused)
        val card = transfer.view
        card.measureRow()
        assertEquals(dp(96), card.height)
        val bar = card.nodes().filterIsInstance<ProgressBar>().single()
        assertEquals(dp(2), bar.height)
        assertEquals(36, bar.progress)
        assertTrue(card.captions().contains("36%"))
        assertTrue(card.captions().contains(uiText("En pausa")))
        assertTrue(card.nodes().any { it.contentDescription == uiText("Continuar") })
        val failed = paused.copy(stage = Stage.ERROR, privateDownload = true, error = "private-fixture")
        transfer.bind(failed)
        card.measureRow()
        assertTrue(card.captions().contains(uiText("Descarga privada")))
        assertTrue(card.captions().contains(uiText("Error de descarga")))
        assertTrue(card.captions().none { track.title in it || failed.error in it || "36%" in it })
        assertTrue(card.nodes().any { it.contentDescription == uiText("Reintentar") })
        transfer.bind(failed, selected = true)
        assertTrue(card.isActivated)
        assertTrue(card.nodes().none { it.contentDescription == uiText("Reintentar") })
    }
}
