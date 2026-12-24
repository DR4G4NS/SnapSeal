package org.snapseal.nativeapp

import android.os.SystemClock
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The WebView uses local markup with networking disabled. Real global
 * window state, style changes and the Android back stack are exercised. */
@RunWith(AndroidJUnit4::class)
class BrowserXReturnDeviceTest : BrowserPageHarness() {
    private val post = "https://x.com/Example/status/7012356"
    private val direct = "https://video.twimg.com/ext_tw_video/7012300/pu/vid/avc1/1280x720/visible.mp4?tag=12"

    private fun Session.assertFirstTap() {
        val item = scan().media.single().xVideo!!
        assertEquals(post, item.post.url)
        assertEquals(direct, item.sources.single().url)
        scenario.onActivity { assertTrue(checkNotNull(it.badge()).performClick()) }
        waitFor("No se abrió el selector del vídeo visible") {
            nodes().filterIsInstance<TextView>().any { it.text.toString().contains("720p") }
        }
    }

    @Test fun aMountedPlayerCanBecomeVisibleWithoutAnyChangeOfSizeOrLocation() {
        val markup = """<style>.parked{visibility:hidden}</style>
            <section id="stage" class="parked">${article("7012356", video(direct))}</section>"""
        fixture("https://x.com/home", markup) {
            // Wait past the initial page and observer notifications. No scroll,
            // URL change, media event or node insertion follows this point.
            SystemClock.sleep(1_400)
            assertTrue(scan().media.isEmpty())
            scenario.onActivity { assertNull(it.badge(false)) }
            evaluate("document.getElementById('stage').classList.remove('parked');")
            waitFor("Falta Descargar al revelar el reproductor sin cambiar su tamaño") { badge() != null }
            assertFirstTap()
        }
    }

    @Test fun hidingThePlayerWithOpacityDropsTheActionUntilItIsVisibleAgain() {
        fixture("https://x.com/Example/media", article("7012356", video(direct))) {
            waitFor("Falta la acción inicial del perfil") { badge() != null }
            SystemClock.sleep(1_200)
            evaluate("document.querySelector('article').style.opacity='0';")
            waitFor("Persistió Descargar para un vídeo transparente") { badge(false) == null }
            assertTrue(scan().media.isEmpty())
            evaluate("document.querySelector('article').style.removeProperty('opacity');")
            waitFor("No regresó Descargar tras quitar la transparencia") { badge() != null }
            assertFirstTap()
        }
    }

    @Test fun returningFromAnotherActivityAfterLoginRescansTheCurrentVideo() {
        fixture("https://x.com/i/flow/login?redirect_after_login=%2Fhome",
            """<form><input type="password"></form><main></main>""") {
            assertTrue(scan().blocked)
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            evaluate("""document.querySelector('form').hidden=true;
                history.replaceState({}, '', '/home');
                document.querySelector('main').innerHTML=${JSONObject.quote(article("7012356", video(direct)))};""")
            waitFor("No se detectó el vídeo al regresar desde el acceso simulado") { badge() != null }
            evaluate("history.pushState({}, '', '/Example/status/7012356');")
            waitFor("Se conserva la dirección de Inicio") { browser.active.entry.url == post }
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitFor("El vídeo perdió su acción al volver a la pestaña") { badge() != null }
            assertFirstTap()
        }
    }

    /** Reproduce the signed-in viewer's missing public playlist without
     * accessing an account. The local player is offline. The fallback is
     * restricted to the same fixed public samples as XPublicWindowTest. */
    @Test fun offlineViewerCanRecoverItsSourceFromThePublicPermalink() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val mode = InstrumentationRegistry.getArguments().getString("xReader")
        assumeTrue(mode == "chooser" || mode == "chooser-replay")
        val blank = mode == "chooser-replay"
        assumeTrue(ctx.publicFixtureWifi() && PrivateProfile.supported())
        val target = if (blank) "https://x.com/SpaceX/status/2077785645645209727/video/1"
            else "https://x.com/NASA/status/1902118174591521056/video/1"
        val html = if (blank) """<main><div role="dialog" aria-modal="true"></div></main>"""
            else """<article data-testid="tweet"><a href="$target"><time>12</time></a>
            <div data-testid="videoPlayer">${video("blob:https://x.com/local")}</div></article>"""
        val report = File(ctx.cacheDir, "x-viewer.tsv")
        report.writeText("event\tms\tqualities\n")
        val initial = ctx.app.queue.items.value
        val engine = ctx.app.engine
        val previous = engine.timings
        try {
            fixture(target, html) {
                waitFor("Falta la acción del visor") { badge(!blank) != null }
                if (blank) assertTrue(scan().media.isEmpty())
                else assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
                var count = 0
                val start = SystemClock.elapsedRealtime()
                engine.timings = { stage, ms ->
                    if (stage in setOf("x-source", "x-sole", "adapter", "x-public", "native"))
                        report.appendText("$stage\t$ms\t0\n")
                }
                scenario.onActivity { assertTrue(checkNotNull(it.badge(!blank)).performClick()) }
                val quality = Regex("""\b\d{3,4}p\b""")
                val end = start + 24_000
                while (SystemClock.elapsedRealtime() < end && count == 0) {
                    scenario.onActivity { host ->
                        val fields = host.nodes().filterIsInstance<TextView>().toList()
                        if (fields.any { it.text.toString() == host.uiText("Descargar") && it.isClickable && it.isEnabled })
                            count = fields.flatMap { quality.findAll(it.text).map { m -> m.value } }.distinct().size
                    }
                    if (count == 0) SystemClock.sleep(60)
                }
                report.appendText("formats\t${SystemClock.elapsedRealtime()-start}\t$count\n")
                assertTrue("El visor no ofreció las calidades del adjunto", count > 0)
                assertFalse(report.readText().contains("adapter\t"))
                assertEquals(initial, ctx.app.queue.items.value)
            }
        } finally {
            engine.timings = previous
        }
    }

    @Test fun aLateResponseRequiresTheOriginalWebViewAndTheSamePublication() {
        fixture(post, article("7012356", video(direct))) {
            val target = checkNotNull(xPermalink(post))
            lateinit var selected: XTabSelection
            scenario.onActivity { selected = XTabSelection(checkNotNull(browser.web), target, post) }
            runBlocking { selected.confirm() }
            evaluate("""history.pushState({}, "", "/Example/status/9600712");
                document.querySelector('article').remove()""")
            assertThrows(XPostChanged::class.java) { runBlocking { selected.confirm() } }
            scenario.onActivity { it.select(0) }
            assertThrows(XPostChanged::class.java) { runBlocking { selected.confirm() } }
        }
    }

    @Test fun aFeedResponseExpiresWhenItsArticleIsRecycledAtTheSameAddress() {
        val home = "https://x.com/home"
        fixture(home, article("7012356", video(direct))) {
            val target = checkNotNull(xPermalink(post))
            lateinit var selected: XTabSelection
            scenario.onActivity { selected = XTabSelection(checkNotNull(browser.web), target, home) }
            runBlocking { selected.confirm() }
            evaluate("""document.querySelector('a').setAttribute('href','/Example/status/9600712');""")
            assertThrows(XPostChanged::class.java) { runBlocking { selected.confirm() } }
        }
    }

    @Test fun aLateConfirmationNeverMovesToAnAlbumNeighbourOrSignInPage() {
        val link = "$post/video/1"
        fixture(post, article("7012356", video(direct))) {
            val target = checkNotNull(xPermalink(link))
            lateinit var selected: XTabSelection
            scenario.onActivity { selected = XTabSelection(checkNotNull(browser.web), target, link) }
            runBlocking { selected.confirm() }
            evaluate("""history.pushState({}, "", "/Example/status/7012356/video/2");""")
            assertThrows(XPostChanged::class.java) { runBlocking { selected.confirm() } }
            evaluate("""history.pushState({}, "", "/i/flow/login");
                document.body.innerHTML='<form><input type="password"></form>'""")
            assertThrows(ProtectedMedia::class.java) { runBlocking { selected.confirm() } }
        }
    }

    @Test fun canonicalPostCanConfirmOnlyOneUnnumberedAttachment() {
        fixture(post, article("7012356", video(direct))) {
            val selected = checkNotNull(xPermalink("$post/video/1"))
            val stable = XStableSelection(selected)
            assertNull(stable.fromPage(scan()))
            val match = checkNotNull(stable.fromPage(scan())).videos.single()
            assertEquals(selected, match.post)
            assertEquals(direct, match.sources.single().url)
            evaluate("""const a=document.querySelector("article");
                a.insertAdjacentHTML('beforeend','<a hidden href="/Example/status/7012356/photo/2">photo</a>');""")
            repeat(2) { assertNull(stable.fromPage(scan())) }
            evaluate("""document.querySelector('a[hidden]').remove();
                document.querySelector('article').insertAdjacentHTML('beforeend','<video hidden></video>');""")
            repeat(2) { assertNull(stable.fromPage(scan())) }
        }
    }

    @Test fun unlabelledQuotedMediaNeverInheritTheMainTimestamp() {
        val nested = """<div data-testid="quoteTweet">
            <div data-testid="videoPlayer">${video(direct)}</div>
            <img src="https://pbs.twimg.com/media/QuoteAsset.jpg" width="160" height="100">
            </div>"""
        fixture(post, """<article data-testid="tweet"><a href="$post"><time>12</time></a>$nested</article>""") {
            val result = scan()
            assertTrue("Se asoció el vídeo de la cita a la publicación principal", result.media.isEmpty())
            assertTrue("Se asoció la foto de la cita a la publicación principal", result.pictures.isEmpty())
            evaluate("""document.querySelector('[data-testid=quoteTweet]').remove();
                document.querySelector('article').insertAdjacentHTML('beforeend', ${JSONObject.quote(video(direct))});""")
            waitFor("Falta el vídeo que sí pertenece al artículo") { badge() != null }
            assertFirstTap()
        }
    }
}
