package org.snapseal.nativeapp

import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.net.toUri
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated source, local fixtures and test-only destination. No chooser or messages are launched. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class StatusGalleryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun MainActivity.overlay(): View {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return root.getChildAt(root.childCount - 1)
    }

    private fun View.find(match: (View) -> Boolean): View? {
        if (visibility != View.VISIBLE) return null
        if (match(this)) return this
        if (this is ViewGroup) for (i in childCount - 1 downTo 0) {
            getChildAt(i).find(match)?.let { return it }
        }
        return null
    }

    private fun View.named(title: String) = find {
        it.contentDescription == title || (it is TextView && it.text.toString() == title)
    }

    private fun MainActivity.tap(label: String) {
        val title = uiText(label)
        var target = checkNotNull(overlay().named(title)) { "Missing button $title" }
        while (!target.isClickable) target = checkNotNull(target.parent as? View)
        check(target.performClick())
    }

    private fun ActivityScenario<MainActivity>.await(label: String, ready: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 12_000
        var complete = false
        while (!complete && SystemClock.elapsedRealtime() < end) {
            onActivity { complete = ready(it) }
            if (!complete) SystemClock.sleep(50)
        }
        assertTrue(label, complete)
    }

    @Test fun treeIdentityRejectsCrossEditionButDoesNotGuessOpaqueProviderPaths() {
        fun tree(id: String) = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
        val personal = tree("primary:Android/media/com.whatsapp/WhatsApp/Media/.Statuses")
        val business = tree("primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media")
        assertTrue(statusTreeMatches(personal, false))
        assertFalse(statusTreeMatches(personal, true))
        assertFalse(statusTreeMatches(business, false))
        assertTrue(statusTreeMatches(business, true))
        assertFalse(statusTreeMatches(tree("primary:WhatsApp Business"), false))
        assertFalse(statusTreeMatches(tree("primary:WhatsApp/Media"), true))
        assertFalse(statusTreeMatches(tree("primary:WhatsApp/../Media"), false))
        assertFalse(statusTreeMatches(Uri.parse("file:///Media/.Statuses"), false))
        assertFalse(statusTreeMatches(Uri.parse("content://example.invalid/item/23"), false))
        val opaque = DocumentsContract.buildTreeDocumentUri("example.invalid", "opaque-42")
        assertTrue(statusTreeMatches(opaque, false))
        assertTrue(statusTreeMatches(opaque, true))
    }

    @Test fun guideDoesNotScanUntilLinkedAndSelectionBackDoesNotCopy() {
        StatusFixture(context).use { sample ->
            sample.create(video = false)
            sample.unlink(false)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { host ->
                    host.showStatusGallery(sample)
                    assertNotNull(host.overlay().named(host.uiText("Seleccionar carpeta")))
                    checkNotNull(host.overlay().find {
                        it.contentDescription == host.uiText("Cómo guardar estados")
                    }).performClick()
                    assertNotNull(host.overlay().named(host.uiFormat("Abrir {0}", "WhatsApp")))
                    host.back()
                    assertEquals(0, sample.scans)
                    host.tap("WhatsApp Business")
                }
                scenario.await("only the linked work edition is shown") { host ->
                    host.overlay().named("Trabajo") != null && host.overlay().named("Descargar") == null
                }
                scenario.onActivity { host ->
                    assertTrue(checkNotNull(host.overlay().named("Trabajo")).performLongClick())
                    assertNotNull(host.overlay().named(host.uiText("1 seleccionado")))
                    assertNotNull(host.overlay().named(host.uiFormat("Reenviar a {0}", "WhatsApp Business")))
                    host.back()
                    assertNotNull(host.overlay().named(host.uiText("Opciones de estados")))
                    host.back()
                }
                assertTrue(sample.attempts.isEmpty())
                assertTrue(sample.metadata.isEmpty())
                assertTrue(sample.original("Trabajo.png", true).isFile)
            }
        }
    }

    @Test fun mixedViewerOpensPhotoThenPlaysAndSavesOnlyTheCurrentVideo() {
        StatusFixture(context).use { sample ->
            sample.create()
            val originals = runBlocking { sample.read(false) }
            assertEquals(setOf("Descargar", "Película"), originals.map { it.title }.toSet())
            val video = originals.single { !it.image }
            assertTrue(runBlocking { context.localMetadata(video) }.durationMs > 0)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.showStatusGallery(sample) }
                scenario.await("photo tile") { it.overlay().named("Descargar") != null }
                scenario.onActivity { host ->
                    checkNotNull(host.overlay().named("Descargar")).performClick()
                }
                scenario.await("full-size image decoded") { host ->
                    host.overlay().find { it is ImageView && it.contentDescription == "Descargar" &&
                        it.drawable != null } != null
                }
                scenario.onActivity { host ->
                    assertNotNull(host.overlay().named(host.uiFormat("Reenviar a {0}", "WhatsApp")))
                    assertNotNull(host.overlay().named(host.uiText("Guardar estado")))
                    val pager = host.overlay().find { it is ViewPager } as ViewPager
                    pager.setCurrentItem(originals.indexOf(video), false)
                }
                scenario.await("local silent video decoded") { host ->
                    host.overlay().find { it is PlayerView && it.player?.playbackState == Player.STATE_READY &&
                        (it.player?.videoSize?.width ?: 0) > 0 } != null
                }
                scenario.onActivity { it.tap("Guardar estado") }
                scenario.await("video saved") { it.overlay().named(it.uiText("Estado guardado")) != null }
                scenario.onActivity { host ->
                    host.tap("Estado guardado")
                    assertEquals(listOf(video.id), sample.attempts)
                    assertEquals(setOf(video.id), sample.saved(false).keys)
                    host.back()
                    host.back()
                }
            }
        }
    }

    @Test fun batchRetriesOnlyTheFailedCopyAndSavedAlbumSurvivesUnlink() {
        StatusFixture(context).use { sample ->
            sample.create()
            val originals = runBlocking { sample.read(false) }
            val photo = originals.single { it.image }
            val video = originals.single { !it.image }
            sample.failOnce = video.id
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.showStatusGallery(sample) }
                scenario.await("two pending items") { it.overlay().named(it.uiText("Descargar varios")) != null }
                scenario.onActivity { host ->
                    host.tap("Descargar varios")
                    assertTrue(sample.attempts.isEmpty())
                    host.tap(host.uiFormat("Guardar ({0})", "2"))
                }
                scenario.await("retry contains just one item") { host ->
                    host.overlay().named(host.uiFormat("Guardar ({0})", "1")) != null &&
                        sample.saved(false).keys == setOf(photo.id)
                }
                scenario.onActivity { host -> host.tap(host.uiFormat("Guardar ({0})", "1")) }
                scenario.await("both copies available") { host ->
                    host.overlay().named(host.uiText("Guardados")) != null && sample.saved(false).size == 2
                }
                assertEquals(1, sample.attempts.count { it == photo.id })
                assertEquals(2, sample.attempts.count { it == video.id })
                assertTrue(sample.saved(true).isEmpty())
                assertFalse(sample.metadata.toString().contains("content://"))
                val saved = sample.saved(false)
                runBlocking {
                    for (item in originals) {
                        assertFalse(sample.metadata.toString().contains(item.title))
                        val source = sample.original(item.localName)
                        assertTrue(source.isFile)
                        val proof = source.inputStream().use { it.measureCopy(item.size) }
                        val copy = saved.getValue(item.id)
                        assertEquals(item.size, copy.size)
                        context.contentResolver.verifyCopy(copy.uri.toUri(), proof)
                    }
                }

                val scans = sample.scans
                scenario.onActivity { host ->
                    host.tap("Guardados")
                    host.tap("Fotos")
                }
                scenario.await("saved photos only") { host ->
                    host.overlay().named("Descargar") != null && host.overlay().named("Película") == null
                }
                scenario.onActivity { host -> host.tap("Vídeos") }
                scenario.await("saved videos only") { host ->
                    host.overlay().named("Película") != null && host.overlay().named("Descargar") == null
                }
                scenario.onActivity { host ->
                    assertEquals(scans, sample.scans)
                    host.back()
                    host.tap("Opciones de estados")
                    host.tap("Desvincular carpeta")
                    host.tap("Desvincular")
                    assertFalse(sample.linked(false))
                    assertTrue(sample.linked(true))
                    assertNotNull(host.overlay().named(host.uiText("Seleccionar carpeta")))
                    host.tap("Guardados")
                }
                scenario.await("saved items still visible after unlinking") { host ->
                    host.overlay().named("Película") != null && host.overlay().named("Descargar") != null
                }
                scenario.onActivity { host ->
                    assertEquals(scans, sample.scans)
                    host.tap("WhatsApp Business")
                    assertNotNull(host.overlay().named(host.uiText("Aún no hay estados guardados.")))
                    host.back()
                }
                scenario.await("separate business recents") { host -> host.overlay().named("Trabajo") != null }
                scenario.onActivity { it.back() }
                assertTrue(sample.original(photo.localName).isFile && sample.original(video.localName).isFile)
            }
        }
    }
}
