package org.snapseal.nativeapp

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** No chooser is launched. Pressing the final share action is left to the user. */
@RunWith(AndroidJUnit4::class)
class OnlineShareDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val page = "https://www.youtube.com/watch?v=abcdefghijk"
    private val clip = Clip(page, "Corto")
    private val option = Format("720p · MP4", "hd", false)
    private val pending = Transfer("id-local", "Corto", page, option)
    private val done = pending.copy(stage = Stage.DONE, uri = "content://media/external/video/123", extension = "mp4")

    @Test fun matchingFileRequiresThePublicSourceAndIndexNotJustTheTitle() {
        assertTrue(done.shareableFile)
        assertTrue(done.samePublication(clip.copy(url = "https://youtu.be/abcdefghijk")))
        assertFalse(done.samePublication(clip.copy(itemIndex = 2)))
        assertFalse(done.samePublication(clip.copy(url = "https://example.org/movie")))
        assertFalse(done.samePublication(clip.copy(pageSource = "different-program")))
        assertFalse(done.copy(privateDownload = true).samePublication(clip))
        assertFalse(done.copy(extension = "jpg").samePublication(clip))
        assertFalse(done.copy(url = "").samePublication(clip))
        assertFalse(done.copy(uri = "file:///tmp/test.mp4").shareableFile)
        assertFalse(done.copy(privateDownload = true).shareableFile)
        assertFalse(done.copy(stage = Stage.ERROR).shareableFile)
    }

    @Test fun listAndLiveShareLinksOnlyWithoutResolvingMedia() {
        val before = inst.targetContext.app.queue.items.value
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                for (item in listOf(clip.copy(live = true), clip.copy(playlist = true), clip)) {
                    a.onlineShare(item, false)
                    assertNotNull(a.controlNamed(a.uiText("Compartir enlace")))
                    assertEquals(item == clip, a.controlNamed(a.uiText("Descargar y compartir")) != null)
                    a.back()
                }
            }
        }
        assertEquals(before, inst.targetContext.app.queue.items.value)
    }

    @Test fun waitingOrFailedDownloadCannotBeSharedAndClosingStopsObservation() {
        val records = MutableStateFlow(listOf(pending))
        var opened = false
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { it.shareProgress(pending, { opened = true }, records) }
            fun display(task: Transfer?, text: String) {
                records.value = listOfNotNull(task)
                inst.waitForIdleSync()
                s.onActivity { a -> assertNotNull(text, a.controlNamed(a.uiText(text))) }
            }
            display(pending, "En espera")
            display(pending.copy(stage = Stage.RUNNING, progress = 43), "43%")
            display(pending.copy(stage = Stage.ERROR), "Reintentar")
            display(pending.copy(stage = Stage.PAUSED), "Reanudar")
            display(done.copy(privateDownload = true), "El archivo ya no está disponible.")
            s.onActivity { a -> assertNull(a.controlNamed(a.uiText("Compartir archivo"))) }
            display(done, "Listo para compartir")
            s.onActivity { a ->
                assertNotNull(a.controlNamed(a.uiText("Compartir archivo")))
                a.press(a.uiText("Cerrar"))
            }
            inst.waitForIdleSync()
            assertFalse(opened)
            assertEquals(0, records.subscriptionCount.value)
        }
    }
}
