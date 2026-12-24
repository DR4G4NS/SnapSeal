package org.snapseal.nativeapp

import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Detached row with synthetic metadata. Never opens a vault. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class PrivateCheckpointHostTest {
    @Test fun onlyExactLocalWarningsCanReplaceTheGenericPrivateFailure() = testScreen {
        val source = "https://example.invalid/fixture?marker=private"
        val task = Transfer("fixture", "Private fixture", source, Format("", "", false),
            stage = Stage.ERROR, privateDownload = true)
        val card = ProgressCard(this, {}, toggle = {})
        fun checkNotice(message: String, expected: String, lines: Int) {
            card.bind(task.copy(error = message))
            val captions = card.view.nodes().filterIsInstance<TextView>().toList()
            assertTrue(captions.any { it.text.toString() == uiText("Descarga privada") })
            assertTrue(captions.none { source in it.text || task.title in it.text })
            assertEquals(lines, captions.single { it.text.toString() == uiText(expected) }.maxLines)
            assertTrue(card.view.nodes().any { it.contentDescription == uiText("Reintentar") })
        }
        for (notice in listOf(PAUSE_UNPROTECTED, PAUSE_UNREADABLE)) {
            for (language in listOf("en", "pt-BR")) assertNotEquals(notice, translateUi(notice, language))
            checkNotice(notice, notice, 3)
            checkNotice("$notice $source", "Error de descarga", 1)
        }
    }
}
