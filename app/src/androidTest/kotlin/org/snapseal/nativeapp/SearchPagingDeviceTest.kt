package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.MotionEvent
import android.widget.ListView
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual ListView and page jobs. Never consults the network or stores queries. */
@RunWith(AndroidJUnit4::class)
class SearchPagingDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val scenario get() = activity.scenario
    private val options = QueryFilters(Category.VIDEO, duration = 1, hd = true)
    private val requests = ArrayList<Int>()

    private fun clip(i: Int) = Clip("https://example.org/media/$i", "Fixture $i", "Example", seconds = 93)
    private fun MainActivity.visibleResults() = window.decorView.match { it is ListView } as? ListView
    private fun MainActivity.results() = checkNotNull(visibleResults()) { "Search list is not visible" }
    private val ListView.rows get() = count - footerViewsCount
    private fun ListView.has(label: String) = match { it is TextView && it.text.toString() == label } != null
    // The deliberately suspended data source leaves an animated footer and
    // a pressed row onscreen. On high-refresh devices the main queue may never
    // become idle between MOVE and UP. Synchronize with each UI event instead.
    private lateinit var host: MainActivity
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before fun captureActivity() {
        scenario.onActivity { host = it }
    }

    private fun onScreen(action: (MainActivity) -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching { action(host) } }
        checkNotNull(result).getOrThrow()
    }

    private fun settle() {
        val frame = CountDownLatch(1)
        onScreen { a ->
            val root = a.window.decorView
            root.postOnAnimation { root.postOnAnimation { frame.countDown() } }
        }
        assertTrue("No frame after the gesture", frame.await(4, TimeUnit.SECONDS))
    }

    private fun waitFor(label: String, check: (MainActivity, ListView) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 6000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            onScreen { a ->
                // A freshly launched activity can be resumed before its decor becomes visible.
                val list = a.visibleResults() ?: return@onScreen
                ready = list.isLaidOut && !list.isLayoutRequested && list.hasWindowFocus() && check(a, list)
            }
            if (ready) return
            SystemClock.sleep(25)
        }
        onScreen { a ->
            val list = checkNotNull(a.visibleResults()) { "$label (list hidden, requests=$requests)" }
            fail("$label (requests=$requests rows=${list.rows} visible=${list.firstVisiblePosition}.." +
                "${list.lastVisiblePosition} focused=${list.hasWindowFocus()})")
        }
    }

    private fun open(allowed: () -> Boolean = { true }, next: suspend (Int) -> List<Clip>) {
        onScreen { a ->
            a.searchScreen("fixture", false, options, true, { query, filters, index ->
                assertEquals("fixture", query)
                requests.add(index)
                if (filters.provider == SearchProvider.SOUNDCLOUD) {
                    if (index == 0) List(80) { clip(it + 500) } else next(index)
                } else {
                    assertEquals(options, filters)
                    if (index == 0) List(80, ::clip) else next(index)
                }
            }, { _, _ -> emptyList() }, { emptyList() }, {}, canAutoLoad = allowed)
        }
        waitFor("initial rows") { _, list -> list.rows == 80 && list.has("Fixture 0") }
    }

    private fun approachEnd() {
        var target = 0
        onScreen { a ->
            val list = a.results()
            target = (list.rows - list.childCount - 1).coerceAtLeast(1)
            list.setSelectionFromTop(target, 0)
        }
        waitFor("near the last rows") { _, list ->
            list.firstVisiblePosition == target && list.lastVisiblePosition >= list.rows - 5
        }
        settle()
    }

    private fun footer(label: String) {
        onScreen { a -> a.results().apply { setSelectionFromTop(count - 1, 0) } }
        waitFor("footer $label") { a, list -> list.has(a.uiText(label)) }
    }

    private fun drag(towardEnd: Boolean = true) {
        val start = SystemClock.uptimeMillis()
        fun touch(action: Int, progress: Float) {
            onScreen { a ->
                val list = a.results()
                val fraction = if (towardEnd) 0.7f - 0.38f * progress else 0.32f + 0.38f * progress
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    list.width * 0.4f, list.height * fraction, 0)
                try { list.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }
        touch(MotionEvent.ACTION_DOWN, 0f)
        // Use real event times across separate gestures. Supply stationary MOVE samples
        // before lifting, since an UP alone need not clear a previous fling velocity.
        for (i in 1..14) {
            SystemClock.sleep(16)
            touch(MotionEvent.ACTION_MOVE, (i / 6f).coerceAtMost(1f))
        }
        touch(MotionEvent.ACTION_UP, 1f)
        settle()
    }

    @Test fun onlyOnePagePerForwardGestureEvenWithOneNewResult() {
        open { index -> if (index == 1) listOf(clip(79), clip(80)) else listOf(clip(80)) }
        footer("Mostrar más")
        drag(towardEnd = false)
        approachEnd()
        assertEquals(listOf(0), requests)
        drag()
        waitFor("append keeps the viewport") { _, list ->
            list.rows == 81 && list.firstVisiblePosition > 0 && list.adapter.getItem(80) == clip(80)
        }
        footer("Mostrar más")
        assertEquals(listOf(0, 1), requests)
        approachEnd()
        drag()
        waitFor("end on duplicates") { a, list ->
            requests.size == 3 && list.rows == 81 && !list.has(a.uiText("Mostrar más"))
        }
        approachEnd()
        drag()
        assertEquals(listOf(0, 1, 2), requests)
    }

    @Test fun errorWaitsForExplicitRetryWithoutAdvancingThePage() {
        open { if (requests.size == 2) throw IOException("Fixture") else listOf(clip(80)) }
        approachEnd()
        drag()
        footer("Reintentar")
        approachEnd()
        drag()
        footer("Reintentar")
        assertEquals(listOf(0, 1), requests)
        onScreen { it.press(it.uiText("Reintentar")) }
        waitFor("retry") { _, list -> list.rows == 81 && list.firstVisiblePosition > 0 }
        assertEquals(listOf(0, 1, 1), requests)
    }

    @Test fun automaticPolicyIsCheckedBeforeAndAfterTheRequest() {
        var allowed = false
        val deferred = CompletableDeferred<List<Clip>>()
        open(allowed = { allowed }) { deferred.await() }
        approachEnd()
        drag()
        footer("Mostrar más")
        assertEquals(listOf(0), requests)
        onScreen { allowed = true }
        approachEnd()
        drag()
        waitFor("started once") { _, _ -> requests.size == 2 }
        onScreen {
            allowed = false
            deferred.complete(listOf(clip(80)))
        }
        footer("Mostrar más")
        onScreen { a ->
            assertEquals(80, a.results().rows)
            a.press(a.uiText("Mostrar más"))
        }
        waitFor("explicit append") { _, list -> list.rows == 81 }
        assertEquals(listOf(0, 1, 1), requests)
    }

    @Test fun hidingResultsCancelsTheRequestAndKeepsTheActionOnReturn() {
        var cancelled = false
        open {
            if (requests.size == 2) try { awaitCancellation() } finally { cancelled = true }
            listOf(clip(80))
        }
        approachEnd()
        drag()
        waitFor("automatic page running") { _, _ -> requests.size == 2 }
        onScreen { a -> a.push(a.column()) }
        waitFor("covered search cancelled") { _, _ -> cancelled }
        onScreen { it.back() }
        waitFor("rows on return") { _, list -> list.rows == 80 && list.firstVisiblePosition > 0 }
        footer("Mostrar más")
        assertEquals(listOf(0, 1), requests)
        onScreen { it.press(it.uiText("Mostrar más")) }
        waitFor("resumed manually") { _, list -> list.rows == 81 }
        assertEquals(listOf(0, 1, 1), requests)
    }

    @Test fun changingProviderAndClosingSearchCancelActiveWork() {
        var cancellations = 0
        open { try { awaitCancellation() } finally { cancellations++ } }
        approachEnd()
        drag()
        waitFor("first request") { _, _ -> requests.size == 2 }
        onScreen { it.press("SoundCloud") }
        waitFor("new provider") { _, list ->
            cancellations == 1 && list.firstVisiblePosition == 0 && list.has("Fixture 500")
        }
        approachEnd()
        drag()
        waitFor("second request") { _, _ -> requests.size == 4 }
        onScreen { it.back() }
        settle()
        onScreen {
            assertEquals(2, cancellations)
            assertEquals(listOf(0, 1, 0, 1), requests)
        }
    }

    @Test fun switchingTabsDuringManualPaginationLeavesOneExplicitResumeAction() {
        var cancelled = false
        open {
            if (requests.size == 2) try { awaitCancellation() } finally { cancelled = true }
            listOf(clip(80))
        }
        footer("Mostrar más")
        onScreen { a -> a.press(a.uiText("Mostrar más")) }
        waitFor("manual page running") { _, _ -> requests.size == 2 }
        onScreen { it.press("SoundCloud") }
        waitFor("cancelled during tab switch") { _, list -> cancelled && list.has("Fixture 500") }
        onScreen { a -> a.press(a.uiText("Todos")) }
        waitFor("restored videos") { _, list -> list.rows == 80 && list.firstVisiblePosition > 0 }
        footer("Mostrar más")
        assertEquals(listOf(0, 1, 0), requests)
        onScreen { a -> a.press(a.uiText("Mostrar más")) }
        waitFor("manual continuation") { _, list -> list.rows == 81 }
        assertEquals(listOf(0, 1, 0, 1), requests)
    }
}
