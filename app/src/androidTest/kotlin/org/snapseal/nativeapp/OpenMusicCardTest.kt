package org.snapseal.nativeapp

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Offline cards only. The fixture loader never calls a provider, reads the clipboard or plays audio. */
@RunWith(AndroidJUnit4::class)
class OpenMusicCardTest {
    private val deezer = "https://www.deezer.com/track/57"
    private val spotify = "https://open.spotify.com/track/0123456789ABCDEFabcdef"
    private val shazam = "https://www.shazam.com/song/9072/flower"
    private val widget = "https://widget.deezer.com/widget/dark/track/57"
    private val excerpt = "https://cdnt-preview.dzcdn.net/api/1/1/a/b/c/flower.mp3"

    private fun MainActivity.panel(): View {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return root.getChildAt(root.childCount - 1)
    }

    private fun View.find(test: (View) -> Boolean): View? {
        if (visibility != View.VISIBLE) return null
        if (test(this)) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) getChildAt(index).find(test)?.let { return it }
        }
        return null
    }

    private fun MainActivity.control(name: String) =
        panel().find { it is TextView && it.text.toString() == uiText(name) }

    @Test fun pasteReflectsOnlyCurrentSingleMusicLink() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.paste(initial = spotify)
                val input = checkNotNull(activity.panel().find { it is EditText }) as EditText
                for (url in listOf(spotify, shazam, deezer)) {
                    input.setText(url)
                    assertNotNull(activity.control("Ver ficha"))
                    assertNotNull(activity.control("Fichas musicales"))
                    assertNull(activity.control("Descargar"))
                }
                input.setText("https://www.youtube.com/watch?v=01234567890")
                assertNotNull(activity.control("Descargar"))
                assertNull(activity.control("Ver ficha"))
                input.setText("https://example.org/1\nhttps://example.org/2")
                assertNotNull(activity.control("Descargar 2 enlaces"))
                activity.back()
            }
        }
    }

    @Test fun publicCardOffersAnOptionalPreviewAndVisitsOnlyTheTappedPlayer() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val visits = mutableListOf<String>()
                assertTrue(activity.openMusicCard(deezer, { visits += it }) { origin ->
                    OpenMusicPage(origin, "Flor de prueba", "Banda", 122, widget, excerpt)
                })
                assertTrue(visits.isEmpty())
                assertNotNull(activity.control("Flor de prueba"))
                assertNotNull(activity.control("Escuchar avance"))
                assertNull(activity.control("Detener avance"))
                assertNull(activity.control("Descargar"))
                assertTrue(requireNotNull(activity.control("Abrir reproductor oficial")).performClick())
                assertEquals(listOf(widget), visits)
            }
        }
    }

    @Test fun noAutomaticAlternativeWhenPageIsUnverifiedOrRestricted() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val visits = mutableListOf<String>()
                for (url in listOf(spotify, shazam)) {
                    activity.openMusicCard(url, { visits += it }) {
                        if (it.service == OpenMusicService.SPOTIFY) throw ProtectedMedia()
                        null
                    }
                    assertTrue(visits.isEmpty())
                    assertNull(activity.control("Escuchar avance"))
                    assertNull(activity.control("Descargar"))
                    assertNull(activity.control("Abrir reproductor oficial"))
                    assertNotNull(activity.control("No se pudo verificar esta ficha. Puedes abrirla en el sitio oficial."))
                    activity.back()
                }
                assertFalse(activity.openMusicCard("https://example.org/track/57") { error("No request") })
            }
        }
    }

    @Test fun browserOffersCardsAndPhotosInsteadOfSavingAPreviewAsATrack() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val audio = WebMedia(Clip(excerpt, "Avance de prueba"), audio = true, playing = true)
                val video = WebMedia(Clip("https://example.org/flower.mp4", "Vídeo de prueba"), audio = false)
                val photo = Clip("https://example.org/flower.jpg", "Flor")
                var gestures = 0
                fun display(page: String) {
                    activity.mediaSheet(page, listOf(audio, video), listOf(photo), false,
                        proceed = { gestures++ }, retry = { fail() }, showTip = { fail() })
                }
                for (url in listOf(deezer, spotify, shazam)) {
                    display(url)
                    assertNotNull(activity.control("Ficha musical"))
                    assertNotNull(activity.control("Fotos de la página"))
                    assertNull(activity.control("Formatos de descarga"))
                    assertNull(activity.control("Seleccionar varios"))
                    assertNull(activity.control("Avance de prueba"))
                    assertNull(activity.control("Vídeo de prueba"))
                    var target: View = requireNotNull(activity.control("Ver ficha"))
                    while (!target.isClickable) target = target.parent as View
                    assertTrue(target.performClick())
                }
                assertEquals(3, gestures)
                display("https://example.org/article")
                assertNull(activity.control("Ver ficha"))
                assertNotNull(activity.control("Formatos de descarga"))
                assertNotNull(activity.control("Seleccionar varios"))
                assertNotNull(activity.control("Vídeo de prueba"))
                activity.back()
            }
        }
    }

    @Test fun tidalIsAManualInformationCardWithoutPlaybackOrATransfer() {
        val source = "https://tidal.com/browse/track/57"
        assertNull(siteForUrl(source))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.paste(initial = source)
                assertNotNull(activity.control("Ver ficha"))
                assertNull(activity.control("Descargar"))
                activity.back()
                assertTrue(activity.openMusicCard(source, { fail("No browser visit") }) { origin ->
                    OpenMusicPage(origin, "Flor de prueba", "Banda", 78)
                })
                assertNotNull(activity.control("Tidal"))
                assertNotNull(activity.control("Solo información. Consulta el sitio oficial para ver las opciones disponibles."))
                assertNull(activity.control("Escuchar avance"))
                assertNull(activity.control("Abrir reproductor oficial"))
                assertNull(activity.control("Descargar"))
                activity.back()
            }
        }
    }

    @Test fun closingCardCancelsTheDocumentRead() {
        var cancelled = false
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.openMusicCard(deezer) {
                    try { awaitCancellation() } finally { cancelled = true }
                })
                activity.back()
            }
            scenario.onActivity { assertTrue(cancelled) }
        }
    }
}
