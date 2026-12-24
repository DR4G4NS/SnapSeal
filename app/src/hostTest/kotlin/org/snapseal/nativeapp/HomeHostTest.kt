package org.snapseal.nativeapp

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

internal fun View.nodes(): Sequence<View> = sequence {
    if (visibility == View.VISIBLE) {
        yield(this@nodes)
        if (this@nodes is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
        }
    }
}

internal fun MainActivity.render() {
    val root = window.decorView
    val dm = resources.displayMetrics
    val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
    val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
    repeat(2) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        root.measure(w, h)
        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
    }
}

internal fun MainActivity.textView(caption: String) = checkNotNull(window.decorView.nodes()
    .filterIsInstance<TextView>().firstOrNull { it.text.toString() == uiText(caption) }) {
    "Missing $caption"
}

internal fun testScreen(run: MainActivity.() -> Unit) {
    Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
        val activity = controller.get()
        activity.render()
        activity.run()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class HomeHostTest {
    @Test fun retainedSearchRowsFollowSubscriptionChangesInAnotherTab() = testScreen {
        val channel = Clip("https://www.youtube.com/@demo", "Demo", playlist = true)
        val first = searchResultRow(channel) { listOf(channel) }
        val second = searchResultRow(channel) { listOf(channel) }
        val active = column()
        push(active)
        active.put(first)
        render()
        val button = textView("Suscribirme")
        active.removeAllViews()
        active.put(second)
        render()
        assertTrue(textView("Suscribirme").performClick())
        render()
        assertEquals(uiText("Suscribirme"), button.text.toString())
        assertNotNull(textView("Suscrito"))
        active.removeAllViews()
        active.put(first)
        render()
        assertSame(button, textView("Suscrito"))
        writeOnline("subscriptions", emptyList())
        render()
        assertSame(button, textView("Suscribirme"))
    }

    @Test fun aPendingDownloadCannotCloseANewerSheet() = testScreen {
        val first = column()
        val trigger = pill("Descargar") {}
        first.put(trigger)
        push(first)
        assertTrue(canFinishAction(trigger))
        val second = column()
        push(second)
        assertTrue(trigger.isShown)
        assertFalse(canFinishAction(trigger))
        pop()
        assertTrue(canFinishAction(trigger))
        pop()
        assertFalse(canFinishAction(trigger))
    }

    @Test fun originalHomeHasFourTabsAndNoPromotionalNavigation() = testScreen {
        val all = window.decorView.nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
        for (label in listOf("Buscar", "YouTube", "Música", "Más", "SnapSeal",
            "Descargar", "Reproducir", "Herramientas")) assertTrue(label, uiText(label) in all)
        assertFalse(all.any { it.contains("limpiador", true) || it.contains("snaptube", true) })
        assertTrue(textView("SnapSeal").width > 0)
        val search = textView("Buscar o pegar enlace").parent as View
        assertEquals(dp(56), search.height)
        assertEquals(resources.displayMetrics.widthPixels - dp(48), search.width)
        assertEquals(45, referenceCatalog().entries.size)
    }

    @Test @Config(qualifiers = "es-w320dp-h640dp-port-notnight-xhdpi")
    fun smallScreenKeepsToolsReachable() = testScreen {
        select(2)
        render()
        val options = listOf("Bóveda", "Descargador de estados", "Recuperar archivos eliminados",
            "Cuenta de YouTube", "Idioma", "Ajustes", "Compartir SnapSeal", "Comentarios")
        for (name in options) {
            val text = textView(name)
            assertTrue(name, text.width > 0 && text.height > 0)
            assertTrue(name, text.lineCount <= 2)
            assertEquals(name, 0, text.layout.getEllipsisCount(text.lineCount - 1))
        }
    }
}
