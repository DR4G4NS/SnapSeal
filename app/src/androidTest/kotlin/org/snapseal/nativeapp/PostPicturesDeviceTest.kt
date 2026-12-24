package org.snapseal.nativeapp

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The controls exercise the real sheet and pager. Non-network covers keep
 * this UI test independent from a CDN, network permissions and user files. */
@RunWith(AndroidJUnit4::class)
class PostPicturesDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val page = "https://www.instagram.com/p/Film_10/"
    private val images = listOf(2, 4).map { Clip(page, "Prueba", "Autor", "test:$it", itemIndex = it) }
    private val pictures = Media(Clip(page, "Fotos"), emptyList(), emptyList(), photos = images)

    @Test fun mixedPostOpensAGalleryAndReturnsToTheSameSelectedVideo() {
        val queue = inst.targetContext.app.queue.items.value.map { it.id }
        val post = pictures.copy(clip = Clip(page, "Vídeo elegido", itemIndex = 1),
            formats = listOf(Format("720p · MP4", "video", false)))
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                a.choose(page, ready = post)
                a.press(a.uiText("Fotos de la publicación"))
                assertNotNull(a.controlNamed(a.uiText("Cerrar fotos")))
                a.press(a.uiText("Seleccionar todo"))
                assertNotNull(a.controlNamed(a.uiFormat("Descargar ({0})", "2")))
                a.press(a.uiText("Ver foto"))
                assertNotNull(a.controlNamed(a.uiText("Foto siguiente")))
                a.back()
                a.press(a.uiText("Cerrar fotos"))
                assertNotNull(a.controlNamed("Vídeo elegido"))
                assertNotNull(a.controlNamed("720p · MP4"))
                a.back()
            }
        }
        assertEquals(queue, inst.targetContext.app.queue.items.value.map { it.id })
    }

    @Test fun imagesAloneGoToTheGalleryAndClosingItDismissesThePendingSheet() {
        val response = CompletableDeferred<Media>()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a -> a.choose(page, false, null, 0) { _, _, _ -> response.await() } }
            response.complete(pictures)
            inst.waitForIdleSync()
            s.onActivity { a ->
                a.press(a.uiText("Cerrar fotos"))
                assertNull(a.controlNamed(a.uiText("Cerrar panel")))
                assertNull(a.controlNamed(a.uiText("Buscando formatos…")))
                assertNull(a.controlNamed(a.uiText("Cerrar fotos")))
            }
        }
    }

    @Test fun laterPublicationCannotDismissANewerDialog() {
        val response = CompletableDeferred<Media>()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                a.choose(page, false, null, 0) { _, _, _ -> response.await() }
                a.sheet(a.label("Otra pantalla"))
            }
            response.complete(pictures)
            inst.waitForIdleSync()
            s.onActivity { a ->
                assertNotNull(a.controlNamed("Otra pantalla"))
                a.back()
                a.press(a.uiText("Fotos de la publicación"))
                a.press(a.uiText("Cerrar fotos"))
                a.back()
            }
        }
    }
}
