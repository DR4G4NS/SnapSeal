package org.snapseal.nativeapp

import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Capture the transfer from pending to confirmed UI with a controlled response.
 * Never press a submit button or resolve a real publication. */
@RunWith(AndroidJUnit4::class)
class EarlyQualityDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val url = "https://www.youtube.com/watch?v=abcdefghijk"
    private val estimates = YouTubePreview(800_000, 3_200_000,
        mapOf(144 to 810_000L, 360 to 2_000_000L, 720 to 3_000_000L, 1080 to 5_000_000L))
    private val info = Media(Clip(url, "Complete result"),
        listOf(Format("720p · MP4", "mid", false), Format("1080p · MP4", "hd", false),
            Format("M4A · 128 kbps", "aac", true),
            Format("MP3 · 70 kbps", "audio", true, mp3 = true, bitrate = 70)), emptyList())

    private fun MainActivity.row(name: String): FormatRow {
        val label = checkNotNull(controlNamed(name))
        return generateSequence(label) { it.parent as? View }.filterIsInstance<FormatRow>().first()
    }

    @Test fun expandedEstimateBecomesTheFinalSelectionWithoutDismissingTheScreen() {
        val before = inst.targetContext.app.queue.items.value.map { it.id }
        val result = CompletableDeferred<Media>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var backButton: View
            scenario.onActivity { a ->
                a.choose(url, false, null, 0) { _, _, preview ->
                    checkNotNull(preview)(estimates)
                    result.await()
                }
                a.press(a.uiText("Más formatos"))
                val hd = a.uiFormat("Alta calidad ({0}p)", "1080")
                a.press(hd)
                assertTrue(a.row(hd).isSelected)
                assertNull(a.controlNamed("Complete result"))
                assertNull(a.controlNamed(a.uiFormat("Ultra HD ({0}p)", "2160")))
                a.back()
                assertTrue(a.row(hd).isSelected)
                a.press(a.uiText("Más formatos"))
                backButton = checkNotNull(a.controlNamed(a.uiText("Volver")))
                assertTrue(a.row(hd).isSelected)
            }
            result.complete(info)
            inst.waitForIdleSync()
            scenario.onActivity { a ->
                val hd = a.uiFormat("Alta calidad ({0}p)", "1080")
                assertSame(backButton, a.controlNamed(a.uiText("Volver")))
                assertTrue(a.row(hd).isSelected)
                assertNotNull(a.controlNamed("Complete result"))
                assertTrue(checkNotNull(a.controlNamed(a.uiText("Descargar"))).isEnabled)
                a.back()
                assertTrue(a.row(hd).isSelected)
                a.back()
            }
        }
        assertEquals(before, inst.targetContext.app.queue.items.value.map { it.id })
    }

    @Test fun unavailablePredictionRequiresAnotherExplicitSelection() {
        val result = CompletableDeferred<Media>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                a.choose(url, false, null, 0) { _, _, preview ->
                    checkNotNull(preview)(estimates)
                    result.await()
                }
                a.press(a.uiText("Más formatos"))
                a.press(a.uiFormat("Rápido ({0}p)", "144"))
            }
            result.complete(info)
            inst.waitForIdleSync()
            scenario.onActivity { a ->
                val original = checkNotNull(a.controlNamed(a.uiText("Descargar")))
                assertFalse(original.isEnabled)
                val alternative = a.uiFormat("Alta calidad ({0}p)", "720")
                assertFalse(a.row(alternative).isSelected)
                a.press(alternative)
                assertTrue(original.isEnabled)
                assertTrue(a.row(alternative).isSelected)
                a.back()
                a.back()
            }
        }
    }

    @Test fun aDeniedResponseClosesThePredictionAndLeavesOnlyTheError() {
        val result = CompletableDeferred<Media>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                a.choose(url, false, null, 0) { _, _, preview ->
                    checkNotNull(preview)(estimates)
                    result.await()
                }
                a.press(a.uiText("Más formatos"))
                assertNotNull(a.controlNamed(a.uiFormat("Rápido ({0}p)", "144")))
            }
            result.completeExceptionally(ProtectedMedia())
            inst.waitForIdleSync()
            scenario.onActivity { a ->
                assertNotNull(a.controlNamed(a.uiText("Editar enlace")))
                assertNull(a.controlNamed(a.uiFormat("Rápido ({0}p)", "144")))
                assertNull(a.controlNamed(a.uiText("Añadir a la cola")))
                a.back()
            }
        }
    }
}
