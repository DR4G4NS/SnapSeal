package org.snapseal.nativeapp

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Run only on an idle unmetered phone. Open the actual SnapSeal browser, not a
 * test WebView client. Temporary history. The default public run uses a fresh
 * profile. Only the explicit signed cases use an already open X session,
 * with public IDs fixed below and no reading of account details or cookies. */
@RunWith(AndroidJUnit4::class)
class XPublicWindowTest {
    private fun View.visible(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@visible)
        if (this@visible is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).visible())
    }

    /** Check only fixed UI states before navigating to a public post. The
     * script never returns labels, links, history, tokens or account data. */
    private fun landing(screen: ActivityScenario<MainActivity>, window: BrowserWindow): Int {
        val state = java.util.concurrent.atomic.AtomicInteger()
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var signedOutSince = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            // The initial HTML can show a login link while the hydrated app restores a session.
            when (state.getAndSet(0)) {
                1 -> return 1
                2 -> {
                    val now = SystemClock.elapsedRealtime()
                    if (signedOutSince == 0L) signedOutSince = now
                    if (now - signedOutSince >= 2_000L) return 2
                }
                else -> signedOutSince = 0L
            }
            screen.onActivity {
                val view = window.web ?: return@onActivity
                val address = view.url?.takeIf(::xPage) ?: return@onActivity
                when (android.net.Uri.parse(address).path) {
                    "/login", "/i/flow/login" -> state.set(2)
                    "/", "/home" -> view.evaluateJavascript("""(function(){
                        if(location.hostname!=="x.com" || !/^\/(?:home)?$/.test(location.pathname)) return 0;
                        const present=selector=>Array.from(document.querySelectorAll(selector))
                            .some(el=>el.getClientRects().length && !el.closest('article,[aria-hidden=true]'));
                        if(present('[data-testid="loginButton"],a[href="/login"],a[href="/i/flow/login"],a[href="/i/flow/signup"],[data-testid="signupButton"]')) return 2;
                        if(present('[data-testid="AppTabBar_Notifications_Link"],a[href="/notifications"],a[href="/compose/post"],[data-testid="SideNav_AccountSwitcher_Button"],[data-testid="AppTabBar_Profile_Link"],[data-testid="SideNav_NewTweet_Button"]')) return 1;
                        const buttons=document.querySelectorAll('a,button,[role=link],[role=button]');
                        for(let n=0;n<Math.min(96,buttons.length);n++){
                            const btn=buttons[n];
                            if(!btn.getClientRects().length || btn.closest('article,[aria-hidden=true]')) continue;
                            if(/^(?:iniciar sesión|inicia sesión|log in|sign in|entrar)$/i.test(btn.innerText.trim())) return 2;
                        }
                        return 0;
                    })()""") { answer ->
                        if (answer == "1" || answer == "2") state.compareAndSet(0, answer.toInt())
                    }
                }
            }
            SystemClock.sleep(150)
        }
        return state.get().takeIf { it == 1 } ?: 0
    }

    @Test fun isolatedReaderResolvesTheSelectedPublicAttachment() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val mode = InstrumentationRegistry.getArguments().getString("xReader")
        assumeTrue(mode in setOf("post", "video", "replay", "replay-video"))
        val ctx = inst.targetContext
        assumeTrue(ctx.publicFixtureWifi() && PrivateProfile.supported())
        val replay = mode?.startsWith("replay") == true
        val base = if (replay) "https://x.com/SpaceX/status/2077785645645209727"
            else "https://x.com/NASA/status/1902118174591521056"
        val post = checkNotNull(xPermalink(if (mode?.endsWith("video") == true) "$base/video/1" else base))
        val report = File(ctx.cacheDir, "x-reader.tsv")
        report.writeText("stage\tms\n")
        val start = SystemClock.elapsedRealtime()
        val visible = kotlinx.coroutines.runBlocking {
            XPublicReader.resolve(ctx, post, post.slot) { stage, ms ->
                report.appendText("$stage\t$ms\n")
            }
        }
        report.appendText("selected\t${SystemClock.elapsedRealtime() - start}\n")
        val video = checkNotNull(visible).videos.single()
        assertTrue(post.samePost(video.post))
        assertEquals(post.slot, video.post.slot)
        assertTrue(video.sources.isNotEmpty())
        assertEquals(replay, video.replay != null)
    }

    @Test fun oneTapOnThePublicPostShowsRealVideoQualitiesWithoutEnqueuing() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val mode = InstrumentationRegistry.getArguments().getString("xWindow")
        assumeTrue(mode in setOf("public", "public-nasa", "public-video", "public-replay-video",
            "signed-nasa", "signed-replay", "signed-video"))
        val existing = mode?.startsWith("signed-") == true
        assumeTrue(!existing || ctx.packageName == "org.snapseal.nativeapp.qa")
        assumeTrue(ctx.publicFixtureWifi() && (existing || PrivateProfile.supported()))
        val url = if (mode in setOf("public-nasa", "signed-nasa", "public-video", "signed-video"))
            "https://x.com/NASA/status/1902118174591521056"
        else JSONArray(inst.context.assets.open("public_media.json").bufferedReader().use { it.readText() })
            .items().single { it.text("name") == "X" }.text("url")
        val post = checkNotNull(xPermalink(url))
        require(url == "https://x.com/SpaceX/status/2077785645645209727" ||
            url == "https://x.com/NASA/status/1902118174591521056")
        val initial = ctx.app.queue.items.value
        assumeTrue(initial.none { it.downloading })
        val report = File(ctx.cacheDir, "x-window.tsv")
        report.writeText("event\tms\tqualities\n")
        val profile = if (existing) null else PrivateProfile()
        val name = "window-test-" + UUID.randomUUID()
        val store = BrowserStore(ctx.getSharedPreferences(name, Context.MODE_PRIVATE))
        val previous = ctx.app.engine.timings
        val early = InstrumentationRegistry.getArguments().getString("xEarly") == "true"
        val repeat = InstrumentationRegistry.getArguments().getString("xRepeat") == "true"
        val reused = java.util.concurrent.atomic.AtomicBoolean(false)
        val cold = java.util.concurrent.atomic.AtomicBoolean(false)
        val adapter = java.util.concurrent.atomic.AtomicBoolean(false)
        ctx.app.engine.timings = { stage, _ ->
            if (stage == "adapter") adapter.set(true)
            if (stage == "x-public") cold.set(true)
            if (stage == "x-reused") reused.set(true)
        }
        val quality = Regex("""(?i)\b(\d{3,4})p\b""")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                lateinit var window: BrowserWindow
                var start = SystemClock.elapsedRealtime()
                fun elapsed() = SystemClock.elapsedRealtime() - start
                val publicPage = post.url + if (mode?.endsWith("-video") == true) "/video/1" else "?s=20"
                val fromHome = existing || InstrumentationRegistry.getArguments().getString("fromHome") == "true"
                screen.onActivity { a ->
                    a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    window = BrowserWindow(a, store, makeWeb = { activity ->
                        WebView(activity).also { if (profile != null) check(profile.attach(it)) }
                    })
                    window.start(if (fromHome) "https://x.com/" else publicPage)
                }
                if (fromHome) {
                    val status = landing(screen, window)
                    report.appendText("landing-navigation\t${elapsed()}\t$status\n")
                    if (existing) assumeTrue("X no confirmó una sesión activa en este navegador", status == 1)
                    else assertNotEquals("El perfil temporal no debe tener sesión", 1, status)
                    start = SystemClock.elapsedRealtime()
                    screen.onActivity { window.navigate(publicPage) }
                }
                var expected = emptySet<String>()
                var buttonDeadline = 22_000L
                var tapped = -1L
                var button = -1L
                var shown = false
                var redirected = false
                while (elapsed() < (if (tapped < 0) buttonDeadline else tapped + 48_000L)) {
                    screen.onActivity { a ->
                        val current = window.web?.url
                        if (fromHome && current != null && xPage(current) &&
                            android.net.Uri.parse(current).path in listOf("/", "/home", "/i/flow/login", "/login") &&
                            elapsed() < 12_000 && tapped < 0) return@onActivity
                        if (current != null && current != "about:blank" && !post.samePost(xPermalink(current))) {
                            redirected = true
                            return@onActivity
                        }
                        val root = a.findViewById<View>(android.R.id.content)
                        if (tapped < 0) {
                            if (!post.samePost(xPermalink(window.active.entry.url))) return@onActivity
                            val label = a.uiText("Formatos de descarga")
                            val badge = root.visible().firstOrNull { it.isClickable && it.width > 0 &&
                                it.contentDescription?.toString()?.startsWith(label) == true } ?: return@onActivity
                            if (button < 0) {
                                button = elapsed()
                                report.appendText("button\t$button\t0\n")
                            }
                            if (!early && "(" !in badge.contentDescription.toString()) return@onActivity
                            val coords = IntArray(2)
                            badge.getLocationInWindow(coords)
                            assertTrue(coords[0] + badge.width / 2 > root.width / 2)
                            assertTrue(coords[1] + badge.height / 2 > root.height / 2)
                            tapped = elapsed()
                            val prefix = if (expected.isEmpty()) "" else "repeat-"
                            report.appendText("${prefix}tap\t$tapped\t0\n")
                            assertTrue(badge.performClick())
                        } else {
                            val choices = root.visible().filterIsInstance<TextView>().flatMap { view ->
                                quality.findAll(view.text).map { it.groupValues[1] }
                            }.toSet()
                            if (choices.isNotEmpty() && root.visible().filterIsInstance<TextView>().any {
                                    it.text.toString() == a.uiText("Descargar") && it.isEnabled && it.isClickable
                                }) {
                                val prefix = if (expected.isEmpty()) "" else "repeat-"
                                report.appendText("${prefix}formats\t${elapsed()}\t${choices.size}\n")
                                if (repeat && expected.isEmpty()) {
                                    expected = choices
                                    a.back()
                                    assertTrue(window.isCurrent())
                                    buttonDeadline = elapsed() + 8_000L
                                    tapped = -1L
                                } else {
                                    if (repeat) assertEquals(expected, choices)
                                    shown = true
                                }
                            }
                        }
                    }
                    if (shown || redirected) break
                    SystemClock.sleep(60)
                }
                assertEquals(initial, ctx.app.queue.items.value)
                assertFalse("La muestra redirigió fuera de la publicación pública", redirected)
                assertTrue("No apareció la flecha", button >= 0L)
                assertTrue("No se pudo pulsar la flecha de la publicación", tapped >= 0L)
                assertTrue("Faltaron calidades seleccionables en el panel de descarga", shown)
                if (repeat) report.appendText("reused\t0\t${if (reused.get()) 1 else 0}\n")
                report.appendText("adapter\t0\t${if (adapter.get()) 1 else 0}\n")
                report.appendText("public-reader\t0\t${if (cold.get()) 1 else 0}\n")
                if (InstrumentationRegistry.getArguments().getString("nativeOnly") == "true")
                    assertFalse("Usó compatibilidad", adapter.get())
            }
        } finally {
            ctx.app.engine.timings = previous
            inst.runOnMainSync { profile?.release() }
            ctx.deleteSharedPreferences(name)
        }
    }
}
