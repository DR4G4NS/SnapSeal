package org.snapseal.nativeapp

import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShortsShelfDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val clips = List(24) {
        Clip("https://www.youtube.com/shorts/${it.toString().padStart(11, '0')}", "Item $it", views = 267)
    }

    @Test fun horizontalCardsLoadOnlyNearbyControlsAndKeepPositions() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var played = -1
            var chosen: Clip? = null
            var menu: Clip? = null
            lateinit var strip: HorizontalScrollView
            fun card(position: Int): View =
                (strip.match { it is TextView && it.text == clips[position].title }?.parent as? View)
                    ?: error("Missing card $position")
            scenario.onActivity { a ->
                val shelf = a.shelfContent(clips, { played = it }, { chosen = it }, { menu = it })
                a.push(shelf)
                strip = shelf.match { it is HorizontalScrollView } as HorizontalScrollView
            }
            inst.waitForIdleSync()
            scenario.onActivity { a ->
                assertEquals(a.dp(120), card(0).width)
                assertTrue(card(0).height > a.dp(180))
                assertNotNull(strip.match { it is TextView && it.text == a.displayViews(267) })
                assertNull(strip.match { it is TextView && it.text == clips.last().title })
                card(1).performClick()
                assertEquals(1, played)
                assertTrue(card(0).performLongClick())
                assertEquals(clips[0], menu)
                strip.scrollTo(strip.getChildAt(0).width, 0)
            }
            inst.waitForIdleSync()
            scenario.onActivity { a ->
                val last = card(clips.lastIndex)
                assertTrue(last.getGlobalVisibleRect(android.graphics.Rect()))
                val action = last.match { it.contentDescription == a.uiFormat("Descargar {0}", clips.last().title) }
                checkNotNull(action).performClick()
                assertEquals(clips.last(), chosen)
                assertEquals(1, played)
                assertNull(strip.match { it is TextView && it.text == clips.first().title })
                val holders = strip.getChildAt(0) as ViewGroup
                val count = (0 until holders.childCount).count { (holders.getChildAt(it) as ViewGroup).childCount > 0 }
                assertTrue(count <= strip.width / a.dp(128) + 4)
                last.performClick()
                assertEquals(clips.lastIndex, played)
                strip.scrollTo(0, 0)
            }
            inst.waitForIdleSync()
            scenario.onActivity {
                card(0).performClick()
                assertEquals(0, played)
            }
        }
    }
}
