package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.widget.ListView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** No transfer is submitted. The rows contain no remote artwork. */
@RunWith(AndroidJUnit4::class)
class BatchGestureTest {
    private val videos = List(28) {
        Clip("https://example.org/parts/${it / 2}", "Prueba $it", itemIndex = it % 2)
    }

    private fun MainActivity.batchList() =
        window.decorView.match { it is ListView && canFinishAction(it) } as? ListView

    private fun ActivityScenario<MainActivity>.awaitSelected(position: Int) {
        val deadline = SystemClock.elapsedRealtime() + 4_000
        var success = false
        var note = ""
        while (!success && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50)
            onActivity { activity ->
                val list = activity.batchList() ?: return@onActivity
                val row = list.getChildAt(position - list.firstVisiblePosition) ?: return@onActivity
                val selected = row.match { it.contentDescription == activity.uiText("Seleccionado") }
                success = row.top >= 0 && row.bottom <= list.height && selected != null &&
                    list.getItemAtPosition(position) == videos[position]
                note = "${list.firstVisiblePosition}/${list.lastVisiblePosition} ${row.top}–${row.bottom}/${list.height}"
            }
        }
        assertTrue("No quedó visible y marcada la fila $position ($note)", success)
    }

    @Test fun searchPressSelectsOnlyThePressedPartAndLeavesMenuAndDownloadReachable() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val target = videos[19]
            var calls = 0
            val page = videos.take(20).toMutableList()
            lateinit var tile: View
            var queued: List<String> = emptyList()
            scenario.onActivity { activity ->
                queued = activity.app.queue.items.value.map { it.id }
                tile = activity.searchResultRow(target) { calls++; page.toList() }
                activity.push(activity.column().apply { put(tile) })
                page.addAll(videos.drop(20))
                page.add(0, Clip("https://www.youtube.com/@example", "Canal"))
                page.add(0, target.copy(live = true))
                page.add(0, target.copy(playlist = true))
                page.add(target)
                val download = tile.match { it.contentDescription == activity.uiFormat("Descargar {0}", target.title) }
                assertTrue(download?.isClickable == true)
                assertTrue(tile.performLongClick())
                assertEquals(1, calls)
            }
            scenario.awaitSelected(19)
            scenario.onActivity { activity ->
                with(activity) {
                    fun total(value: Int) = assertNotNull(controlNamed(getString(R.string.batch_count, value, videos.size)))
                    total(1)
                    val list = checkNotNull(batchList())
                    assertEquals(videos.size, list.count)
                    assertTrue(checkNotNull(list.getChildAt(19 - list.firstVisiblePosition)).performClick())
                    total(0)
                    assertFalse(checkNotNull(controlNamed(uiText("Añadir a la cola"))).isEnabled)
                    press(uiText("Seleccionar todo"))
                    total(videos.size)
                    press(uiText("Desmarcar todo"))
                    total(0)
                    press(uiText("Cancelar selección"))
                    page.clear()
                    page.addAll(videos)
                    val menu = tile.match { it.contentDescription == uiFormat("Más opciones de {0}", target.title) }
                    assertTrue(checkNotNull(menu).performClick())
                    assertNotNull(controlNamed(uiText("Copiar enlace")))
                    press(uiText("Seleccionar varios"))
                    total(videos.size)
                    press(uiText("Cancelar selección"))
                    assertEquals(queued, app.queue.items.value.map { it.id })
                    pop()
                }
            }
        }
    }

    @Test fun returningToTheFirstRowKeepsTheOnlyChoiceForQualityReview() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val target = 22
            var queued: List<String> = emptyList()
            scenario.onActivity {
                queued = it.app.queue.items.value.map { entry -> entry.id }
                it.batchFromVideo(videos[target], { videos })
            }
            scenario.awaitSelected(target)
            scenario.onActivity { activity ->
                val list = checkNotNull(activity.batchList())
                if (list.firstVisiblePosition > 0) {
                    val button = (list.parent as View).match {
                        it.contentDescription == activity.uiText("Volver al principio")
                    }
                    assertTrue(checkNotNull(button).performClick())
                }
            }
            val deadline = SystemClock.elapsedRealtime() + 4_000
            var atStart = false
            while (!atStart && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(50)
                scenario.onActivity { atStart = it.batchList()?.firstVisiblePosition == 0 }
            }
            assertTrue(atStart)
            scenario.onActivity { activity ->
                with(activity) {
                    assertNotNull(controlNamed(getString(R.string.batch_count, 1, videos.size)))
                    press(uiText("Descargar (1)"))
                    assertNotNull(controlNamed(availableItems(1)))
                    pop()
                    press(uiText("Cancelar selección"))
                    assertEquals(queued, app.queue.items.value.map { it.id })
                }
            }
        }
    }

    @Test fun feedPressUsesTheCurrentPageWhileOrdinaryClickAndFallbackKeepTheirActions() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var menus = 0
            var opens = 0
            var page = videos
            lateinit var tile: View
            val target = videos[4]
            scenario.onActivity { activity ->
                tile = activity.feedCard(target, { page }, { menus++ }, { opens++ })
                activity.push(activity.column().apply { put(tile) })
                assertTrue(tile.performClick())
                assertEquals(1, opens)
                val menu = tile.match { it.contentDescription == activity.uiFormat("Más opciones de {0}", target.title) }
                assertTrue(checkNotNull(menu).performClick())
                assertEquals(1, menus)
                assertTrue(tile.performLongClick())
                assertEquals(1, menus)
            }
            scenario.awaitSelected(4)
            scenario.onActivity { activity ->
                activity.press(activity.uiText("Cancelar selección"))
                page = videos.drop(5)
                assertTrue(tile.performLongClick())
                assertEquals(2, menus)
                assertEquals(1, opens)
                assertNull(activity.batchList())
                activity.pop()
            }
        }
    }
}
