package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryVaultSearchTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private fun View.foregroundMatch(matches: (View) -> Boolean): View? {
        if (visibility != View.VISIBLE ||
            importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return null
        if (matches(this)) return this
        if (this is ViewGroup) for (index in childCount - 1 downTo 0) {
            getChildAt(index).foregroundMatch(matches)?.let { return it }
        }
        return null
    }

    private fun View.caption(value: String): View? =
        foregroundMatch { it is TextView && it.text.toString() == value }

    private fun createPicture(type: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.CYAN)
            val output = ByteArrayOutputStream()
            check(bitmap.compress(type, 96, output))
            return output.toByteArray()
        } finally { bitmap.recycle() }
    }

    @Test fun searchIsConfinedToTheUnlockedFixture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "vault-search-test-$id")
        val alias = "${context.packageName}.vault.search.test.$id"
        val prefs = "vault-search-test-tries-$id"
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val pin = "842016"
        check(root.canonicalFile.parentFile == context.cacheDir.canonicalFile && root.mkdir())
        try {
            val storage = VaultStorage(root, alias)
            val session = storage.create(pin.toCharArray())
            val images = listOf("Mis archivos.png" to Bitmap.CompressFormat.PNG,
                "Segunda.jpeg" to Bitmap.CompressFormat.JPEG)
            runBlocking {
                for ((name, format) in images) {
                    val data = createPicture(format)
                    val file = Transfer(UUID.randomUUID().toString(), name.substringBeforeLast('.'), "",
                        Format("Photo", "fixture", false), size = data.size.toLong(), extension = name.substringAfterLast('.'))
                    storage.save(file, session) { data.inputStream() }
                }
            }
            val settings = context.getSharedPreferences(prefs, Context.MODE_PRIVATE)
            val local = listOf("Árbol", "Nube").mapIndexed { index, title ->
                Transfer(UUID.randomUUID().toString(), title, "", Format("PNG", "local", false),
                    stage = Stage.DONE, progress = 100, uri = "content://example.invalid/$id/$index", extension = "png")
            }
            val picture = createPicture(Bitmap.CompressFormat.PNG)
            var previous = 0
            activity.scenario.onActivity { screen ->
                previous = screen.window.attributes.flags and secure
                VaultScreen(screen.files, storage, settings, available = { local }, readPublic = {
                    check(it in local)
                    picture.inputStream()
                }).show()
                val decor = screen.window.decorView
                for (digit in pin) checkNotNull(decor.caption(digit.toString())).performClick()
            }
            val end = SystemClock.elapsedRealtime() + 12_000
            var unlocked = false
            while (!unlocked && SystemClock.elapsedRealtime() < end) {
                activity.scenario.onActivity { screen ->
                    unlocked = screen.window.decorView.foregroundMatch {
                        it.contentDescription == screen.uiText("Ajustes de la Bóveda")
                    } != null
                }
                if (!unlocked) SystemClock.sleep(70)
            }
            assertTrue("Synthetic vault did not unlock", unlocked)
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                checkNotNull(decor.foregroundMatch { it.contentDescription == screen.uiText("Bloquear archivos") })
                    .performClick()
                for (kind in listOf("Vídeo", "Música", "Foto")) {
                    assertTrue(decor.caption(screen.uiText(kind)) != null)
                }
                assertTrue(decor.foregroundMatch { it.contentDescription == screen.uiText("Buscar archivos") } == null)
                var photo = checkNotNull(decor.caption(screen.uiText("Foto")))
                while (!photo.isClickable) photo = photo.parent as View
                photo.performClick()
                assertNotNull(decor.caption(screen.uiText("Añadir archivos locales")))
                val field = decor.foregroundMatch { it is EditText } as EditText
                field.setText("nube")
                field.setText("arbol")
            }
            fun waitPicker(count: Int) {
                val timeout = SystemClock.elapsedRealtime() + 5_000
                while (SystemClock.elapsedRealtime() < timeout) {
                    var ready = false
                    activity.scenario.onActivity { screen ->
                        val grid = screen.window.decorView.foregroundMatch { it is GridView } as? GridView
                        ready = grid != null && grid.count == count && grid.numColumns == 3 && grid.childCount == count &&
                            grid.getChildAt(0).contentDescription == "Árbol" &&
                            grid.foregroundMatch { it is ImageView && it.drawable is BitmapDrawable } != null
                    }
                    if (ready) return
                    SystemClock.sleep(40)
                }
                fail("Vault picker did not show $count generated images")
            }
            waitPicker(1)
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                val grid = decor.foregroundMatch { it is GridView } as GridView
                assertTrue(grid.getChildAt(0).performClick())
                assertNotNull(decor.caption(screen.uiText("Bloquear (1)")))
                (decor.foregroundMatch { it is EditText } as EditText).setText("")
            }
            waitPicker(2)
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                assertNotNull(decor.caption(screen.uiText("Bloquear (1)")))
                checkNotNull(decor.foregroundMatch { it.contentDescription == screen.uiText("Seleccionar todo") })
                    .performClick()
                assertNotNull(decor.caption(screen.uiText("Bloquear (2)")))
                screen.back()
                assertEquals(secure, screen.window.attributes.flags and secure)
                var tab = checkNotNull(decor.caption(screen.uiText("Foto")))
                while (!tab.isClickable) tab = tab.parent as View
                tab.performClick()
            }
            val limit = SystemClock.elapsedRealtime() + 8_000
            var decoded = false
            while (!decoded && SystemClock.elapsedRealtime() < limit) {
                activity.scenario.onActivity { screen ->
                    val gallery = screen.window.decorView.foregroundMatch { it is GridView } as? GridView
                    if (gallery != null) {
                        assertEquals(3, gallery.numColumns)
                        assertEquals(2, gallery.count)
                        decoded = gallery.foregroundMatch { it is ImageView && it.drawable is BitmapDrawable } != null
                    }
                }
                if (!decoded) SystemClock.sleep(60)
            }
            assertTrue("Expected an in-memory preview of an encrypted image", decoded)
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                val grid = decor.foregroundMatch { it is GridView } as GridView
                assertTrue(grid.getChildAt(0).performLongClick())
                val one = screen.getString(R.string.lib_count_selected, 1)
                assertTrue(decor.caption(one) != null)
                assertTrue(decor.caption(screen.uiText("Desbloquear")) != null)
                assertTrue(decor.caption(screen.uiText("Eliminar")) != null)
                checkNotNull(decor.foregroundMatch { it.contentDescription == screen.uiText("Seleccionar todo") })
                    .performClick()
                assertTrue(decor.caption(screen.getString(R.string.lib_count_selected, 2)) != null)
                checkNotNull(decor.foregroundMatch { it.contentDescription == screen.uiText("Cancelar selección") })
                    .performClick()
                assertTrue(decor.caption(screen.uiText("Desbloquear")) == null)
                assertEquals(secure, screen.window.attributes.flags and secure)
            }
            assertEquals(2, storage.list(session).entries.size)
            fun waitVisible(predicate: (View) -> Boolean) {
                val timeout = SystemClock.elapsedRealtime() + 5000L
                var visible = false
                while (!visible && SystemClock.elapsedRealtime() < timeout) {
                    activity.scenario.onActivity { screen ->
                        visible = screen.window.decorView.foregroundMatch(predicate) != null
                    }
                    if (!visible) SystemClock.sleep(40)
                }
                assertTrue("Private gallery did not render", visible)
            }
            waitVisible { it is GridView && it.childCount > 0 }
            activity.scenario.onActivity { screen ->
                val grid = screen.window.decorView.foregroundMatch { it is GridView } as GridView
                grid.getChildAt(0).performClick()
            }
            waitVisible { it is LibraryZoom && it.drawable != null }
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                val pager = decor.foregroundMatch { it is ViewPager } as ViewPager
                assertEquals(2, pager.adapter?.count)
                assertEquals(secure, screen.window.attributes.flags and secure)
                assertTrue(decor.foregroundMatch { it.contentDescription == screen.uiText("Compartir") } == null)
                val viewer = checkNotNull(decor.foregroundMatch { it is LibraryZoom })
                viewer.performClick()
                assertTrue(decor.foregroundMatch { it.contentDescription == screen.uiText("Desbloquear") } == null)
                viewer.performClick()
                assertTrue(decor.foregroundMatch { it.contentDescription == screen.uiText("Desbloquear") } != null)
                pager.setCurrentItem(1, false)
                assertTrue(decor.caption(screen.getString(R.string.lib_photo_position, 2, 2)) != null)
                screen.back()
            }
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                checkNotNull(decor.foregroundMatch { it.contentDescription == screen.uiText("Buscar archivos") })
                    .performClick()
                val search = decor.foregroundMatch { it is EditText } as EditText
                assertTrue(search.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
                assertEquals(secure, screen.window.attributes.flags and secure)
            }
            fun query(value: String, expected: String?, absent: String) {
                activity.scenario.onActivity { screen ->
                    val field = screen.window.decorView.foregroundMatch { it is EditText } as EditText
                    field.setText(value)
                }
                // ListView recycles its children in the next traversal, after the text watcher.
                val timeout = SystemClock.elapsedRealtime() + 4_000L
                var matched = false
                while (!matched && SystemClock.elapsedRealtime() < timeout) {
                    activity.scenario.onActivity { screen ->
                        val decor = screen.window.decorView
                        matched = decor.caption(expected ?: screen.uiText("Sin resultados")) != null &&
                            decor.caption(absent) == null
                    }
                    if (!matched) SystemClock.sleep(40)
                }
                assertTrue("Private search did not update the visible rows", matched)
            }
            query("mIs ArCHivos", "Mis archivos", "Segunda")
            query(".JPEG", "Segunda", "Mis archivos")
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                var row = checkNotNull(decor.caption("Segunda"))
                while (!row.isClickable) row = row.parent as View
                row.performClick()
                val pager = decor.foregroundMatch { it is ViewPager } as ViewPager
                assertEquals("Search preview must not expose other files", 1, pager.adapter?.count)
                screen.back()
            }
            query(id, null, "Segunda")
            assertFalse(settings.all.toString().contains(id))

            // Use only the fixture gallery. Cancelling must keep the current
            // photo. Removing one synthetic image must leave its neighbour open
            // and the originating search must no longer show the deleted row.
            query("", "Segunda", id)
            fun press(key: String, screen: MainActivity) {
                val decor = screen.window.decorView
                checkNotNull(decor.foregroundMatch { it.contentDescription == screen.uiText(key) }).performClick()
            }
            activity.scenario.onActivity { screen ->
                var row = checkNotNull(screen.window.decorView.caption("Segunda"))
                while (!row.isClickable) row = row.parent as View
                assertTrue(row.performClick())
            }
            waitVisible { it is LibraryZoom && it.drawable != null }
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                assertTrue(decor.caption("Segunda") != null)
                press("Desbloquear", screen)
                checkNotNull(decor.caption(screen.uiText("Cancelar"))).performClick()
                assertTrue(decor.caption("Segunda") != null)
                press("Eliminar", screen)
                screen.back()
                assertTrue(decor.caption("Segunda") != null)
            }
            assertEquals(2, storage.list(session).entries.size)
            waitVisible { it is LibraryZoom && it.drawable != null }
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                val pager = decor.foregroundMatch { it is ViewPager } as ViewPager
                assertEquals(2, pager.adapter?.count)
                assertTrue(decor.caption("Segunda") != null)
                press("Eliminar", screen)
                checkNotNull(decor.caption(screen.uiText("Eliminar"))).performClick()
            }
            waitVisible { it is LibraryZoom && it.drawable != null }
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                val pager = decor.foregroundMatch { it is ViewPager } as ViewPager
                assertEquals(1, pager.adapter?.count)
                assertTrue(decor.caption("Mis archivos") != null)
                assertEquals(secure, screen.window.attributes.flags and secure)
                screen.back()
            }
            waitVisible { it is TextView && it.text.toString() == "Mis archivos" }
            activity.scenario.onActivity { screen ->
                val decor = screen.window.decorView
                assertTrue(decor.caption("Segunda") == null)
                val field = decor.foregroundMatch { it is EditText } as EditText
                assertTrue(field.text.isEmpty())
                field.setText(id)
            }
            activity.scenario.moveToState(Lifecycle.State.CREATED)
            activity.scenario.moveToState(Lifecycle.State.RESUMED)
            activity.scenario.onActivity { screen ->
                assertTrue(screen.window.decorView.caption(id) == null)
                assertEquals(previous, screen.window.attributes.flags and secure)
            }
            assertEquals("Mis archivos", storage.list(session).entries.single().task.title)
        } finally {
            root.deleteRecursively()
            context.deleteSharedPreferences(prefs)
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(alias)) deleteEntry(alias)
            }
        }
    }
}
