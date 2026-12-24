package org.snapseal.nativeapp

import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient.FileChooserParams
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The picker, URI metadata and callbacks are fixtures. No external application receives anything. */
@RunWith(AndroidJUnit4::class)
class BrowserWebTest {
    private val page = "https://form.invalid:8443/attach?lang=es"
    private val photo = Uri.parse("content://fixture.invalid/media/first")
    private val video = Uri.parse("content://fixture.invalid/media/second")
    private val spec = checkNotNull(browserAttachmentSpec(
        listOf("image/png", "video/mp4"), FileChooserParams.MODE_OPEN_MULTIPLE, false))

    private inner class Fixture(activity: MainActivity) {
        var samePage = true
        var opened = 0
        var unregistered = 0
        var inspected = 0
        var answer: ((List<Uri>) -> Unit)? = null
        val replies = arrayListOf<List<Uri>?>()
        val flow = BrowserAttachments(activity, BrowserMediaPicker { _, result ->
            opened++
            answer = result
            return@BrowserMediaPicker { unregistered++ }
        }) { uri ->
            inspected++
            when (uri) {
                photo -> BrowserAttachment(uri, "Descargar.png", "image/png", 7L)
                video -> BrowserAttachment(uri, "Fragmento.mp4", "video/mp4", 9L)
                else -> null
            }
        }
        fun request(pageUrl: String = page, filter: BrowserAttachmentSpec = spec) {
            flow.choose(pageUrl, filter, { samePage }) { replies.add(it?.toList()) }
        }
    }

    private fun MainActivity.overlay(): View {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return root.getChildAt(root.childCount - 1)
    }

    private fun View.match(label: String): View? {
        if (visibility != View.VISIBLE) return null
        if (this is TextView && text.toString() == label || contentDescription == label) return this
        if (this is ViewGroup) for (i in childCount - 1 downTo 0) {
            getChildAt(i).match(label)?.let { return it }
        }
        return null
    }

    private fun MainActivity.tap(label: String) {
        var target = checkNotNull(overlay().match(uiText(label))) { "Missing $label" }
        while (!target.isClickable) target = target.parent as View
        assertTrue(target.performClick())
    }

    private fun ActivityScenario<MainActivity>.await(label: String, ready: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 6_000
        var complete = false
        while (!complete && SystemClock.elapsedRealtime() < end) {
            onActivity { complete = ready(it) }
            if (!complete) SystemClock.sleep(40)
        }
        assertTrue(label, complete)
    }

    @Test fun folderOwnProviderAndNonContentUrisAreRejectedBeforeReading() {
        val app = "org.snapseal.nativeapp"
        assertTrue(pickerUriAllowed(photo, app))
        val folder = DocumentsContract.buildTreeDocumentUri("fixture.invalid", "opaque-123")
        assertFalse(pickerUriAllowed(folder, app))
        for (uri in listOf("file:///tmp/one.png", "https://fixture.invalid/a.png", "content:///untrusted",
            "content://$app.apk/sharing/video.mp4", "content://$app/media/other", "content://fixture.invalid",
            "content://user@fixture.invalid/photo")) {
            assertFalse(uri, pickerUriAllowed(Uri.parse(uri), app))
        }
    }

    @Test fun chosenMediaAreReturnedOnceAndOnlyAfterTheSecondConfirmation() {
        lateinit var sample: Fixture
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                sample = Fixture(host)
                sample.request()
                assertNotNull(host.overlay().match("https://form.invalid:8443"))
                assertNull(host.overlay().match(page))
                assertEquals(0, sample.opened)
                host.tap("Elegir")
                assertEquals(1, sample.opened)
                assertTrue(sample.replies.isEmpty())
                checkNotNull(sample.answer)(listOf(photo, video, photo))
            }
            scenario.await("review of both synthetic files") { host ->
                host.overlay().match("Descargar.png") != null && host.overlay().match("Fragmento.mp4") != null
            }
            scenario.onActivity { host ->
                assertEquals(1, sample.unregistered)
                assertEquals(2, sample.inspected)
                assertTrue(sample.replies.isEmpty())
                assertNotNull(host.overlay().match("https://form.invalid:8443"))
                host.tap("Adjuntar")
                checkNotNull(sample.answer)(listOf(video))
                sample.flow.cancel()
                assertEquals(listOf(photo, video), sample.replies.single())
            }
        }
    }

    @Test fun cancellingAtEitherPromptAndLeavingTheDocumentNeverHandsOverFiles() {
        lateinit var sample: Fixture
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                sample = Fixture(host)
                sample.request()
                host.back()
                assertEquals(0, sample.opened)
                assertNull(sample.replies.single())
                sample.request()
                host.tap("Elegir")
                checkNotNull(sample.answer)(listOf(photo))
            }
            scenario.await("attachment review") { it.overlay().match("Descargar.png") != null }
            scenario.onActivity { host ->
                host.tap("Cancelar")
                sample.request()
                host.tap("Elegir")
                val stale = checkNotNull(sample.answer)
                sample.samePage = false
                stale(listOf(photo))
                assertEquals(3, sample.replies.size)
                assertEquals(1, sample.inspected)
                sample.samePage = true
                sample.request()
                host.tap("Elegir")
                sample.flow.cancel()
                checkNotNull(sample.answer)(listOf(photo))
                assertEquals(3, sample.unregistered)
                assertEquals(4, sample.replies.size)
                assertTrue(sample.replies.all { it == null })
            }
        }
    }

    @Test fun invalidRequestsAndMixedInvalidResultsAreRejectedAsAWhole() {
        lateinit var sample: Fixture
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                sample = Fixture(host)
                sample.request("https://form.invalid/login")
                assertNull(sample.replies.single())
                assertEquals(0, sample.opened)
                sample.request()
                host.tap("Elegir")
                checkNotNull(sample.answer)(listOf(photo, Uri.parse("file:///other.png")))
                sample.request()
                host.tap("Elegir")
                checkNotNull(sample.answer)((1..11).map { Uri.parse("content://fixture.invalid/media/$it") })
                sample.request(filter = checkNotNull(browserAttachmentSpec(
                    listOf("image/*"), FileChooserParams.MODE_OPEN, false)))
                host.tap("Elegir")
                checkNotNull(sample.answer)(listOf(video))
            }
            scenario.await("refused media type") { sample.replies.size == 4 }
            assertEquals(1, sample.inspected)
            assertTrue(sample.replies.all { it == null })
        }
    }

    @Test fun newWindowShowsDestinationAndRequiresConsentInBothProfiles() {
        val target = "https://other.invalid:9443/gallery?id=4"
        var opened = 0
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                host.confirmBrowserWindow("file:///local", false) { opened++ }
                assertEquals(0, opened)
                host.confirmBrowserWindow(target, false) { opened++ }
                assertNotNull(host.overlay().match(host.uiText("¿Abrir el enlace en otra pestaña?")))
                assertNotNull(host.overlay().match("https://other.invalid:9443"))
                assertNotNull(host.overlay().match("/gallery"))
                host.tap("Cancelar")
                host.confirmBrowserWindow(target, true) { opened++ }
                assertNotNull(host.overlay().match(host.uiText("¿Abrir el enlace en otra pestaña de incógnito?")))
                assertEquals(0, opened)
                host.tap("Abrir")
                assertEquals(1, opened)
            }
        }
    }

    @Test fun filePromptRequiresConsentAndNeverLoadsTheExternalUri() {
        var accepted = 0
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val sample = "https://files.invalid:8443/public/"
                val names = listOf(Triple("Test.pdf", "application/pdf", "Abrir con"),
                    Triple("Test.mp4", "video/mp4", "Ver formatos"),
                    Triple("Test.png", "image/png", "Ver foto"))
                for ((name, mime, button) in names) {
                    val file = checkNotNull(browserPublicFile(sample + name, mime))
                    host.browserFilePrompt(file) { accepted++ }
                    assertNotNull(host.overlay().match("https://files.invalid:8443"))
                    assertNotNull(host.overlay().match(name))
                    assertNotNull(host.overlay().match(mime))
                    assertNotNull(host.overlay().match(host.uiText(button)))
                    host.tap("Cancelar")
                }
                assertEquals(0, accepted)
                val doc = checkNotNull(browserPublicFile(sample + "Test.pdf", "application/pdf"))
                host.browserFilePrompt(doc) { accepted++ }
                host.tap("Abrir con")
                assertEquals(1, accepted)
            }
        }
    }
}
