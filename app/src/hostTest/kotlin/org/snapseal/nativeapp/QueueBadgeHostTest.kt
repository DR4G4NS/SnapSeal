package org.snapseal.nativeapp

import android.content.Context
import android.widget.TextView
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Robolectric's disposable application. Do not run against device preferences. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class QueueBadgeHostTest {
    private fun MainActivity.awaitBadge(count: Int): TextView {
        val caption = uiFormat("{0} descargas nuevas", count.toString())
        repeat(200) {
            render()
            window.decorView.nodes().filterIsInstance<TextView>()
                .singleOrNull { it.contentDescription == caption }?.let { return it }
            Thread.sleep(10)
        }
        error("Missing unread badge")
    }

    @Test fun coldActivityReceivesUnreadRowsWithoutOpeningTheLibrary() {
        val process = RuntimeEnvironment.getApplication().app
        val rows = startupRows(17)
        val prefs = process.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putString("items", JSONArray(rows.map { it.encode() }).toString()).commit())
        assertNull(process.loadedQueue)
        testScreen {
            val badge = awaitBadge(3)
            assertEquals("3", badge.text.toString())
            val queue = checkNotNull(process.loadedQueue)
            assertSame(queue, app.queue)
            assertEquals(rows, queue.items.value)
            assertFalse(files.created)
            select(0)
            assertSame(badge, awaitBadge(3))
            queue.markOpened()
            render()
            assertFalse(badge.isShown)
            assertEquals(0, queue.unread.value)
            assertFalse(files.created)
        }
    }
}
