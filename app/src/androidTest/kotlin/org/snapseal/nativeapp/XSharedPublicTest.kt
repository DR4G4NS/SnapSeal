package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class XSharedPublicTest {
    /** Unauthenticated permalink input only. No persisted tab or user profile. */
    @Test fun formatsFromTheAndroidShareUrlAndTheSamePostWithoutTags() {
        val args = InstrumentationRegistry.getArguments()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(args.getString("xShared") == "public")
        assumeTrue(ctx.publicFixtureWifi() && PrivateProfile.supported() && ctx.app.queue.items.value.none { it.downloading })
        val base = if (args.getString("xReplay") == "true")
            "https://x.com/SpaceX/status/2077785645645209727" else "https://x.com/NASA/status/1902118174591521056"
        val url = if (args.getString("xVideo") == "true") "$base/video/1" else base
        val report = File(ctx.cacheDir, "x-shared.tsv")
        report.writeText("step\tvalue\n")
        val engine = Engine(ctx, nativeOnly = true)
        assertFalse(engine.compatibility)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        engine.timings = { stage, elapsed ->
            if (stage == "native") reads.incrementAndGet()
            report.appendText("$stage\t$elapsed\n")
        }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a -> a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking(Dispatchers.IO) {
                withTimeout(45_000L) {
                    val start = SystemClock.elapsedRealtime()
                    val media = engine.inspect("$url?s=20")
                    val cold = SystemClock.elapsedRealtime() - start
                    report.appendText("coldMs\t$cold\n")
                    val cached = engine.inspect(url)
                    val warm = SystemClock.elapsedRealtime() - start - cold
                    report.appendText("warmMs\t$warm\n")
                    val slot = checkNotNull(xPermalink(url)).slot
                    assertEquals(url, cached.clip.url)
                    assertEquals(slot, cached.clip.itemIndex)
                    assertEquals(slot, media.clip.itemIndex)
                    assertEquals(1, reads.get())
                    assertEquals(cached.formats, engine.inspect(url, slot).formats)
                    assertEquals(1, reads.get())
                    assertEquals(media.formats, cached.formats)
                    assertFalse(cached.clip.live)
                    assertEquals("native-social", cached.clip.pageSource)
                    report.appendText("seconds\t${cached.clip.seconds}\n")
                    val selectable = cached.formats.count { !it.audio && cached.nativePlan(it, engine.canConvert) != null }
                    report.appendText("video\t$selectable\n")
                    assertTrue(selectable >= 1)
                    assertTrue(cached.clip.seconds > 0)
                }
            }
        }
    }
}
