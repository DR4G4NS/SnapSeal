package org.snapseal.nativeapp

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchRecyclingDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val scenario get() = activity.scenario

    private fun await(label: String, check: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5000
        var done = false
        while (!done && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { done = check(it) }
            if (!done) SystemClock.sleep(25)
        }
        assertTrue(label, done)
    }

    private fun View.withName(name: String) = match {
        it.contentDescription == name || it is TextView && it.text.toString() == name
    }

    @Test fun compactVideoRebindsIdentityAndMenu() = verifyVideo(false)

    @Test fun largeVideoRebindsIdentityAndMenu() = verifyVideo(true)

    private fun verifyVideo(large: Boolean) {
        val old = Clip("https://example.org/video/fixture", "First", "Alpha",
            channelUrl = "https://www.youtube.com/@FixtureA", seconds = 96, itemIndex = 1)
        val fresh = old.copy(title = "Second", author = "Beta", seconds = 151,
            channelUrl = "https://www.youtube.com/@FixtureB", itemIndex = 2)
        scenario.onActivity { a ->
            val adapter = SearchResultList(a) { listOf(old, fresh) }
            adapter.addVideo(old, large)
            adapter.addVideo(fresh, large)
            val holder = adapter.getView(0, null, adapter.list) as ViewGroup
            val card = holder.getChildAt(0)
            assertNotNull(card.withName(old.title))
            assertNotNull(card.withName(durationText(old.seconds)))
            val changed = adapter.getView(1, holder, adapter.list) as ViewGroup
            assertSame(card, changed.getChildAt(0))
            assertNull(card.withName(old.title))
            assertNull(card.withName(durationText(old.seconds)))
            assertNotNull(card.withName(fresh.title))
            assertNotNull(card.withName(durationText(fresh.seconds)))
            for (label in listOf("Descargar {0}", "Más opciones de {0}")) {
                assertNull(card.withName(a.uiFormat(label, old.title)))
                assertNotNull(card.withName(a.uiFormat(label, fresh.title)))
            }
            if (large) {
                assertNull(card.withName(a.uiFormat("Abrir canal de {0}", old.author)))
                assertNotNull(card.withName(a.uiFormat("Abrir canal de {0}", fresh.author)))
                assertNotNull(card.withName(a.uiFormat("Escuchar {0}", fresh.title)))
            } else {
                assertNull(card.withName(old.author))
                assertNotNull(card.withName(fresh.author))
            }
            a.push(a.column().apply { put(changed) })
            assertTrue(card.performLongClick())
        }
        await("the selected part must match the new clip") { a ->
            val list = a.window.decorView.match { it is ListView && a.canFinishAction(it) } as? ListView
                ?: return@await false
            val second = list.getChildAt(1 - list.firstVisiblePosition) ?: return@await false
            list.getItemAtPosition(1) == fresh && second.withName(a.uiText("Seleccionado")) != null &&
                a.controlNamed(a.getString(R.string.batch_count, 1, 2)) != null
        }
        scenario.onActivity { a ->
            a.press(a.uiText("Cancelar selección"))
            a.back()
        }
    }

    @Test fun delayedBitmapCannotOverwriteTheCurrentCover() {
        val delayed = CompletableDeferred<Bitmap>()
        val blue = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val red = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        blue.eraseColor(android.graphics.Color.BLUE)
        red.eraseColor(android.graphics.Color.RED)
        lateinit var image: ArtworkView
        var started = false
        try {
            scenario.onActivity { a ->
                image = ArtworkView(a, "old") { source, _ ->
                    if (source == "old") {
                        started = true
                        withContext(NonCancellable) { delayed.await() }
                    } else blue
                }
                a.push(a.column().apply { put(image, 120, 120) })
            }
            await("initial cover request") { started }
            scenario.onActivity { image.bindImage("new") }
            await("replacement cover") { (image.drawable as? BitmapDrawable)?.bitmap === blue }
            delayed.complete(red)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                assertSame(blue, (image.drawable as? BitmapDrawable)?.bitmap)
                image.bindImage("")
                assertNull(image.drawable)
                a.pop()
            }
        } finally {
            delayed.cancel()
        }
    }
}
