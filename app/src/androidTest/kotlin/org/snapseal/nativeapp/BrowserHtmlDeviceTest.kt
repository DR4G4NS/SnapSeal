package org.snapseal.nativeapp

import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real button, DOM and selector. Only the HTTP probe is
 * replaced. No network, media file, live account or published download. */
@RunWith(AndroidJUnit4::class)
class BrowserHtmlDeviceTest : BrowserPageHarness() {
    private val page = "https://example.org/news/demo"
    private val block = """<video width="290" height="170" preload="none" controls aria-label="Dos calidades">
        <source data-quality="360p" src="/one/360.mp4" type="video/mp4">
        <source label="720p" src="/one/720.mp4" type="video/mp4">
        <track kind="subtitles" srclang="es" label="Español" src="/one/es.vtt">
        </video>"""
    private val probe = NativeHtml { source, _ ->
        check(source.url in setOf("https://example.org/one/360.mp4", "https://example.org/one/720.mp4"))
        NativeProbe(NativeKind("mp4", false), 65536)
    }

    @Test fun onePlayerTwoQualitiesOneActionAndNoJob() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val initial = ctx.app.queue.items.value
        val calls = AtomicInteger()
        val result = AtomicReference<Media>()
        fixture(page, block, inspectHtml = { player ->
            calls.incrementAndGet()
            checkNotNull(NativeResolver(true, false).declaredPage(player.page, player.files, html = probe))
                .also { result.set(it) }
        }) {
            waitFor("No se reconoció el reproductor con dos calidades") { badge() != null }
            val sources = scan()
            assertEquals(2, sources.html!!.files.size)
            assertEquals(0, calls.get())
            scenario.onActivity { a ->
                val button = checkNotNull(a.badge())
                assertTrue(button.all().filterIsInstance<TextView>().any { it.text == a.uiText("Descargar") })
                assertTrue(button.performClick())
            }
            waitFor("La pulsación abrió una lista de archivos en vez de las calidades") {
                val labels = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                labels.any { it.contains("720p") } && labels.any { it.contains("360p") }
            }
            assertEquals(1, calls.get())
            val media = result.get()
            assertEquals("https://example.org/one/es.vtt", media.subtitles.single().url)
            val static = runBlocking {
                NativeResolver(true, false).declaredPage(page, PageMedia.parse(block, page), html = probe)
            }!!
            assertEquals(static.clip.pageSource, media.clip.pageSource)
            assertEquals(static.formats, media.formats)
            assertEquals(initial, ctx.app.queue.items.value)
        }
    }

    @Test fun unrelatedPlayersAndRestrictionsNeverBecomeOptionsForOneVideo() {
        val second = """<video src="/two/720.mp4" width="280" height="150" preload="none"></video>"""
        fixture(page, block + second) {
            assertNull(scan().html)
            evaluate("""document.querySelectorAll('video')[1].remove()""")
            assertNotNull(scan().html)
            for (attr in listOf("data-download-allowed", "data-private", "data-drm", "data-login-required")) {
                val v = if (attr == "data-download-allowed") "false" else "true"
                evaluate("""document.querySelector('video').setAttribute('$attr','$v')""")
                val restricted = scan()
                assertTrue(attr, restricted.blocked)
                assertNull(restricted.html)
                evaluate("""document.querySelector('video').removeAttribute('$attr')""")
            }
            evaluate("""document.querySelector('video').setAttribute('controlslist','nodownload')""")
            assertTrue(scan().blocked)
        }
    }

    @Test fun oneFileWithCaptionKeepsOnlyItsPublicLanguage() {
        val html = """<video src="/one/360.mp4" preload="none" width="300" height="160">
            <track src="/one/en.vtt" srclang="en">
            <track src="/one/secret.vtt?token=no" srclang="es">
            <track src="/one/es.vtt" kind="metadata" srclang="es">
        </video>"""
        fixture(page, html) {
            val player = checkNotNull(scan().html)
            val text = player.files.single().html!!.player.captions.single()
            assertEquals("en", text.language)
            assertEquals("https://example.org/one/en.vtt", text.url)
        }
    }
}
