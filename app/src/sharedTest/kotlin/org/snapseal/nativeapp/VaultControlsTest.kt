package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the production controls with detached views and no keys, files,
 * sessions or Android playback. Runs on the JVM and the device.
 */
@RunWith(AndroidJUnit4::class)
class VaultControlsTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private fun View.drawPanel(widthDp: Int = 360, heightDp: Int = 740) {
        val w = context.dp(widthDp)
        val h = context.dp(heightDp)
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun View.control(label: String): View? {
        if (visibility != View.VISIBLE) return null
        if (contentDescription == label || this is TextView && text.toString() == label) return this
        if (this is ViewGroup) for (i in 0 until childCount)
            getChildAt(i).control(label)?.let { return it }
        return null
    }

    private fun View.clickLabel(label: String) {
        var item = checkNotNull(control(label)) { "Missing control $label" }
        while (!item.isClickable) item = item.parent as View
        assertTrue(item.performClick())
    }

    private fun View.swipe(dx: Int, dy: Int, duration: Long = 420, cancel: Boolean = false,
                           dragging: () -> Unit = {}) {
        val start = SystemClock.uptimeMillis()
        fun send(type: Int, offset: Long, x: Int, y: Int) {
            val event = MotionEvent.obtain(start, start + offset, type,
                context.dp(24) + x * resources.displayMetrics.density,
                context.dp(8) + y * resources.displayMetrics.density, 0)
            try { assertTrue(dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0L, 0, 0)
        send(MotionEvent.ACTION_MOVE, duration / 2, dx, dy)
        dragging()
        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, duration, dx, dy)
    }

    @Test fun trayFollowsTheFingerAndCancelsOrCompletesInEitherDirection() {
        activity.scenario.onActivity { screen ->
            val list = View(screen)
            var played = false
            var located = false
            lateinit var tray: VaultTray
            tray = VaultTray(screen, false, open = {
                tray.show(list, locate = { located = true }) { played = true }
            }, close = { tray.clear() })
            val panel = FrameLayout(screen).apply {
                place(tray.trigger, full, 60, Gravity.BOTTOM)
                place(tray.view)
                drawPanel()
            }
            val trigger = tray.trigger
            trigger.swipe(70, -40)
            assertEquals(View.GONE, tray.view.visibility)
            trigger.swipe(2, -28)
            assertEquals(View.GONE, tray.view.visibility)
            trigger.swipe(0, -100, cancel = true) {
                assertTrue((list.parent as View).translationY > 0f)
            }
            assertNull(list.parent)
            assertEquals(View.GONE, tray.view.visibility)
            trigger.swipe(1, -88)
            panel.drawPanel()
            assertEquals(View.VISIBLE, tray.view.visibility)
            tray.view.clickLabel(screen.uiText("Ir al archivo en reproducción"))
            tray.view.clickLabel(screen.uiText("Reproducir todo"))
            assertTrue(played && located)
            val header = checkNotNull(tray.view.control(screen.uiText("Cerrar cola")))
            header.swipe(0, 66, cancel = true)
            assertEquals(View.VISIBLE, tray.view.visibility)
            header.swipe(0, 66)
            assertNull(list.parent)
            assertEquals(View.GONE, tray.view.visibility)
            trigger.swipe(0, -25, duration = 150)
            assertEquals(View.VISIBLE, tray.view.visibility)
            tray.clear()
        }
    }

    @Test fun videoQueueCanBeOpenedAndDismissedWithoutDragging() {
        activity.scenario.onActivity { screen ->
            val list = View(screen)
            var listened = false
            lateinit var tray: VaultTray
            tray = VaultTray(screen, true, open = {
                tray.show(list, locate = {}) { listened = true }
            }, close = { tray.clear() })
            assertTrue(tray.trigger.performAccessibilityAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND.id, null))
            tray.view.drawPanel(320, 560)
            tray.view.clickLabel(screen.uiText("Escuchar"))
            assertTrue(listened)
            val header = checkNotNull(tray.view.control(screen.uiText("Cerrar cola")))
            assertTrue(header.performAccessibilityAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE.id, null))
            assertNull(list.parent)
            assertTrue(tray.trigger.performClick())
            tray.view.clickLabel(screen.uiText("Cerrar"))
            assertEquals(View.GONE, tray.view.visibility)
        }
    }

    @Test fun speedMenuUsesOnlyItsOwnSecureParentAndClearsEveryRow() {
        activity.scenario.onActivity { screen ->
            var selected: VaultRate? = null
            lateinit var picker: VaultSpeed
            picker = VaultSpeed(screen, select = {
                selected = it
                picker.clear()
            }, dismiss = { picker.clear() })
            val root = FrameLayout(screen).apply { place(picker.view) }
            picker.show(VaultRate.ONE_AND_HALF)
            root.drawPanel(640, 320)
            for (rate in VaultRate.entries) {
                val item = checkNotNull(root.control(rate.label(screen.uiLanguage)))
                assertEquals(rate == VaultRate.ONE_AND_HALF, (item.parent as View).isSelected)
            }
            root.clickLabel(VaultRate.HALF.label(screen.uiLanguage))
            assertEquals(VaultRate.HALF, selected)
            assertEquals(View.GONE, picker.view.visibility)
            assertEquals(0, picker.view.childCount)
            picker.show(VaultRate.HALF)
            root.drawPanel()
            root.clickLabel(screen.uiText("Cerrar"))
            assertEquals(VaultRate.HALF, selected)
            assertFalse(picker.view.isShown)
            assertEquals(0, picker.view.childCount)
        }
    }
}
