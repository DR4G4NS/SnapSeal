package org.snapseal.nativeapp

import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContentDisplayTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()

    @Test fun visibleArtworkOnlyAndReleaseAfterScrolling() {
        val loads = ConcurrentHashMap.newKeySet<String>()
        val views = mutableListOf<ArtworkView>()
        lateinit var screen: ScrollView
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val rows = activity.column()
                repeat(120) { index ->
                    val image = ArtworkView(activity, "row$index") { source, _ ->
                        loads.add(source)
                        Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                    }
                    views.add(image)
                    rows.put(image, full, 120)
                }
                screen = activity.scroll(rows)
                activity.push(screen)
            }
            waitFor { loads.contains("row0") }
            inst.waitForIdleSync()
            scenario.onActivity {
                assertTrue("Unexpected initial loads: ${loads.size}", loads.size in 1..20)
                assertNotNull(views.first().drawable)
                assertNull(views.last().drawable)
                screen.scrollTo(0, screen.getChildAt(0).height)
            }
            waitFor { loads.contains("row119") }
            inst.waitForIdleSync()
            scenario.onActivity {
                assertNull(views.first().drawable)
                assertNotNull(views.last().drawable)
                assertFalse(loads.contains("row60"))
                screen.scrollTo(0, 0)
            }
            for (step in 1..20) {
                var ready = false
                scenario.onActivity { ready = views.first().drawable != null }
                if (ready) break
                SystemClock.sleep(75)
            }
            scenario.onActivity {
                assertNotNull(views.first().drawable)
                it.pop()
                assertNull(views.first().drawable)
            }
        }
    }

    private fun waitFor(check: () -> Boolean) {
        repeat(40) {
            if (check()) return
            SystemClock.sleep(100)
        }
        assertTrue("Visible cell was never loaded", check())
    }

    @Test fun cachedCommentCanExpandAndCollapseWithoutNetwork() {
        val base = Comment("Canal de prueba", "Mensaje principal", 5, 1, "", "first", creator = true, pinned = true)
        val reply = Comment("Visitante", "Una respuesta pública", 0, 0, "", "second", parent = "first")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.comments(Clip("https://www.youtube.com/watch?v=YE7VzlLtp-4", "Big Buck Bunny"),
                    listOf(base, reply))
            }
            inst.waitForIdleSync()
            scenario.onActivity {
                assertNotNull(it.controlNamed(base.body))
                assertNull(it.controlNamed(reply.body))
                it.press(it.uiText("Ver 1 respuesta"))
                assertNotNull(it.controlNamed(reply.body))
                it.press(it.uiText("Ocultar respuestas"))
                assertNull(it.controlNamed(reply.body))
                it.pop()
            }
        }
    }
}
