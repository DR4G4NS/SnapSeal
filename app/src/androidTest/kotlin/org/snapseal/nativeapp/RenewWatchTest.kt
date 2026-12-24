package org.snapseal.nativeapp

import android.os.SystemClock.elapsedRealtime
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Only asks for public metadata. No transfer or download directory is opened. */
@RunWith(AndroidJUnit4::class)
class RenewWatchTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private val url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
    private val alias = "https://youtu.be/aqz-KE-bpKQ?feature=shared"

    private fun requireIsolated() {
        assumeTrue(ctx.packageName == "org.snapseal.nativeapp.qa" &&
            InstrumentationRegistry.getArguments().getString("renewWatch") == "true")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.engine.compatibility && ctx.app.queue.items.value.none { it.downloading })
    }

    @Test fun firstReaderCanLeaveWithoutCancellingTheOther(): Unit = runBlocking {
        requireIsolated()
        val out = File(ctx.cacheDir, "renew-watch.tsv")
        out.writeText("mode\tms\taccess\tread\tprepared\tsent\tformats\n")
        val old = ctx.app.queue.items.value
        for (early in listOf(false, true)) {
            check(ctx.unmeteredWifi())
            val engine = Engine(ctx, prepareAdapter = early)
            val waiting = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val access = AtomicInteger()
            val adapters = AtomicInteger()
            val prepared = AtomicInteger()
            val input = AtomicInteger()
            engine.timings = { stage, _ ->
                when (stage) {
                    "adapter-started" -> prepared.incrementAndGet()
                    "adapter-input" -> input.incrementAndGet()
                    "adapter" -> adapters.incrementAndGet()
                    "access" -> {
                        access.incrementAndGet()
                        waiting.complete(Unit)
                        check(release.await(10, TimeUnit.SECONDS))
                    }
                }
            }
            val start = elapsedRealtime()
            val first = async { engine.renewWatch(url) }
            val second = try {
                withTimeout(40_000) { waiting.await() }
                async(start = CoroutineStart.UNDISPATCHED) { engine.renewWatch(alias) }.also {
                    check(!it.isCompleted)
                    first.cancelAndJoin()
                }
            } finally {
                release.countDown()
            }
            val offer = second.await()
            val ms = elapsedRealtime() - start
            val formats = offer.formats + offer.additional
            out.appendText(listOf(if (early) "early" else "serial", ms, access.get(), adapters.get(),
                prepared.get(), input.get(), formats.size).joinToString("\t") + "\n")
            check(offer.clip.url == url && formats.isNotEmpty())
            check(formats.all { offer.nativePlan(it, engine.canConvert) != null })
            check(first.isCancelled && access.get() == 1 && adapters.get() == 1)
            check(prepared.get() <= 1 && input.get() <= prepared.get())
            if (!early) check(prepared.get() == 0)
        }
        check(ctx.app.queue.items.value == old)
    }

    @Test fun changedPolicyStopsBothPathsBeforeSubmittingTheLink(): Unit = runBlocking {
        requireIsolated()
        val prefs = ctx.prefs
        val previous = prefs.getString("videoLanguage", null)
        for (early in listOf(false, true)) {
            check(ctx.unmeteredWifi())
            val engine = Engine(ctx, prepareAdapter = early)
            val submitted = AtomicInteger()
            val access = AtomicInteger()
            engine.timings = { stage, _ ->
                if (stage == "adapter-input" || stage == "adapter") submitted.incrementAndGet()
                if (stage == "access") {
                    access.incrementAndGet()
                    instrumentation.runOnMainSync {
                        prefs.edit().putString("videoLanguage", if (previous == "en") "es" else "en").apply()
                        // The revision must protect even a change immediately undone.
                        prefs.edit().putString("videoLanguage", previous).apply()
                    }
                }
            }
            try {
                val failure = runCatching { engine.renewWatch(url) }.exceptionOrNull()
                check(failure is IllegalStateException && failure.message == "Los ajustes han cambiado. Vuelve a intentarlo.")
                check(submitted.get() == 0 && access.get() == 1)
            } finally {
                prefs.edit().putString("videoLanguage", previous).commit()
            }
        }
    }
}
