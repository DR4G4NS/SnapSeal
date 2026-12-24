package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Local-only gallery fixtures. Never open WhatsApp, forward data, or alter the downloads collection. */
@RunWith(AndroidJUnit4::class)
class LibraryGalleryTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun View.findLast(match: (View) -> Boolean): View? {
        if (visibility != View.VISIBLE) return null
        if (match(this)) return this
        if (this is ViewGroup) for (index in childCount - 1 downTo 0) {
            getChildAt(index).findLast(match)?.let { return it }
        }
        return null
    }

    private fun waitUntil(ready: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 8_000
        var complete = false
        while (!complete && SystemClock.elapsedRealtime() < end) {
            activity.scenario.onActivity { complete = ready(it) }
            if (!complete) SystemClock.sleep(60)
        }
        assertTrue("The gallery did not reach the expected state", complete)
    }

    private fun png(file: File, color: Int) {
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    @Test fun statusPreviewKeepsNamesAndAvoidsDuplicateSaves() {
        val token = UUID.randomUUID().toString()
        val preferences = "library-status-test-$token"
        val dir = File(context.cacheDir, "sharing/status-test-$token")
        check(dir.canonicalFile.parentFile == File(context.cacheDir, "sharing").canonicalFile && dir.mkdirs())
        try {
            val media = File(dir, "Media").apply { check(mkdir()) }
            val statuses = File(media, ".Statuses").apply { check(mkdir()) }
            val first = File(statuses, "Mis archivos.png")
            val second = File(statuses, "Texto {0}.png")
            png(first, Color.YELLOW)
            png(second, Color.BLUE)
            png(File(statuses, ".oculto.png"), Color.BLACK)
            png(File(media, "externo.png"), Color.RED)
            File(statuses, "nombre.txt").writeText("ignore")
            val items = runBlocking { statusItems(DocumentFile.fromFile(media)) }
            assertEquals(setOf("Mis archivos", "Texto {0}"), items.map { it.title }.toSet())
            val pictures = items.sortedBy { it.title }.map {
                val file = File(statuses, it.localName)
                it.copy(uri = FileProvider.getUriForFile(context, "${context.packageName}.apk", file).toString())
            }
            val prefs = context.getSharedPreferences(preferences, Context.MODE_PRIVATE)
            val personal = StatusCopies(prefs, false)
            val business = StatusCopies(prefs, true)
            val copies = mutableListOf<Transfer>()
            val actions = StatusActions("WhatsApp", "com.whatsapp", { it.id in personal.index(copies) }) { item, done ->
                val file = File(dir, "saved-${copies.size}.png")
                File(statuses, item.localName).copyTo(file)
                val copy = item.copy(id = UUID.randomUUID().toString(),
                    uri = FileProvider.getUriForFile(context, "${context.packageName}.apk", file).toString())
                copies.add(copy)
                personal.remember(item, copy)
                done()
            }
            activity.scenario.onActivity { host ->
                host.openLibraryGallery(pictures[0], pictures, actions)
            }
            waitUntil { host ->
                host.window.decorView.findLast { it is ImageView && it.contentDescription == "Mis archivos" &&
                    it.drawable != null } != null
            }
            activity.scenario.onActivity { host ->
                val decor = host.window.decorView
                checkNotNull(decor.findLast { it.contentDescription == host.uiText("Guardar estado") }).performClick()
                checkNotNull(decor.findLast { it.contentDescription == host.uiText("Estado guardado") }).performClick()
                assertEquals(1, copies.size)
                val pager = decor.findLast { it is ViewPager } as ViewPager
                pager.setCurrentItem(1, false)
            }
            waitUntil { host ->
                host.window.decorView.findLast { it is ImageView && it.contentDescription == "Texto {0}" &&
                    it.drawable != null } != null
            }
            activity.scenario.onActivity { host ->
                host.back()
                host.showLibraryImage(pictures[0], pictures)
            }
            waitUntil { host ->
                host.window.decorView.findLast { it is TextView && it.text == "Mis archivos" } != null
            }
            activity.scenario.onActivity { it.back() }
            assertEquals(copies.single(), personal.index(copies)[pictures[0].id])
            assertTrue(business.index(copies).isEmpty())
            assertFalse(prefs.all.toString().contains("content://"))
            assertFalse(prefs.all.toString().contains("Mis archivos"))
            assertTrue(personal.index(emptyList()).isEmpty())
            assertTrue(prefs.all.isEmpty())
            assertTrue(first.exists() && second.exists())
        } finally {
            context.deleteSharedPreferences(preferences)
            dir.deleteRecursively()
        }
    }
}
