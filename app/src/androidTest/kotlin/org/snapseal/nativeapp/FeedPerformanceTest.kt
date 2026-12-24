package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** All clips are synthetic and have no artwork URL. Measures actual frame commits. */
@RunWith(AndroidJUnit4::class)
class FeedPerformanceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()

    private fun View.views(): Int {
        if (this !is ViewGroup) return 1
        return 1 + (0 until childCount).sumOf { getChildAt(it).views() }
    }

    @Test fun scrollTwentyStepsAndBack() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("scrollTiming") == "true")
        val output = File(inst.targetContext.cacheDir, "feed-scroll.tsv")
        output.writeText("run\tstep\tdirection\tapplyMs\tframeMs\tviews\tposition\n")
        val rows = List(120) { index ->
            Clip("https://example.org/video/$index", "Public clip $index", "SnapSeal",
                seconds = 123, views = 14700)
        }
        fun millis(nanos: Long) = String.format(Locale.ROOT, "%.3f", nanos / 1e6)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            repeat(4) { run ->
                lateinit var feed: Feed
                lateinit var list: ListView
                scenario.onActivity { a ->
                    feed = Feed(a, false, { _, _, _ -> rows }, { FeedPolicy("es", "es", false, false) })
                    a.push(feed.view)
                    feed.start()
                    list = feed.view.match { it is ListView } as ListView
                }
                inst.waitForIdleSync()
                repeat(40) { step ->
                    val commit = CountDownLatch(1)
                    var began = 0L
                    var changed = 0L
                    var shown = 0L
                    val direction = if (step < 20) 1 else -1
                    var views = 0
                    var position = -1
                    scenario.onActivity {
                        list.viewTreeObserver.registerFrameCommitCallback {
                            shown = SystemClock.elapsedRealtimeNanos()
                            commit.countDown()
                        }
                        began = SystemClock.elapsedRealtimeNanos()
                        list.scrollListBy(direction * list.height * 55 / 100)
                        changed = SystemClock.elapsedRealtimeNanos()
                        list.invalidate()
                    }
                    assertTrue(commit.await(4, TimeUnit.SECONDS))
                    scenario.onActivity {
                        views = list.views()
                        position = list.firstVisiblePosition
                        assertTrue(position in rows.indices)
                        val child = list.getChildAt(0)
                        assertNotNull(child.match { it is TextView && it.text == rows[position].title })
                    }
                    if (step == 19) assertTrue(position > 10)
                    if (step == 39) assertEquals(0, position)
                    output.appendText(listOf(run, step, direction, millis(changed - began), millis(shown - began),
                        views, position).joinToString("\t") + "\n")
                }
                scenario.onActivity { it.back() }
                inst.waitForIdleSync()
            }
        }
    }

    @Test fun timedFirstFrameAndReturnAcrossAFullPage() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("feedTiming") == "true")
        val output = File(inst.targetContext.cacheDir, "feed-times.tsv")
        output.writeText("run\tcount\tkind\tapplyMs\tframeMs\tviews\tlastMs\tfirstMs\n")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            inst.waitForIdleSync()
            repeat(6) { run ->
                for (size in if (run % 2 == 0) listOf(25, 120) else listOf(120, 25)) {
                    val rows = (0 until size).map { index ->
                        Clip("https://example.org/video/$index", "Public clip $index", "SnapSeal",
                            seconds = 123, views = 14700)
                    }
                    lateinit var feed: Feed
                    lateinit var scroll: View
                    scenario.onActivity { a ->
                        feed = Feed(a, false, { _, _, _ -> rows }, { FeedPolicy("es", "es", false, false) })
                        a.push(feed.view)
                        scroll = (feed.view.match { it is SwipeRefreshLayout } as ViewGroup)
                            .match { it is ListView || it is ScrollView }!!
                    }
                    inst.waitForIdleSync()
                    fun frame(action: () -> Unit): Pair<Long, Long> {
                        val submitted = CountDownLatch(1)
                        var start = 0L
                        var changed = 0L
                        var shown = 0L
                        scenario.onActivity {
                            feed.view.viewTreeObserver.registerFrameCommitCallback {
                                shown = SystemClock.elapsedRealtimeNanos()
                                submitted.countDown()
                            }
                            start = SystemClock.elapsedRealtimeNanos()
                            action()
                            changed = SystemClock.elapsedRealtimeNanos()
                            feed.view.invalidate()
                        }
                        assertTrue(submitted.await(8, TimeUnit.SECONDS))
                        inst.waitForIdleSync()
                        return (changed - start) to (shown - start)
                    }
                    val first = frame { feed.start() }
                    var count = 0
                    fun verify(index: Int) {
                        scenario.onActivity {
                            val row = scroll.match { it is TextView && it.text.toString() == rows[index].title }
                            assertNotNull("Missing row $index", row)
                            assertTrue("Hidden row $index", row!!.getGlobalVisibleRect(android.graphics.Rect()))
                            count = maxOf(count, scroll.views())
                        }
                    }
                    fun jump(bottom: Boolean) {
                        when (val list = scroll) {
                            is ScrollView -> list.scrollTo(0, if (bottom) list.getChildAt(0).height else 0)
                            is ListView -> list.setSelectionFromTop(if (bottom) list.count - 1 else 0, 0)
                            else -> error("Unknown scroll container")
                        }
                    }
                    verify(0)
                    val last = frame { jump(true) }.second
                    verify(size - 1)
                    val back = frame { jump(false) }.second
                    verify(0)
                    fun millis(value: Long) = String.format(Locale.ROOT, "%.3f", value / 1e6)
                    output.appendText(listOf(run, size, scroll.javaClass.simpleName, millis(first.first),
                        millis(first.second), count, millis(last), millis(back)).joinToString("\t") + "\n")
                    scenario.onActivity { it.back() }
                    inst.waitForIdleSync()
                }
            }
        }
    }
}
