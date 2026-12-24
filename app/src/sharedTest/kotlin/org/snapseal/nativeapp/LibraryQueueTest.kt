package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drive the production screen using an isolated queue. The fixture cannot
 * start jobs, touch stored downloads, or alter the device's notifications.
 */
@RunWith(AndroidJUnit4::class)
class LibraryQueueTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private fun task(id: String, state: Stage) = Transfer(id, id, "",
        Format("MP4", "fixture", false), stage = state)

    private fun View.findVisible(match: (View) -> Boolean): View? {
        if (visibility != View.VISIBLE ||
            importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return null
        if (match(this)) return this
        if (this is ViewGroup) for (i in childCount - 1 downTo 0)
            getChildAt(i).findVisible(match)?.let { return it }
        return null
    }

    private fun View.caption(text: String) =
        findVisible { it is TextView && it.text.toString() == text }

    private fun MainActivity.labelled(text: String): View? {
        val translated = uiText(text)
        return window.decorView.findVisible { it.contentDescription == translated }
    }

    private fun MainActivity.rowFor(title: String): View {
        var view = checkNotNull(window.decorView.caption(title)) { "Missing fixture row $title" }
        while (!view.isClickable) view = view.parent as View
        return view
    }

    private fun MainActivity.press(key: String) {
        val button = checkNotNull(labelled(key)) { "Missing control $key" }
        assertTrue(button.isEnabled && button.performClick())
    }

    private fun MainActivity.count(number: Int) =
        window.decorView.caption(getString(R.string.lib_count_selected, number)) != null

    private fun waitFor(test: MainActivity.() -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 6_000L
        var passed = false
        while (!passed && SystemClock.elapsedRealtime() < end) {
            activity.scenario.onActivity { screen -> passed = screen.test() }
            if (!passed) SystemClock.sleep(40)
        }
        assertTrue("The download queue did not reach its expected state", passed)
    }

    @Test fun selectionFollowsIdsAndRechecksCompletedDownloadsAtConfirmation() {
        val a = task("synthetic a", Stage.RUNNING)
        val b = task("synthetic b", Stage.WAITING)
        val secret = task("secret name", Stage.ERROR).copy(privateDownload = true, error = "secret error")
        val finished = task("completed", Stage.DONE).copy(uri = "content://fixture/a")
        val added = task("new job", Stage.RUNNING)
        val feed = MutableStateFlow(listOf(secret, b, finished, a))
        var cancelled = emptySet<String>()
        val actions = LibraryQueueActions(
            pause = { id -> feed.value = feed.value.map { if (it.id == id) it.copy(stage = Stage.PAUSED) else it } },
            resume = { id -> feed.value = feed.value.map { if (it.id == id) it.copy(stage = Stage.WAITING) else it } },
            pauseAll = { feed.value = feed.value.map { if (it.downloading) it.copy(stage = Stage.PAUSED) else it } },
            resumeAll = { feed.value = feed.value.map {
                if (it.stage == Stage.ERROR || it.stage == Stage.PAUSED) it.copy(stage = Stage.WAITING) else it
            } },
            cancel = { ids ->
                cancelled = ids
                feed.value = feed.value.filterNot { it.id in ids }
            }
        )
        lateinit var queue: LibraryQueue
        activity.scenario.onActivity { screen ->
            queue = LibraryQueue(screen, feed = feed, commands = actions)
            queue.refresh()
            assertNotNull(queue.header.caption(a.title))
            assertNotNull(queue.header.caption(screen.getString(R.string.lib_count_downloading, 3)))
            queue.open()
        }
        waitFor { window.decorView.caption(uiText("Descarga privada")) != null }
        activity.scenario.onActivity { screen ->
            val decor = screen.window.decorView
            val list = decor.findVisible { it is ListView } as ListView
            assertEquals(3, list.count)
            assertNotNull(list.getChildAt(0).caption(a.title))
            assertNotNull(list.getChildAt(1).caption(b.title))
            assertTrue(decor.caption(finished.title) == null)
            assertTrue(decor.caption(secret.title) == null && decor.caption(secret.error) == null)
            screen.press("Continuar todo")
        }
        waitFor { labelled("Pausar todo") != null }
        activity.scenario.onActivity { it.press("Pausar todo") }
        waitFor { labelled("Continuar todo") != null }
        activity.scenario.onActivity { screen ->
            assertEquals(3, feed.value.count { it.stage == Stage.PAUSED })
            screen.press("Seleccionar descargas")
            assertTrue(screen.count(0))
            assertFalse(checkNotNull(screen.window.decorView.caption(screen.uiText("Eliminar"))).isEnabled)
            screen.press("Seleccionar todo")
            assertTrue(screen.count(3))
            screen.press("Ninguno")
            assertTrue(screen.count(0))
            screen.back()
            assertNotNull(screen.labelled("Seleccionar descargas"))
            feed.value = listOf(secret, b, finished, a)
        }
        waitFor {
            val list = window.decorView.findVisible { it is ListView } as? ListView
            list?.getChildAt(0)?.caption(a.title) != null
        }
        activity.scenario.onActivity { screen ->
            assertTrue(screen.rowFor(a.title).performLongClick())
            assertTrue(screen.count(1))
            assertNotNull(screen.labelled("Selección parcial"))
            assertTrue(screen.rowFor(b.title).performClick())
            assertTrue(screen.count(2))
            feed.value = listOf(b.copy(stage = Stage.RUNNING), secret, a.copy(stage = Stage.PAUSED), finished)
        }
        waitFor { count(2) && window.decorView.caption(uiText("En pausa")) != null }
        activity.scenario.onActivity { screen ->
            val list = screen.window.decorView.findVisible { it is ListView } as ListView
            assertNotNull(list.getChildAt(0).caption(a.title))
            for (title in listOf(a.title, b.title)) {
                val row = screen.rowFor(title)
                assertTrue(title, row.isActivated)
                val check = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(
                    row.createAccessibilityNodeInfo())
                assertTrue("$title checkable", check.isCheckable)
                assertTrue("$title checked", check.isChecked)
            }
            assertTrue(checkNotNull(screen.window.decorView.caption(screen.uiText("Eliminar"))).performClick())
            // The completed row and a new transfer must both survive the dialog.
            feed.value = listOf(added, b, a.copy(stage = Stage.DONE), secret, finished)
        }
        waitFor { window.decorView.caption(uiText("Cancelar descargas")) != null }
        activity.scenario.onActivity { screen ->
            assertTrue(checkNotNull(screen.window.decorView.caption(screen.uiText("Cancelar descargas"))).performClick())
            assertEquals(setOf(b.id), cancelled)
            assertTrue(feed.value.any { it.id == a.id && it.stage == Stage.DONE })
            assertTrue(feed.value.contains(added))
        }
        waitFor { labelled("Seleccionar descargas") != null && window.decorView.caption(added.title) != null }
        activity.scenario.onActivity { screen ->
            screen.press("Seleccionar descargas")
            screen.rowFor(added.title).performClick()
            assertTrue(screen.count(1))
            feed.value = listOf(secret, added.copy(stage = Stage.DONE))
        }
        waitFor { count(0) && window.decorView.caption(added.title) == null }
        activity.scenario.onActivity { screen ->
            assertFalse(checkNotNull(screen.window.decorView.caption(screen.uiText("Eliminar"))).isEnabled)
            screen.press("Cancelar selección")
            feed.value = listOf(added)
        }
        waitFor { window.decorView.caption(added.title) != null }
        activity.scenario.onActivity { feed.value = listOf(added.copy(stage = Stage.DONE)) }
        waitFor { labelled("Seleccionar descargas") == null && window.decorView.caption(uiText("Descargando")) == null }
        activity.scenario.onActivity { screen ->
            queue.refresh()
            assertEquals(View.GONE, queue.header.visibility)
            queue.open()
            assertNotNull(screen.window.decorView.caption(screen.uiText("La cola está vacía")))
            assertTrue(screen.labelled("Seleccionar descargas") == null)
            screen.back()
        }
    }
}
