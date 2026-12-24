package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*

/** Synthetic top-level navigation in a real WebView with networking off.
 * Only the per-test browser store is discarded when the scenario closes. */
abstract class BrowserPageHarness {
    internal fun article(id: String, video: String, caption: String = "Vídeo de prueba") =
        """<article data-testid="tweet"><a href="/Example/status/$id"><time>12</time></a>
           <div data-testid="tweetText">$caption</div>
           <div data-testid="videoPlayer">$video</div></article>"""
    internal fun video(url: String) = """<video preload="none" src="$url" width="300" height="180"></video>"""
    internal fun View.all(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@all)
        if (this@all is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).all())
    }
    internal fun MainActivity.nodes() = findViewById<View>(android.R.id.content).all()
    internal fun MainActivity.badge(count: Boolean = true): View? {
        val text = uiText("Formatos de descarga")
        return nodes().firstOrNull {
            val label = it.contentDescription?.toString().orEmpty()
            it.isClickable && it.width > 0 && label.startsWith(text) && (!count || label.contains("("))
        }
    }
    internal class Session(val browser: BrowserWindow, val scenario: ActivityScenario<MainActivity>) {
        fun waitFor(label: String, check: MainActivity.() -> Boolean) {
            val limit = SystemClock.elapsedRealtime() + 8500L
            do {
                var found = false
                scenario.onActivity { found = it.check() }
                if (found) return
                SystemClock.sleep(45)
            } while (SystemClock.elapsedRealtime() < limit)
            // Synthetic pages only. Distinguish an out-of-date WebView URL from
            // a stale badge or a missing DOM mutation when a device provider differs.
            var detail = ""
            val done = CountDownLatch(1)
            scenario.onActivity {
                val web = browser.web
                val page = browser.active.entry.url
                detail = "entry=" + page.substringAfter("x.com") +
                    " web=" + web?.url?.substringAfter("x.com")
                if (web == null) done.countDown() else web.evaluateJavascript(
                    "[location.pathname,document.querySelectorAll('video').length]") { info ->
                    detail += " document=$info"
                    done.countDown()
                }
            }
            done.await(1, TimeUnit.SECONDS)
            fail("$label ($detail)")
        }
        fun scan(includeSources: Boolean = true): BrowserSources {
            val latch = CountDownLatch(1)
            var found: BrowserSources? = null
            scenario.onActivity {
                val player = checkNotNull(browser.web)
                player.scanPublicPage(checkNotNull(player.url), includeSources) {
                    found = it
                    latch.countDown()
                }
            }
            assertTrue("El WebView no respondió", latch.await(8, TimeUnit.SECONDS))
            return checkNotNull(found)
        }
        fun evaluate(code: String) {
            val finished = CountDownLatch(1)
            var signal: String? = null
            scenario.onActivity {
                checkNotNull(browser.web).evaluateJavascript(
                    "(function(){try { $code; return 'ok'; } catch(e){ return e.name; }})();"
                ) { signal = it; finished.countDown() }
            }
            assertTrue(finished.await(6, TimeUnit.SECONDS))
            assertEquals("No se pudo ejecutar el cambio de página sintético", "\"ok\"", signal)
        }
    }
    internal fun fixture(
        page: String, markup: String, beforeLoad: (Session.() -> Unit)? = null, delivered: String = page,
        beforeFinish: Boolean = false, inspectHtml: (suspend (VisibleHtml) -> Media)? = null,
        run: Session.() -> Unit
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "browser_x_" + UUID.randomUUID()
        val store = BrowserStore(context.getSharedPreferences(name, Context.MODE_PRIVATE))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var window: BrowserWindow
                var load: (() -> Unit)? = null
                scenario.onActivity { activity ->
                    window = BrowserWindow(activity, store,
                        inspectHtml = inspectHtml ?: activity.app.engine::inspectVisibleHtml) { view, _ ->
                        view.settings.blockNetworkLoads = true
                        if (beforeFinish) {
                            // A public page can display a playable video while still waiting for
                            // subresources. Keep the real start and commit events, withhold finish.
                            val client = view.webViewClient
                            view.webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) =
                                    client.onPageStarted(view, url, favicon)
                                override fun onPageCommitVisible(view: WebView, url: String) =
                                    client.onPageCommitVisible(view, url)
                                override fun doUpdateVisitedHistory(view: WebView, url: String?, reload: Boolean) =
                                    client.doUpdateVisitedHistory(view, url, reload)
                            }
                        }
                        val html = """<!doctype html><html><head><title>Local</title>
                          <meta name="viewport" content="width=device-width, initial-scale=1.0"></head>
                          <body>$markup</body></html>"""
                        load = { view.loadDataWithBaseURL(delivered, html, "text/html", "utf-8", delivered) }
                        if (beforeLoad == null) load?.invoke()
                    }
                    window.start(page)
                }
                val session = Session(window, scenario)
                if (beforeLoad != null) {
                    beforeLoad.invoke(session)
                    scenario.onActivity { checkNotNull(load).invoke() }
                }
                session.waitFor("La página local no terminó de cargar") {
                    window.web?.url == delivered && window.web?.title == "Local" && window.web?.progress == 100
                }
                session.run()
            }
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
