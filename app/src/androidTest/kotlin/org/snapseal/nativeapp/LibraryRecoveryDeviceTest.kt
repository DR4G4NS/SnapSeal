package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Only synthetic records. A local callback replaces the selector, and no real download,
 * device preference, clipboard or filesystem grant is inspected or changed. */
@RunWith(AndroidJUnit4::class)
class LibraryRecoveryDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val scenario get() = activity.scenario
    private var permitted = true
    private var encoded = ""
    private val store = DeletedSourceStore({ permitted }, { encoded }, { encoded = it })
    private val calls = ArrayList<DeletedSource>()
    private val batches = ArrayList<List<Clip>>()
    private val url = "https://www.youtube.com/watch?v=aBcDef12_34"
    private val task = Transfer(UUID.randomUUID().toString(), "Local name", url,
        Format("mp4", "test", false, playlistIndex = 3),
        stage = Stage.DONE, uri = "content://example.invalid/downloads/123")
    private fun source(index: Int = 3) = DeletedSource(UUID.randomUUID().toString(), url, index)

    private fun waitFor(label: String, ready: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 6_000
        while (SystemClock.elapsedRealtime() < end) {
            var done = false
            scenario.onActivity { a -> done = a.hasWindowFocus() && ready(a) }
            if (done) return
            SystemClock.sleep(25)
        }
        fail(label)
    }

    private fun present(records: List<DeletedSource>) {
        store.remember(store.offer(), records)
        scenario.onActivity { a -> a.showDeletedSources(store, batch = { batches.add(it) }) { calls.add(it) } }
        waitFor("first row") { a -> a.window.decorView.match {
            it is TextView && it.isShown && it.text.toString() == url
        } != null }
    }

    private fun MainActivity.dialog(saved: DeletedSource): CheckBox {
        val choice = checkNotNull(recoveryChoice(listOf(task), listOf(task), store))
        libraryConfirm("¿Mover a la Papelera?", "Fixture", "Mover", choice.view) {
            store.remember(choice.permit(), listOf(saved))
        }
        return choice.view.match { it is CheckBox } as CheckBox
    }

    @Test fun explicitConsentAppliesToOneConfirmedActionOnly() {
        val first = source()
        val second = source(4)
        scenario.onActivity { a ->
            val initial = a.dialog(first)
            assertFalse(initial.isChecked)
            assertFalse(initial.isSaveEnabled)
            a.press(a.uiText("Mover"))
            assertTrue(store.entries().isEmpty())
            val cancelled = a.dialog(first)
            cancelled.performClick()
            assertTrue(cancelled.isChecked)
            a.press(a.uiText("Cancelar"))
            assertTrue(store.entries().isEmpty())
            val accepted = a.dialog(first)
            assertFalse(accepted.isChecked)
            // CompoundButton toggles before returning the result of its optional click listener.
            accepted.performClick()
            assertTrue(accepted.isChecked)
            a.press(a.uiText("Mover"))
            assertEquals(listOf(first), store.entries())
            assertFalse(a.dialog(second).isChecked)
            a.press(a.uiText("Mover"))
            assertEquals(listOf(first), store.entries())
        }
    }

    @Test fun currentQueueAndPolicyMustMatchTheProposedFile() {
        scenario.onActivity { a ->
            fun choice(candidate: Transfer, current: List<Transfer> = listOf(candidate)) =
                a.recoveryChoice(listOf(candidate), current, store)
            assertNotNull(choice(task))
            assertNull(choice(task, emptyList()))
            assertNull(choice(task, listOf(task.copy(url = ""))))
            assertNull(choice(task, listOf(task.copy(uri = "content://other/123"))))
            assertNull(choice(task, listOf(task.copy(format = task.format.copy(playlistIndex = 7)))))
            assertNull(choice(task, listOf(task.copy(sealedInput = "private"))))
            assertNull(choice(task.copy(url = "$url&signature=hidden")))
            assertNull(choice(task.copy(privateDownload = true)))
            assertNull(choice(task.copy(url = "https://example.invalid/file.mp4")))
            assertNull(choice(task.copy(stage = Stage.PAUSED)))
            assertNull(choice(task.copy(url = "https://www.xvideos.com/video12345/example")))
            val pending = a.dialog(source())
            pending.performClick()
            permitted = false
            store.clear()
            assertNull(choice(task))
            permitted = true
            a.press(a.uiText("Mover"))
            assertTrue(store.entries().isEmpty())
            assertEquals("", encoded)
        }
    }

    @Test fun openingHistoryDoesNotOpenTheSelectorUntilAnExplicitTap() {
        val record = source()
        present(listOf(record))
        scenario.onActivity { a ->
            assertTrue(calls.isEmpty())
            assertNull(a.controlNamed(task.title))
            val selector = checkNotNull(a.controlNamed(a.uiText("Descargar de nuevo")))
            a.push(a.column())
            assertTrue(selector.performClick())
            assertTrue(calls.isEmpty())
            a.back()
            assertTrue(selector.performClick())
            assertEquals(listOf(record), calls)
            assertEquals(3, calls.single().index)
            store.forget(setOf(record.entry))
            selector.performClick()
            assertEquals(1, calls.size)
        }
        waitFor("restoration removes the link") { a ->
            a.controlNamed(a.uiText("No hay enlaces guardados")) != null && a.controlNamed(url) == null
        }
        assertEquals("", encoded)
    }

    @Test fun individualRemovalAndHistoryClearRequireConfirmation() {
        present(listOf(source(1), source(2)))
        scenario.onActivity { a ->
            a.press(a.uiText("Quitar"))
            a.press(a.uiText("Cancelar"))
            assertEquals(2, store.entries().size)
            a.press(a.uiText("Quitar"))
            a.press(a.uiText("Quitar"))
            assertEquals(1, store.entries().size)
            a.press(a.uiText("Borrar historial"))
            a.press(a.uiText("Cancelar"))
            assertEquals(1, store.entries().size)
            a.press(a.uiText("Borrar historial"))
            a.press(a.uiText("Borrar"))
        }
        waitFor("no sources after clearing") { a ->
            a.controlNamed(a.uiText("No hay enlaces guardados")) != null && a.controlNamed(url) == null
        }
        assertTrue(calls.isEmpty())
        assertEquals("", encoded)
    }

    @Test fun aCheckboxCanOnlyIssueOneGrantEvenOnDuplicateCallbacks() {
        scenario.onActivity { a ->
            val choice = checkNotNull(a.recoveryChoice(listOf(task), listOf(task), store))
            val box = choice.view.match { it is CheckBox } as CheckBox
            box.performClick()
            assertNotNull(choice.permit())
            assertNull(choice.permit())
            val declined = checkNotNull(a.recoveryChoice(listOf(task), listOf(task), store))
            assertNull(declined.permit())
            (declined.view.match { it is CheckBox } as CheckBox).performClick()
            assertNull(declined.permit())
        }
    }

    @Test fun batchReviewPreservesTheChosenPartsAndNeverOpensTheSelectorWhileSelecting() {
        val originals = listOf(source(1), source(2), source(3))
        present(originals)
        scenario.onActivity { a ->
            a.press(a.uiText("Seleccionar varios"))
            a.press(a.uiText("Seleccionar todo"))
            assertTrue(batches.isEmpty())
            assertTrue(calls.isEmpty())
            a.press(a.uiText("Ninguno"))
            assertFalse(checkNotNull(a.controlNamed(a.uiText("Descargar de nuevo"))).isEnabled)
            a.press(a.uiText("Seleccionar todo"))
            a.press(a.uiText("Descargar de nuevo"))
            assertTrue(calls.isEmpty())
            assertEquals(originals.reversed(), store.entries())
            val chosen = batches.single()
            assertEquals(originals.reversed().map { it.page to it.index }, chosen.map { it.identity })
            assertTrue(chosen.all { it.automaticName && it.cover.isEmpty() && it.pageSource.isEmpty() })
            a.back()
            assertNotNull(a.controlNamed(a.uiText("Seleccionar varios")))
        }
    }

    @Test fun selectedRemovalNeedsConfirmationAndTheRemainingRowCanStillBeOpened() {
        val keep = source(1)
        val others = listOf(source(2), source(3))
        present(others + keep)
        scenario.onActivity { a ->
            a.press(a.uiText("Seleccionar varios"))
            a.press(a.uiText("Seleccionar todo"))
        }
        waitFor("selection rows") { a ->
            val title = "youtube.com  ·  " + a.uiFormat("Elemento {0}", "1")
            a.controlNamed(a.uiFormat("Seleccionar {0}", title)) != null
        }
        scenario.onActivity { a ->
            val title = "youtube.com  ·  " + a.uiFormat("Elemento {0}", "1")
            a.press(a.uiFormat("Seleccionar {0}", title))
            a.press(a.uiText("Quitar"))
            a.press(a.uiText("Cancelar"))
            assertEquals(3, store.entries().size)
            a.press(a.uiText("Quitar"))
            a.press(a.uiText("Quitar"))
        }
        waitFor("only the unselected link remains") { a ->
            store.entries() == listOf(keep) && a.controlNamed(a.uiText("Descargar de nuevo")) != null &&
                a.controlNamed(a.uiText("Seleccionar varios")) != null
        }
        scenario.onActivity { a ->
            assertTrue(calls.isEmpty() && batches.isEmpty())
            a.press(a.uiText("Descargar de nuevo"))
            assertEquals(listOf(keep), calls)
        }
    }

    @Test fun disabledPolicyRemovesTheRowsAndRejectsStaleActions() {
        val record = source()
        present(listOf(record))
        scenario.onActivity { a ->
            val previous: View = checkNotNull(a.controlNamed(a.uiText("Descargar de nuevo")))
            permitted = false
            previous.performClick()
            assertTrue(calls.isEmpty())
        }
        waitFor("no links after disabling permission") { a ->
            a.controlNamed(a.uiText("No hay enlaces guardados")) != null && a.controlNamed(url) == null
        }
        assertTrue(store.entries().isEmpty())
        assertEquals("", encoded)
    }
}
