package org.snapseal.nativeapp

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Only synthetic pages are added. The navigation callback never invokes a browser or resolver. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class BrowserLibraryHostTest {
    private val today = LocalDate.now()
    private fun page(id: String, title: String, age: Long = 0, pinned: Boolean = false) =
        BrowserEntry("https://example.invalid/$id", title,
            today.minusDays(age).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pinned)

    private fun isolated(check: MainActivity.(BrowserStore) -> Unit) = testScreen {
        val key = "browser-fixture-" + UUID.randomUUID()
        val store = BrowserStore(getSharedPreferences(key, Context.MODE_PRIVATE))
        try { check(store) } finally { deleteSharedPreferences(key) }
    }

    private fun MainActivity.layer(): View {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return root.getChildAt(root.childCount - 1)
    }

    private fun MainActivity.find(label: String) = layer().nodes().firstOrNull {
        it.contentDescription == label || it is TextView && it.text.toString() == label
    }

    private fun MainActivity.tap(label: String) {
        var target = checkNotNull(find(label)) { "Missing control $label" }
        while (!target.isClickable) target = target.parent as View
        assertTrue(label, target.isEnabled && target.performClick())
        render()
    }

    private fun MainActivity.newShortcut(title: String, url: String) {
        tap(uiText("Añadir acceso rápido"))
        val fields = layer().nodes().filterIsInstance<EditText>().toList()
        assertEquals(2, fields.size)
        assertFalse(layer().nodes().any { it is CheckBox })
        fields[0].setText(title)
        fields[1].setText(url)
        tap(uiText("Añadir"))
    }

    @Test fun datesAreNotSelectableAndSelectingAFilteredDayDoesNotDeleteTheOthers() = isolated { store ->
        val now = page("trail", "Sendero")
        val last = page("water", "Cascada", 1)
        store.visit(last)
        store.visit(now)
        browserList(true, store) { fail("A title row opened a link") }
        render()
        val list = layer().nodes().filterIsInstance<ListView>().single()
        assertEquals(4, list.adapter.count)
        assertFalse(list.adapter.isEnabled(0))
        assertTrue(list.adapter.isEnabled(1))
        assertFalse(list.adapter.isEnabled(2))
        assertTrue(list.adapter.isEnabled(3))
        assertTrue(checkNotNull(find(uiText("Hoy"))).isAccessibilityHeading)
        assertEquals(dp(32), checkNotNull(find(uiText("Ayer"))).height)
        val filter = layer().nodes().filterIsInstance<EditText>().single()
        filter.setText("Cascada")
        render()
        assertEquals(2, list.adapter.count)
        assertNull(find(uiText("Hoy")))
        tap(uiText("Seleccionar para borrar"))
        tap(uiText("Seleccionar todo"))
        assertNotNull(find(uiText("1 seleccionado")))
        assertTrue(checkNotNull(find(uiText("Desmarcar todo"))).isSelected)
        tap(uiFormat("Eliminar ({0})", "1"))
        tap(uiText("Eliminar"))
        assertEquals(listOf(now), store.history)
        filter.text.clear()
        render()
        assertNotNull(find(now.title))
        assertNull(find(last.title))
        back()
    }

    @Test fun bookmarkIconSelectsButTheTitleOpensTheBookmark() = isolated { store ->
        val first = page("north", "Norte")
        val second = page("south", "Sur")
        store.bookmark(first)
        store.bookmark(second)
        val opened = mutableListOf<String>()
        browserList(false, store) { opened += it }
        render()
        tap(uiFormat("Seleccionar {0}", first.title))
        assertTrue(opened.isEmpty())
        assertNotNull(find(uiText("1 seleccionado")))
        assertNotNull(find(uiFormat("Desmarcar {0}", first.title)))
        tap(uiText("Seleccionar todo"))
        assertNotNull(find(uiFormat("{0} seleccionados", "2")))
        tap(uiText("Añadir a Acceso rápido"))
        assertTrue(store.bookmarks.all { it.quick })
        tap(second.title)
        assertEquals(listOf(second.url), opened)
        assertTrue(store.history.isEmpty())
    }

    @Test fun emptyShortcutsCanBeAddedAndOpenedWithoutStartingAWebView() = isolated { store ->
        val item = page("open", "Nombre visible", pinned = true)
        val opened = mutableListOf<String>()
        quickSiteList(store) { opened += it }
        render()
        assertFalse(checkNotNull(find(uiText("Editar accesos rápidos"))).isEnabled)
        newShortcut(item.title, item.url)
        assertEquals(item.url, store.bookmarks.single().url)
        assertTrue(store.bookmarks.single().quick)
        assertNotNull(find(item.url))
        assertTrue(checkNotNull(find(uiText("Editar accesos rápidos"))).isEnabled)
        assertTrue(opened.isEmpty())
        tap(item.title)
        assertEquals(listOf(item.url), opened)
    }

    @Test fun addingAnExistingBookmarkPreservesItsTitleAndRejectsAStaleEdit() = isolated { store ->
        val original = page("saved", "Mi sitio")
        store.bookmark(original)
        quickSiteList(store) { fail("Unexpected navigation") }
        render()
        newShortcut("Reemplazo", original.url)
        assertFalse(store.bookmarks.single().quick)
        tap(uiText("Cancelar"))
        val fields = layer().nodes().filterIsInstance<EditText>().toList()
        assertEquals(original.url, fields.last().text.toString())
        tap(uiText("Añadir"))
        val changed = original.copy(title = "Título vigente")
        store.bookmark(changed)
        tap(uiText("Añadir"))
        assertEquals(changed, store.bookmarks.single())
        tap(uiText("Añadir"))
        tap(uiText("Añadir"))
        assertEquals(changed.copy(quick = true), store.bookmarks.single())
        assertNotNull(find(changed.title))
        tap(uiText("Editar accesos rápidos"))
        tap(uiFormat("Quitar {0} de Acceso rápido", changed.title))
        tap(uiText("Guardar"))
        assertEquals(changed, store.bookmarks.single())
        assertFalse(checkNotNull(find(uiText("Editar accesos rápidos"))).isEnabled)
        back()
    }

    @Test fun shortcutHistoryReturnsToTheCallingScreenAndDoesNotChangeBookmarks() = isolated { store ->
        val saved = page("shortcut", "Acceso fijo", pinned = true)
        val visited = page("visit", "Visita distinta")
        store.bookmark(saved)
        store.visit(visited)
        val opened = mutableListOf<String>()
        val caller = column()
        push(caller)
        quickSiteList(store) { opened += it }
        render()
        tap(uiText("Historial"))
        tap(visited.title)
        assertEquals(listOf(visited.url), opened)
        assertTrue(isTop(caller))
        assertEquals(listOf(saved), store.bookmarks)
        back()
    }

    @Test fun suggestionRemovalNeverTouchesAPinOrAFresherVisit() = isolated { store ->
        val visited = page("history", "Orquídea nueva")
        val bookmark = page("pin", "Orquídea azul", pinned = true)
        store.visit(visited)
        store.visit(bookmark)
        store.bookmark(bookmark)
        val panel = BrowserAddressPanel(this, store) { fail("Unexpected navigation") }
        push(panel.view, dispose = panel::close)
        panel.begin(false)
        panel.update("orquidea")
        render()
        val remove = uiFormat("Quitar {0} del historial", visited.title)
        assertNull(find(uiFormat("Quitar {0} del historial", bookmark.title)))
        tap(remove)
        tap(uiText("Cancelar"))
        assertEquals(2, store.history.size)
        tap(remove)
        val updated = visited.copy(time = visited.time + 5_000)
        store.visit(updated)
        tap(uiText("Eliminar"))
        assertEquals(updated, store.history.first())
        tap(remove)
        tap(uiText("Eliminar"))
        assertEquals(listOf(bookmark), store.history)
        assertEquals(listOf(bookmark), store.bookmarks)
        assertNull(find(visited.title))
        assertNotNull(find(bookmark.title))
        panel.begin(true)
        assertFalse(panel.view.isShown)
        assertNull(find(bookmark.title))
        panel.update("orquidea")
        render()
        // The only actions for plain words in a private tab are explicit
        // searches. No history, pinned URL or automatic navigation.
        assertNull(find(bookmark.title))
        assertNull(find(visited.title))
        assertNull(find(remove))
        assertNotNull(find(uiText("Buscar en la web")))
        assertNotNull(find(uiText("Buscar en YouTube")))
        panel.update("example.org/private?token=example")
        render()
        assertFalse(panel.view.isShown)
        panel.close()
        back()
    }

    private fun MainActivity.assertEmptyScreens(store: BrowserStore) {
        fun artwork(width: Int) = layer().nodes().filterIsInstance<android.widget.ImageView>()
            .any { it.drawable != null && it.height == dp(100) && it.width == dp(width) }
        fun caption(value: String) {
            val text = checkNotNull(find(uiText(value))) as TextView
            assertTrue("Visible caption $value", text.height > 0 && text.lineCount > 0)
            assertEquals("Full caption $value", 0, text.layout.getEllipsisCount(text.lineCount - 1))
        }
        browserList(false, store) { fail("Unexpected navigation") }
        render()
        assertTrue(artwork(102))
        caption("Pulsa + para añadir tu primer sitio web")
        back()
        browserList(true, store) { fail("Unexpected navigation") }
        render()
        assertTrue(artwork(100))
        caption("Aún no has visitado ningún sitio web")
        assertNull(find(uiText("Seleccionar para borrar")))
        back()
        quickSiteList(store) { fail("Unexpected navigation") }
        render()
        assertTrue(artwork(100))
        caption("Elige sitios de tus marcadores o añade una dirección HTTPS.")
        back()
        val tab = BrowserTab()
        var secureWindow = false
        tabPicker(listOf(tab), tab, { fail("Unexpected tab switch") }, { fail("Unexpected new tab") },
            { fail("Unexpected close") }, { secureWindow = it }) {}
        render()
        val pager = layer().nodes().filterIsInstance<androidx.viewpager.widget.ViewPager>().single()
        pager.setCurrentItem(1, false)
        render()
        assertTrue(secureWindow)
        assertTrue(artwork(100))
        caption("No hay pestañas abiertas.")
        back()
        assertFalse(secureWindow)
    }

    @Test fun emptyListsUseLocalArtworkAndFullCaptionsInNightMode() = isolated { assertEmptyScreens(it) }

    @Test
    @Config(sdk = [35], qualifiers = "es-w320dp-h568dp-port-notnight-xhdpi")
    fun emptyListsRemainReadableWithANarrowDaytimeScreen() = isolated { assertEmptyScreens(it) }
}
