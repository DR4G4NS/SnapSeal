package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** No clipboard, history or network access. Captures what each of the three controls would open. */
@RunWith(AndroidJUnit4::class)
class HomeSuggestionDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val scenario get() = activity.scenario
    private lateinit var bar: HomeSearchBar
    private val events = ArrayList<String>()
    private val prompt get() = bar.view.getChildAt(1) as TextView
    private val button get() = bar.view.getChildAt(2)
    private var motion = true

    private fun open(topics: List<String>) {
        scenario.onActivity { a ->
            bar = HomeSearchBar(a, topics, edit = { events.add("edit") }, submit = { events.add(it) },
                paste = { events.add("paste") }, motionAllowed = { motion })
            a.push(a.column().apply { put(bar.view, full, 56, top = 12, left = 24, right = 24) })
            bar.active = true
        }
        waitFor("visible search field") { a ->
            a.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && a.canFinishAction(bar.view) &&
                bar.view.hasWindowFocus() && prompt.width > 0 && !bar.view.isLayoutRequested
        }
    }

    private fun waitFor(label: String, ready: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            scenario.onActivity { a -> done = ready(a) }
            if (done) return
            SystemClock.sleep(32)
        }
        scenario.onActivity { fail("$label (prompt=${prompt.text}, active=${bar.active}, events=$events)") }
    }

    @Test fun defaultHintFallsBackToEditorAndPasteStaysSeparate() {
        open(listOf("", "   "))
        scenario.onActivity { a ->
            bar.advance()
            assertEquals(a.uiText("Buscar o pegar enlace"), prompt.text.toString())
            assertEquals(a.uiText("Iniciar búsqueda"), button.contentDescription)
            assertTrue(prompt.performClick())
            assertTrue(button.performClick())
            assertTrue(bar.view.getChildAt(0).performClick())
            assertEquals(listOf("edit", "edit", "paste"), events)
        }
    }

    @Test fun scheduledLocalTopicIsExactlyWhatTheButtonSubmits() {
        open(listOf("  ", "X".repeat(250), "Rock", "Rock", "Jazz"))
        scenario.onActivity { a ->
            assertEquals(a.uiText("Buscar o pegar enlace"), prompt.text.toString())
            assertTrue(events.isEmpty())
        }
        waitFor("first scheduled suggestion") { a -> prompt.text.toString() == a.uiText("Rock") }
        scenario.onActivity { a ->
            assertTrue(events.isEmpty())
            val topic = prompt.text.toString()
            assertEquals(a.uiFormat("Buscar «{0}» en YouTube", topic), button.contentDescription)
            assertEquals(a.uiText("Buscar o pegar enlace"), prompt.contentDescription)
            assertTrue(prompt.performClick())
            assertTrue(button.performClick())
            assertTrue(bar.view.getChildAt(0).performClick())
            bar.advance()
            assertEquals(a.uiText("Jazz"), prompt.text.toString())
            assertTrue(button.performClick())
            assertEquals(listOf("edit", topic, "paste", a.uiText("Jazz")), events)
        }
    }

    @Test fun rotationStopsWhenCoveredInactiveHiddenOrMotionDisabled() {
        motion = false
        open(listOf("Rock", "Pop"))
        scenario.onActivity { a ->
            bar.advance()
            motion = true
            bar.active = false
            bar.advance()
            bar.active = true
            bar.view.visibility = View.INVISIBLE
            bar.advance()
            bar.view.visibility = View.VISIBLE
            a.push(a.column())
            bar.advance()
            assertEquals(a.uiText("Buscar o pegar enlace"), prompt.text.toString())
            a.back()
            bar.advance()
            assertEquals(a.uiText("Rock"), prompt.text.toString())
            a.back()
            assertFalse(bar.view.isAttachedToWindow)
            bar.advance()
            assertEquals(a.uiText("Rock"), prompt.text.toString())
            assertTrue(events.isEmpty())
        }
    }

    @Test fun touchExplorationAndNarrowWindowsNeverSubmitAnInvisibleSuggestion() {
        open(listOf("Rock", "Pop"))
        scenario.onActivity { a ->
            // Invoke only this control's listener. Do not change system accessibility settings.
            bar.onTouchExplorationStateChanged(true)
            bar.advance()
            assertEquals(a.uiText("Buscar o pegar enlace"), prompt.text.toString())
            bar.onTouchExplorationStateChanged(false)
            bar.advance()
            assertEquals(a.uiText("Rock"), prompt.text.toString())
            prompt.layoutParams = LinearLayout.LayoutParams(1, full)
        }
        waitFor("no clipped topic") { a ->
            prompt.width == 1 && prompt.text.toString() == a.uiText("Buscar o pegar enlace")
        }
        scenario.onActivity { a ->
            bar.advance()
            assertEquals(a.uiText("Iniciar búsqueda"), button.contentDescription)
            assertTrue(button.performClick())
            assertEquals(listOf("edit"), events)
            prompt.layoutParams = LinearLayout.LayoutParams(0, full, 1f)
        }
        waitFor("restored width") { prompt.width > 1 }
        scenario.onActivity { a ->
            bar.advance()
            assertEquals(a.uiText("Pop"), prompt.text.toString())
        }
    }

    @Test fun pressingTheButtonFreezesTheVisibleQuery() {
        open(listOf("Rock", "Pop"))
        scenario.onActivity { a ->
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val e = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    button.x + button.width / 2f, button.y + button.height / 2f, 0)
                try { bar.view.dispatchTouchEvent(e) } finally { e.recycle() }
            }
            bar.advance()
            assertEquals(300L, prompt.animation?.duration)
            touch(MotionEvent.ACTION_DOWN)
            assertNull(prompt.animation)
            bar.advance()
            assertEquals(a.uiText("Rock"), prompt.text.toString())
            touch(MotionEvent.ACTION_CANCEL)
            bar.advance()
            assertEquals(a.uiText("Pop"), prompt.text.toString())
            assertTrue(events.isEmpty())
        }
    }
}
