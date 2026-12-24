package org.snapseal.nativeapp

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in comparison of identical launches in the instrumented app process.
 * No Android settings, network queries or other packages are touched. */
@RunWith(AndroidJUnit4::class)
class HomeTimingTest {
    private class Launch : Application.ActivityLifecycleCallbacks {
        val drawn = CountDownLatch(1)
        var begin = 0L
        var end = 0L
        var frame = 0L

        override fun onActivityPreCreated(activity: Activity, state: Bundle?) {
            if (activity is MainActivity) begin = SystemClock.elapsedRealtimeNanos()
        }

        override fun onActivityPostCreated(activity: Activity, state: Bundle?) {
            if (activity !is MainActivity) return
            end = SystemClock.elapsedRealtimeNanos()
            activity.window.decorView.viewTreeObserver.registerFrameCommitCallback {
                frame = SystemClock.elapsedRealtimeNanos()
                drawn.countDown()
            }
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    @Test fun firstFrameAndLibrary() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeTiming") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.app
        assumeTrue(app.queue.items.value.none { it.downloading } && app.queue.unread.value == 0)
        val report = File(app.cacheDir, "home-times.tsv")
        report.writeText("run\tcreateMs\tfirstFrameMs\tlibraryMs\treturnMs\n")
        repeat(10) { iteration ->
            val launch = Launch()
            app.registerActivityLifecycleCallbacks(launch)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    assertTrue("No home frame submitted", launch.drawn.await(6, TimeUnit.SECONDS))
                    assertTrue(launch.begin > 0 && launch.end >= launch.begin && launch.frame >= launch.end)
                    fun show(section: Int): Long {
                        var duration = 0L
                        scenario.onActivity {
                            val start = SystemClock.elapsedRealtimeNanos()
                            it.select(section)
                            duration = SystemClock.elapsedRealtimeNanos() - start
                        }
                        inst.waitForIdleSync()
                        return duration
                    }
                    val library = show(1)
                    val back = show(0)
                    val columns = listOf(launch.end - launch.begin, launch.frame - launch.begin, library, back)
                    report.appendText(iteration.toString() + "\t" + columns.joinToString("\t") {
                        String.format(Locale.ROOT, "%.3f", it / 1e6)
                    } + "\n")
                }
            } finally {
                app.unregisterActivityLifecycleCallbacks(launch)
            }
        }
    }
}
