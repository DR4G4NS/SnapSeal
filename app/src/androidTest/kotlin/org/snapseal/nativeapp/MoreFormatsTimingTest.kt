package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Public format lookups, no file requests and no confirmation clicks. The timestamps
 * refer to the activity's attached view hierarchy, not external app startup. */
@RunWith(AndroidJUnit4::class)
class MoreFormatsTimingTest {
    private fun View.rows(): Int {
        if (visibility != View.VISIBLE) return 0
        if (this is FormatRow) return 1
        if (this !is ViewGroup) return 0
        return (0 until childCount).sumOf { getChildAt(it).rows() }
    }

    @Test fun expandedQualitySurvivesTheRealFormatLookup() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("moreTiming") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(ctx.publicFixtureWifi() && ctx.app.engine.compatibility)
        val before = ctx.app.queue.items.value.map { it.id }
        var started = 0L
        var more = -1L
        var selected = -1L
        var confirmed = -1L
        var earlyCount = 0
        var finalCount = 0
        var loaded = -1L
        var allCount = 0
        var back: View? = null
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a ->
                a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                started = SystemClock.elapsedRealtime()
                a.choose("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
            }
            fun elapsed() = SystemClock.elapsedRealtime() - started
            while (elapsed() <= 75000L && loaded < 0) {
                SystemClock.sleep(if (selected == -1L) 40 else 80)
                screen.onActivity { a ->
                    assertNull("The service did not return a public offer", a.controlNamed(a.uiText("Editar enlace")))
                    val all = a.uiText("Más formatos")
                    if (more < 0 && a.controlNamed(all) != null) {
                        more = elapsed()
                        a.press(all)
                        back = checkNotNull(a.controlNamed(a.uiText("Volver")))
                    }
                    if (back == null) return@onActivity
                    assertSame(back, a.controlNamed(a.uiText("Volver")))
                    val hd = a.uiFormat("Alta calidad ({0}p)", "1080")
                    val label = checkNotNull(a.controlNamed(hd))
                    val row = generateSequence(label) { it.parent as? View }.filterIsInstance<FormatRow>().first()
                    val panel = row.parent as View
                    if (selected < 0) {
                        assertNull("No public preview", a.controlNamed(a.uiText("Cambiar nombre")))
                        earlyCount = panel.rows()
                        a.press(hd)
                        assertTrue(row.isSelected)
                        selected = elapsed()
                    }
                    if (a.controlNamed(a.uiText("Cambiar nombre")) != null) {
                        assertTrue(row.isSelected)
                        assertTrue(checkNotNull(a.controlNamed(a.uiText("Descargar"))).isEnabled)
                        if (confirmed < 0) {
                            finalCount = panel.rows()
                            confirmed = elapsed()
                        }
                        if (a.controlNamed(a.uiText("Buscando más formatos…")) == null) {
                            assertNull(a.controlNamed(a.uiText("Volver a buscar formatos")))
                            assertNull(a.controlNamed(a.uiText("Ver lista completa y volver a elegir")))
                            allCount = panel.rows()
                            loaded = elapsed()
                            a.back()
                            assertTrue(generateSequence(checkNotNull(a.controlNamed(hd))) { it.parent as? View }
                                .filterIsInstance<FormatRow>().first().isSelected)
                            a.back()
                        }
                    }
                }
            }
        }
        assertEquals(before, ctx.app.queue.items.value.map { it.id })
        File(ctx.cacheDir, "early-options.tsv").writeText(
            "more_ms\tchoose1080_ms\tconfirmed_ms\tall_ms\testimates\tconfirmed\tall\n" +
                "$more\t$selected\t$confirmed\t$loaded\t$earlyCount\t$finalCount\t$allCount\n")
        assertTrue("Timings $more, $selected, $confirmed", more >= 0 && selected >= more && confirmed > selected)
        assertTrue("Rows $earlyCount, $finalCount, $allCount", earlyCount > 4 && finalCount > 4 && allCount > 4)
        assertTrue("Completion $confirmed, $loaded", loaded >= confirmed)
    }
}
