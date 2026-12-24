package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** No network. Simulate two public format tables arriving at different times. */
@RunWith(AndroidJUnit4::class)
class FormatExpansionTest {
    private val url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
    private val queue get() = InstrumentationRegistry.getInstrumentation().targetContext.app.queue
    private fun offer(basic: Boolean): Media {
        val source = if (basic) WATCH_OFFER else ""
        val music = Format("M4A · 128 kbps", "audio", true, 20_000L, pageSource = source)
        val videos = listOf(360, 720, 1080).map {
            Format("${it}p · MP4", (if (basic) "early" else "full") + "$it+audio", false, it * 7100L,
                pageSource = source)
        }
        val extra = if (basic) emptyList() else listOf(Format("WEBM · 92 kbps", "extra", true, 28_000L))
        return Media(Clip(url, "Vídeo de ensayo", pageSource = source), videos + music, emptyList(),
            additional = extra)
    }

    private fun MainActivity.selected(height: Int): Boolean {
        val title = controlNamed(uiFormat("Alta calidad ({0}p)", height.toString())) ?: return false
        return generateSequence(title) { it.parent as? View }.firstOrNull { it is FormatRow }?.isSelected == true
    }

    private fun ActivityScenario<MainActivity>.awaitState(check: MainActivity.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 6000
        var ready = false
        do {
            onActivity { ready = it.check() }
            if (ready) return
            SystemClock.sleep(30)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("El selector no alcanzó el estado solicitado.")
    }

    @Test fun changesDuringRefreshAreRetainedAcrossUpdatesAndBack() {
        val before = queue.items.value
        val release = CompletableDeferred<Unit>()
        val requested = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a ->
                a.chooseWithDetails(url, false, offer(true), 0, false, { _, _, _ -> error("unexpected") }) { _, _ ->
                    requested.incrementAndGet()
                    release.await()
                    offer(false)
                }
                assertEquals(0, requested.get())
                a.press(a.uiText("Más formatos"))
                a.press(a.uiFormat("Alta calidad ({0}p)", "1080"))
                assertTrue(a.selected(1080))
                assertNotNull(a.controlNamed(a.uiText("Buscando más formatos…")))
                assertNull(a.controlNamed("WEBM · 92 kbps"))
            }
            release.complete(Unit)
            screen.awaitState { controlNamed("WEBM · 92 kbps") != null }
            screen.onActivity { a ->
                assertTrue(a.selected(1080))
                assertNull(a.controlNamed(a.uiText("Buscando más formatos…")))
                a.back()
                assertTrue(a.selected(1080))
                a.press(a.uiText("Más formatos"))
                assertNotNull(a.controlNamed("WEBM · 92 kbps"))
                assertEquals(1, requested.get())
            }
        }
        assertEquals(before, queue.items.value)
    }

    @Test fun dismissingOnlyTheFullPageCancelsTheUpgradeAndLeavesTheCompactPicker() {
        val before = queue.items.value
        val waiting = CompletableDeferred<Unit>()
        val cancelled = AtomicInteger()
        val started = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a ->
                a.chooseWithDetails(url, false, offer(true), 0, false, { _, _, _ -> error("unexpected") }) { _, _ ->
                    started.incrementAndGet()
                    try { waiting.await() } finally { cancelled.incrementAndGet() }
                    offer(false)
                }
                a.press(a.uiText("Más formatos"))
            }
            screen.awaitState { started.get() == 1 }
            screen.onActivity { it.back() }
            screen.awaitState { cancelled.get() == 1 && controlNamed(uiText("Descargar vídeo como")) != null }
            waiting.complete(Unit)
            screen.onActivity { a ->
                assertNull(a.controlNamed("WEBM · 92 kbps"))
                assertNull(a.controlNamed(a.uiText("Buscando más formatos…")))
            }
        }
        assertEquals(before, queue.items.value)
    }

    @Test fun missingQualityRequiresAnExplicitReselectionWithoutRepeatingTheRequest() {
        val before = queue.items.value
        val release = CompletableDeferred<Unit>()
        val requested = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a ->
                a.chooseWithDetails(url, false, offer(true), 0, false, { _, _, _ -> error("unexpected") }) { _, _ ->
                    requested.incrementAndGet()
                    release.await()
                    val smaller = offer(false)
                    smaller.copy(formats = smaller.formats.filterNot { it.label.startsWith("1080") })
                }
                a.press(a.uiText("Más formatos"))
                a.press(a.uiFormat("Alta calidad ({0}p)", "1080"))
            }
            release.complete(Unit)
            val prompt = "Ver lista completa y volver a elegir"
            screen.awaitState { controlNamed(uiText(prompt)) != null }
            screen.onActivity { a ->
                assertTrue(a.selected(1080))
                assertNull(a.controlNamed("WEBM · 92 kbps"))
                assertTrue(checkNotNull(a.controlNamed(a.uiText("Descargar"))).isEnabled)
                a.press(a.uiText(prompt))
                assertNotNull(a.controlNamed("WEBM · 92 kbps"))
                assertFalse(a.selected(720))
                assertFalse(checkNotNull(a.controlNamed(a.uiText("Descargar"))).isEnabled)
                a.press(a.uiFormat("Alta calidad ({0}p)", "720"))
                assertTrue(a.selected(720))
                assertTrue(checkNotNull(a.controlNamed(a.uiText("Descargar"))).isEnabled)
                assertEquals(1, requested.get())
            }
        }
        assertEquals(before, queue.items.value)
    }

    @Test fun terminalResponseDisablesBothPagesAndNeverLeavesASpinner() {
        val before = queue.items.value
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a ->
                a.chooseWithDetails(url, false, offer(true), 0, false, { _, _, _ -> error("unexpected") }) { _, _ ->
                    throw NativeHttpError(403)
                }
                a.press(a.uiText("Más formatos"))
            }
            screen.awaitState { controlNamed(uiText("Buscando más formatos…")) == null }
            screen.onActivity { a ->
                repeat(2) { index ->
                    if (index == 1) a.back()
                    assertFalse(checkNotNull(a.controlNamed(a.uiText("Descargar"))).isEnabled)
                    assertNull(a.controlNamed(a.uiText("Volver a buscar formatos")))
                    assertNull(a.controlNamed(a.uiText("Buscando más formatos…")))
                    assertFalse(a.selected(720))
                }
            }
        }
        assertEquals(before, queue.items.value)
    }

    @Test fun anInitialRefusalOrOfficialPlayerShowsAnExitWithoutSubmittingAnotherRequest() {
        val before = queue.items.value
        for (cause in listOf(NativeHttpError(403), PublicPlayers(listOf("https://video.example.org/watch")),
            YouTubeAccessDenied(YouTubeRestriction.LOGIN), adapterFailure("HTTP Error 429"))) {
            val calls = AtomicInteger()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { a ->
                    a.chooseWithDetails(url, false, null, 0, false, { _, _, _ ->
                        calls.incrementAndGet()
                        throw cause
                    }) { _, _ -> error("Unexpected expansion") }
                }
                screen.awaitState { controlNamed(uiText("Editar enlace")) != null }
                screen.onActivity { a ->
                    assertNotNull(a.controlNamed(a.uiText(cause.userMessage())))
                    assertNull(a.controlNamed(a.getString(R.string.retry)))
                    assertNull(a.controlNamed(a.uiText("Añadir a la cola")))
                    if (cause is PublicPlayers) assertNotNull(a.controlNamed(a.uiText("Abrir reproductor oficial")))
                    a.press(a.uiText("Cerrar"))
                }
                screen.awaitState { controlNamed(uiText("Editar enlace")) == null }
            }
            assertEquals(1, calls.get())
            assertEquals(before, queue.items.value)
        }
    }

    @Test fun aTransientErrorCanBeRetriedWithoutDroppingTheSelection() {
        val before = queue.items.value
        val requested = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a ->
                a.chooseWithDetails(url, false, offer(true), 0, false, { _, _, _ -> error("unexpected") }) { _, _ ->
                    if (requested.incrementAndGet() == 1) throw java.io.IOException()
                    offer(false)
                }
                a.press(a.uiText("Más formatos"))
            }
            screen.awaitState { controlNamed(uiText("Volver a buscar formatos")) != null }
            screen.onActivity { a ->
                a.press(a.uiFormat("Alta calidad ({0}p)", "1080"))
                assertTrue(checkNotNull(a.controlNamed(a.uiText("Descargar"))).isEnabled)
                a.press(a.uiText("Volver a buscar formatos"))
            }
            screen.awaitState { controlNamed("WEBM · 92 kbps") != null }
            screen.onActivity { a ->
                assertTrue(a.selected(1080))
                assertEquals(2, requested.get())
            }
        }
        assertEquals(before, queue.items.value)
    }
}
