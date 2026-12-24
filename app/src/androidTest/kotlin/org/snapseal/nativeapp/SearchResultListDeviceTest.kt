package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ListView
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** No network, stored queries, media permissions or edits to the actual queue. */
@RunWith(AndroidJUnit4::class)
class SearchResultListDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val scenario get() = activity.scenario

    private fun clip(i: Int) = Clip("https://example.org/media/$i", "Fixture $i", "Example", seconds = 93)

    private fun MainActivity.showRows(
        options: QueryFilters = QueryFilters(Category.ALL), shelf: SearchShelf? = null,
        fetch: SearchPageLoader
    ) = searchScreen("test", false, options, true, fetch, { _, _ -> emptyList() }, { emptyList() }, {}, shelf)

    private fun MainActivity.results() = window.decorView.match { it is ListView } as ListView
    private fun ListView.text(label: String) = match { it is TextView && it.text.toString() == label }
    private val ListView.rowCount get() = count - footerViewsCount

    private fun waitFor(label: String, check: (MainActivity, ListView) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 6000
        var done = false
        while (!done && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { a ->
                val list = a.results()
                done = list.isLaidOut && !list.isLayoutRequested && check(a, list)
            }
            if (!done) SystemClock.sleep(25)
        }
        if (!done) scenario.onActivity { a ->
            val list = a.results()
            fail("$label (rows=${list.rowCount}, visible=${list.firstVisiblePosition}..${list.lastVisiblePosition}, " +
                "layout=${list.isLayoutRequested}, childCount=${list.childCount})")
        }
    }

    private fun jump(position: Int) {
        scenario.onActivity { a ->
            val list = a.results()
            list.setSelectionFromTop(if (position == -1) list.count - 1 else position, 0)
        }
    }

    private fun clickFooter(label: String) {
        jump(-1)
        waitFor(label) { a, list -> list.text(a.uiText(label)) != null }
        scenario.onActivity { a -> a.press(a.uiText(label)) }
    }

    @Test fun tabsAndCancelledEditingKeepIndependentScrollFiltersAndNextPage() {
        val requests = ArrayList<Pair<QueryFilters, Int>>()
        val saved = ArrayList<String>()
        val videos = QueryFilters(Category.VIDEO, duration = 1, hd = true)
        val playlists = QueryFilters(Category.PLAYLIST)
        scenario.onActivity { a ->
            a.searchScreen("first", false, videos, true, { _, filters, index ->
                requests.add(filters to index)
                val start = if (filters == playlists) 200 else 0
                List(60) { clip(start + index * 60 + it) }
            }, { _, _ -> emptyList() }, { emptyList() }, { saved.add(it) })
        }
        waitFor("videos") { _, list -> list.rowCount == 60 && list.text("Fixture 0") != null }
        clickFooter("Mostrar más")
        waitFor("two video pages") { _, list -> list.rowCount == 120 }
        scenario.onActivity { a -> a.results().setSelectionFromTop(75, -15) }
        waitFor("video offset") { _, list -> list.firstVisiblePosition == 75 && list.getChildAt(0).top == -15 }
        scenario.onActivity { a -> a.press(a.uiText("Listas")) }
        waitFor("playlists") { _, list -> list.rowCount == 60 && list.text("Fixture 200") != null }
        jump(19)
        waitFor("playlist offset") { _, list -> list.firstVisiblePosition == 19 }
        scenario.onActivity { a -> a.press(a.uiText("Todos")) }
        waitFor("video tab on return") { a, list ->
            list.rowCount == 120 && list.firstVisiblePosition == 75 && list.getChildAt(0).top == -15 &&
                a.controlNamed(a.uiText("Menos de 4 min")) != null
        }
        scenario.onActivity { a ->
            val input = a.window.decorView.match { it is EditText } as EditText
            val previous = a.results()
            input.setText("unfinished")
            assertFalse(previous.isAttachedToWindow)
            a.back()
            assertEquals("first", input.text.toString())
        }
        waitFor("editor dismissed") { _, list -> list.firstVisiblePosition == 75 && list.getChildAt(0).top == -15 }
        scenario.onActivity { a -> a.press(a.uiText("Listas")) }
        waitFor("restored playlists") { _, list -> list.firstVisiblePosition == 19 && list.text("Fixture 219") != null }
        scenario.onActivity { a -> a.press(a.uiText("Todos")) }
        waitFor("ready to continue") { _, list -> list.rowCount == 120 && list.firstVisiblePosition == 75 }
        clickFooter("Mostrar más")
        waitFor("third video page") { _, list -> list.rowCount == 180 }
        assertEquals(listOf(videos to 0, videos to 1, playlists to 0, videos to 2), requests)
        assertEquals(listOf("first"), saved)
    }

    @Test fun changingTermOrPolicyInvalidatesEveryPreviouslyVisitedTab() {
        var policy = FeedPolicy("es", "es", false, true)
        val requests = ArrayList<String>()
        scenario.onActivity { a ->
            a.searchScreen("first", false, QueryFilters(Category.ALL), true, { term, filters, page ->
                assertEquals(0, page)
                requests.add("$term/${filters.category}")
                listOf(clip(requests.size))
            }, { _, _ -> emptyList() }, { emptyList() }, {}, policy = { policy })
            a.press(a.uiText("Listas"))
            (a.window.decorView.match { it is EditText } as EditText).setText("second")
            a.press(a.uiText("Buscar en YouTube"))
            a.press(a.uiText("Todos"))
        }
        waitFor("new query") { _, list -> list.text("Fixture 4") != null }
        scenario.onActivity { a ->
            a.push(a.column())
            policy = policy.copy(restricted = true)
            a.back()
        }
        waitFor("current tab refreshed") { _, list -> list.text("Fixture 5") != null }
        scenario.onActivity { a -> a.press(a.uiText("Listas")) }
        waitFor("hidden tab refreshed") { _, list -> list.text("Fixture 6") != null }
        assertEquals(listOf("first/ALL", "first/PLAYLIST", "second/PLAYLIST", "second/ALL", "second/ALL",
            "second/PLAYLIST"), requests)
    }

    @Test fun anInterruptedFirstPageRestartsOnReturnButFailuresWaitForRetry() {
        val first = CompletableDeferred<List<Clip>>()
        var calls = 0
        try {
            scenario.onActivity { a ->
                a.showRows { _, filters, _ ->
                    if (filters.category == Category.PLAYLIST) listOf(clip(300))
                    else when (++calls) {
                        1 -> withContext(NonCancellable) { first.await() }
                        2 -> throw IOException("Fixture")
                        else -> listOf(clip(100))
                    }
                }
                a.press(a.uiText("Listas"))
                a.press(a.uiText("Todos"))
            }
            waitFor("restarted query failed") { a, list -> list.text(a.uiText("Reintentar")) != null }
            first.complete(listOf(clip(50)))
            scenario.onActivity { a ->
                a.press(a.uiText("Listas"))
                a.press(a.uiText("Todos"))
            }
            waitFor("failure preserved") { a, list ->
                calls == 2 && list.rowCount == 0 && list.text(a.uiText("Reintentar")) != null
            }
            scenario.onActivity { a -> a.press(a.uiText("Reintentar")) }
            waitFor("explicit first page retry") { _, list -> list.rowCount == 1 && list.text("Fixture 100") != null }
            assertEquals(3, calls)
        } finally {
            first.cancel()
        }
    }

    @Test fun paginationRetriesSamePageAndStopsOnDuplicates() {
        val requests = ArrayList<Int>()
        scenario.onActivity { a ->
            a.showRows { _, _, page ->
                requests.add(page)
                when (page) {
                    0 -> List(40, ::clip)
                    1 -> if (requests.size == 2) throw IOException("Fixture")
                        else listOf(clip(39), clip(40), clip(40), clip(41))
                    2 -> listOf(clip(40), clip(41))
                    else -> error("No further pages")
                }
            }
        }
        waitFor("initial page") { _, list -> list.rowCount == 40 && list.text("Fixture 0") != null }
        scenario.onActivity { a ->
            assertNull(a.results().text(a.uiText("Mostrar más")))
            assertNotNull(a.controlNamed(a.uiText("Descargar varios")))
        }
        clickFooter("Mostrar más")
        waitFor("failed request keeps the first page") { a, list ->
            list.rowCount == 40 && list.text(a.uiText("Reintentar")) != null
        }
        clickFooter("Reintentar")
        waitFor("successful retry") { _, list -> list.rowCount == 42 && list.firstVisiblePosition > 0 }
        clickFooter("Mostrar más")
        waitFor("duplicate-only page ends pagination") { a, list ->
            list.text("Fixture 41") != null && list.text(a.uiText("Mostrar más")) == null
        }
        scenario.onActivity { a ->
            val list = a.results()
            assertEquals(List(42, ::clip), (0 until list.rowCount).map { list.adapter.getItem(it) })
            assertEquals(listOf(0, 1, 1, 2), requests)
        }
    }

    @Test fun longListKeepsAnchorWhenCoveredAndReturnsToFirstOnNewQuery() {
        val data = List(5000, ::clip)
        scenario.onActivity { a ->
            a.showRows { term, _, _ -> if (term == "test") data else List(20) { clip(6000 + it) } }
        }
        waitFor("first viewport") { _, list -> list.rowCount == 5000 && list.text("Fixture 0") != null }
        scenario.onActivity { a ->
            val list = a.results()
            assertTrue(list.childCount in 1..50)
            assertNull(list.text("Fixture 4999"))
        }
        jump(2500)
        waitFor("middle viewport") { _, list -> list.firstVisiblePosition == 2500 && list.text("Fixture 2500") != null }
        scenario.onActivity { a ->
            assertNotNull(a.controlNamed(a.uiFormat("Descargar {0}", "Fixture 2500")))
            a.push(a.column().apply { put(a.label("Overlay")) })
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        scenario.onActivity { it.back() }
        waitFor("anchor on return") { _, list -> list.firstVisiblePosition == 2500 && list.text("Fixture 2500") != null }
        jump(-1)
        waitFor("last viewport") { a, list ->
            list.text("Fixture 4999") != null && a.controlNamed(a.uiText("Volver al principio")) != null
        }
        scenario.onActivity { a ->
            assertTrue(a.results().childCount in 1..50)
            assertNull(a.results().text("Fixture 0"))
            a.press(a.uiText("Volver al principio"))
        }
        waitFor("first row again") { _, list -> list.text("Fixture 0") != null && list.firstVisiblePosition == 0 }
        jump(4000)
        waitFor("before replacing the search") { _, list -> list.firstVisiblePosition == 4000 }
        scenario.onActivity { a ->
            (a.window.decorView.match { it is EditText } as EditText).setText("other")
            a.press(a.uiText("Buscar en YouTube"))
        }
        waitFor("new search starts at the top") { _, list ->
            list.rowCount == 20 && list.firstVisiblePosition == 0 && list.text("Fixture 6000") != null &&
                list.text("Fixture 0") == null && list.text("Fixture 4000") == null
        }
    }

    @Test fun shelfIsUniqueAfterTwoRowsAndNotUsedForOtherTabs() {
        var lookups = 0
        var created = 0
        lateinit var strip: HorizontalScrollView
        scenario.onActivity { a ->
            a.showRows(shelf = { query, filters ->
                assertEquals("test", query)
                assertEquals(QueryFilters(Category.ALL), filters)
                lookups++
                val factory: () -> View = {
                    created++
                    HorizontalScrollView(a).apply {
                        // HorizontalScrollView measures children with an unrestricted width.
                        addView(a.label("Shelf").apply { minWidth = a.dp(1800) }, wrap, a.dp(80))
                        strip = this
                    }
                }
                factory
            }) { _, _, page -> List(30) { clip(page * 30 + it) } }
        }
        jump(2)
        waitFor("shelf") { _, list -> list.rowCount == 31 && list.text("Shelf") != null }
        scenario.onActivity { a ->
            val adapter = a.results().adapter
            assertEquals(clip(0), adapter.getItem(0))
            assertEquals(clip(1), adapter.getItem(1))
            assertEquals(clip(2), adapter.getItem(3))
            strip.scrollTo(140, 0)
            assertEquals("The fixture must scroll before going off screen", 140, strip.scrollX)
        }
        clickFooter("Mostrar más")
        waitFor("next page") { _, list -> list.rowCount == 61 }
        jump(2)
        waitFor("shelf on return") { _, list -> list.text("Shelf") != null }
        scenario.onActivity { a ->
            assertEquals(1, lookups)
            assertEquals(1, created)
            assertEquals(140, strip.scrollX)
            a.press(a.uiText("Listas"))
        }
        waitFor("playlist rows") { _, list -> list.rowCount == 30 && list.text("Shelf") == null }
        assertEquals(1, lookups)
    }

    @Test fun musicAndShortsRetainHeadersAndGridAcrossLongScrolls() {
        val rows = List(90, ::clip)
        scenario.onActivity { a ->
            val feed = Feed(a, true, { _, _, _ -> rows }, { FeedPolicy("es", "es", false, false) })
            a.push(feed.view)
            feed.start()
        }
        waitFor("music header") { a, list ->
            list.rowCount == 91 && a.controlNamed(a.uiText("Reproducir todas")) != null
        }
        jump(-1)
        waitFor("last song") { _, list -> list.text("Fixture 89") != null }
        jump(0)
        waitFor("restored music header") { a, list ->
            list.firstVisiblePosition == 0 && a.controlNamed(a.uiText("Reproducir todas")) != null
        }
        scenario.onActivity { a ->
            a.back()
            a.showRows(QueryFilters(Category.SHORTS)) { _, _, _ -> rows }
        }
        waitFor("first short") { _, list -> list.text("Fixture 0") != null }
        scenario.onActivity { a ->
            val columns = (a.resources.configuration.screenWidthDp / 134).coerceIn(2, 6)
            val list = a.results()
            assertEquals((rows.size + columns - 1) / columns, list.rowCount)
            assertEquals(rows.take(columns), list.adapter.getItem(0))
        }
        jump(-1)
        waitFor("last short") { a, list ->
            list.text("Fixture 89") != null && a.controlNamed(a.uiFormat("Descargar {0}", "Fixture 89")) != null
        }
    }

    @Test fun lateResponseCannotReplaceTheNewTab() {
        val first = CompletableDeferred<List<Clip>>()
        try {
            scenario.onActivity { a ->
                a.showRows { _, filters, _ ->
                    if (filters.category == Category.ALL) withContext(NonCancellable) { first.await() }
                    else listOf(clip(2))
                }
                a.press(a.uiText("Listas"))
            }
            waitFor("new response") { _, list -> list.rowCount == 1 && list.text("Fixture 2") != null }
            first.complete(listOf(clip(1)))
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                val list = a.results()
                assertEquals(1, list.rowCount)
                assertEquals(clip(2), list.adapter.getItem(0))
                assertNull(list.text("Fixture 1"))
            }
        } finally {
            first.cancel()
        }
    }
}
