package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplySheetTest {
    private val clip = Clip("https://www.youtube.com/watch?v=aqz-KE-bpKQ", "Big Buck Bunny")
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private fun parent() = Comment("Canal", "Comentario de prueba", 10, 38, "", "root")
    private fun child(n: Int) = Comment("Persona $n", "Respuesta de prueba $n", n, 0, "", "root.$n", "root")

    private fun ActivityScenario<MainActivity>.waitFor(label: String, ready: MainActivity.() -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 6_000
        do {
            var present = false
            onActivity { present = it.ready() }
            if (present) return
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < end)
        fail(label)
    }

    private fun View.scrollOwner() =
        generateSequence(this) { it.parent as? View }.filterIsInstance<ScrollView>().first()

    @Test fun pagingAndReopeningPreserveTheParentAndReuseLoadedReplies() {
        val root = parent()
        val visits = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                root.discussion = CommentReplies("aqz-KE-bpKQ", "root", a.app.engine.commentLanguage(),
                    a.prefs.getBoolean("youtubeRestricted", false), (1..20).map(::child), "second") {
                    visits.incrementAndGet()
                    CommentReplies.Batch((20..38).map(::child), null)
                }
                val other = (1..18).map { Comment("Perfil", "Comentario $it", 0, 0, "", "n$it") }
                a.comments(clip, other + root + child(1))
            }
            s.waitFor("Missing parent") { controlNamed(root.body) != null }
            lateinit var outer: ScrollView
            var position = -1
            s.onActivity { a ->
                outer = checkNotNull(a.controlNamed(root.body)).scrollOwner()
                outer.scrollTo(0, outer.getChildAt(0).height)
                position = outer.scrollY
                assertTrue(position > 0)
                a.press(a.uiText("Ver todas las respuestas"))
            }
            s.waitFor("Missing first batch") { controlNamed(child(20).body) != null }
            assertEquals(0, visits.get())
            lateinit var inner: ScrollView
            s.onActivity { a ->
                val last = checkNotNull(a.controlNamed(child(20).body))
                inner = last.scrollOwner()
                assertNotSame(inner, outer)
                inner.scrollTo(0, inner.getChildAt(0).height)
                a.press(a.uiText("Cargar más respuestas"))
            }
            s.waitFor("Missing second batch") { controlNamed(child(38).body) != null }
            s.onActivity { a ->
                assertNull(a.controlNamed(a.uiText("Cargar más respuestas")))
                a.press(a.uiText("Volver arriba"))
            }
            s.waitFor("Header action did not scroll") { inner.scrollY == 0 }
            s.onActivity { a ->
                a.press(a.uiText("Cerrar panel"))
                assertEquals(position, outer.scrollY)
                assertNull(a.controlNamed(child(20).body))
                a.press(a.uiText("Ver todas las respuestas"))
            }
            s.waitFor("Missing cached batch") { controlNamed(child(20).body) != null }
            s.onActivity { a -> a.press(a.uiText("Cargar más respuestas")) }
            s.waitFor("Missing cached continuation") { controlNamed(child(38).body) != null }
            assertEquals(1, visits.get())
        }
    }

    @Test fun closingAThreadCancelsOnlyItsOwnRead() {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val root = parent()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                root.discussion = CommentReplies("aqz-KE-bpKQ", "root", a.app.engine.commentLanguage(),
                    a.prefs.getBoolean("youtubeRestricted", false), emptyList(), "first") {
                    started.countDown()
                    try { awaitCancellation() } finally { stopped.countDown() }
                }
                a.comments(clip, listOf(root))
                a.press(a.uiText("Ver todas las respuestas"))
            }
            assertTrue(started.await(4, TimeUnit.SECONDS))
            s.onActivity { it.back() }
            assertTrue(stopped.await(3, TimeUnit.SECONDS))
            s.onActivity {
                assertNull(it.controlNamed(it.uiText("Respuestas")))
                assertNotNull(it.controlNamed(root.body))
            }
        }
    }

    @Test fun publicThreadOnlyReportsReplyCounts() {
        val ctx = inst.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("replies") == "public" && ctx.unmeteredWifi())
        val start = SystemClock.elapsedRealtime()
        runBlocking {
            withTimeout(60_000L) {
                val items = requireNotNull(NativeComment.comments(clip.url, false, 40, "es", false))
                val threads = items.filter { it.parent.isBlank() }
                val opened = threads.firstOrNull { it.discussion != null && it.replies > 4 }
                    ?: threads.first { it.discussion != null }
                val page = requireNotNull(opened.discussion)
                assertTrue(page.matches(clip.url, opened.id, "es", false))
                val all = mutableListOf<Comment>()
                var calls = 0
                do {
                    val batch = page.read(all.size)
                    all.addAll(batch.items)
                    calls++
                } while (batch.more && calls < 3)
                assertTrue(all.isNotEmpty())
                assertTrue(all.all { it.parent == opened.id })
                assertEquals(all.size, all.distinctBy { it.id }.size)
                val elapsed = SystemClock.elapsedRealtime() - start
                File(ctx.cacheDir, "public-replies.tsv").writeText(
                    "threads\tpreview\tpages\treplies\tms\n" +
                    "${threads.size}\t${items.count { it.parent == opened.id }}\t$calls\t${all.size}\t$elapsed\n")
            }
        }
    }
}
