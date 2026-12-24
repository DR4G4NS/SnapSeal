package org.snapseal.nativeapp

import android.content.Intent
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Each series of three instrumentation runs exercises real process restarts.
 * Run only in the dedicated QA app, offline, on the reserved .invalid origin.
 * Check only fixed synthetic markers. Never return or log storage values. */
@RunWith(AndroidJUnit4::class)
class BrowserSessionDeviceTest : BrowserPageHarness() {
    private val origin = "https://snapseal-session.invalid"
    private val sessionKey = "SnapSealFixture"
    private val tabKey = "SnapSealTabFixture"

    private fun requireIsolatedApp() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.packageName == "org.snapseal.nativeapp.qa")
    }

    private val includeLocalStorage get() = InstrumentationRegistry.getArguments()
        .getString("includeLocalStorage") == "true"

    private fun Session.writeMarker(key: String, value: String?) {
        val age = if (value == null) 0 else 600
        val update = when {
            key == sessionKey && !includeLocalStorage -> ""
            value == null -> "localStorage.removeItem('$key')"
            else -> "localStorage.setItem('$key','$value')"
        }
        evaluate("""
            if (location.origin !== '$origin') throw Error();
            document.cookie = '$key=${value.orEmpty()}; Secure; SameSite=Lax; Path=/; Max-Age=$age';
            $update;
        """)
    }

    private fun Session.expectMarker(key: String, value: String?) {
        val expected = value?.let { "'$it'" } ?: "null"
        evaluate("""
            if (location.origin !== '$origin') throw Error();
            const marker = /(?:^|;\s*)$key=([^;]*)/.exec(document.cookie);
            if ((marker ? marker[1] : null) !== $expected) throw { name: 'CookieFixtureMismatch' };
            if (${key != sessionKey || includeLocalStorage} && localStorage.getItem('$key') !== $expected)
                throw { name: 'LocalStorageFixtureMismatch' };
        """)
    }

    private fun Session.closeTab() = scenario.onActivity { screen ->
        screen.press(screen.uiText("Menú del navegador"))
        screen.press(screen.uiText("Cerrar esta pestaña"))
        assertTrue(browser.web == null && browser.active.entry.url.isBlank())
        assertFalse(browser.active.privateTab)
    }

    private fun Session.openTab(privateTab: Boolean) {
        scenario.onActivity { screen ->
            if (privateTab) {
                screen.press(screen.uiText("Menú del navegador"))
                screen.press(screen.uiText("Nueva pestaña de incógnito"))
            }
            assertTrue(browser.active.privateTab == privateTab && browser.web == null)
            // BrowserPageHarness supplies an offline main frame to every new WebView.
            browser.navigate("$origin/tabs")
        }
        waitFor("La pestaña local no terminó de cargar") {
            browser.web?.let {
                it.url == "$origin/tabs" && it.title == "Local" && it.progress == 100 && it.settings.blockNetworkLoads
            } == true
        }
    }

    @Test fun closingTheLastNormalTabRetainsItsCookieAndLocalStorage() {
        requireIsolatedApp()
        fixture("$origin/tabs", "<p>Local</p>") {
            writeMarker(tabKey, "normal")
            expectMarker(tabKey, "normal")
            closeTab()
            openTab(privateTab = false)
            expectMarker(tabKey, "normal")
            writeMarker(tabKey, null)
            expectMarker(tabKey, null)
        }
    }

    @Test fun closingTheLastPrivateTabDiscardsOnlyItsCookieAndLocalStorage() {
        requireIsolatedApp()
        assumeTrue(PrivateProfile.supported())
        fixture("$origin/tabs", "<p>Local</p>") {
            writeMarker(tabKey, "normal")
            expectMarker(tabKey, "normal")
            closeTab()
            openTab(privateTab = true)
            expectMarker(tabKey, null)
            writeMarker(tabKey, "private")
            expectMarker(tabKey, "private")
            closeTab()
            openTab(privateTab = true)
            expectMarker(tabKey, null)
            closeTab()
            openTab(privateTab = false)
            expectMarker(tabKey, "normal")
            writeMarker(tabKey, null)
            expectMarker(tabKey, null)
        }
    }

    @Test fun consecutiveExternalSharesHideThenRestoreTheSameBrowserDocument() = shareTwice(menu = false)

    @Test fun anExternalShareOverTheBrowserMenuPreservesTheLiveDocument() = shareTwice(menu = true)

    private fun shareTwice(menu: Boolean) {
        fixture("$origin/start", "<main>Local</main>") {
            val original = checkNotNull(browser.web)
            evaluate("window.snapSealFixture=42;")
            fun share(text: String) = scenario.onActivity { screen ->
                screen.startActivity(Intent(screen, MainActivity::class.java).setAction(Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            if (menu) {
                scenario.onActivity { it.press(it.uiText("Menú del navegador")) }
                waitFor("No se mostró el menú") {
                    !browser.isCurrent() && controlNamed(uiText("Nueva pestaña")) != null
                }
            }
            share("Texto de prueba")
            waitFor("No se abrió el cuadro para pegar") {
                !original.isShown && nodes().filterIsInstance<TextView>().any { it.text.toString() == "Texto de prueba" }
            }
            scenario.onActivity {
                assertFalse(browser.isCurrent())
                assertTrue(original.isAttachedToWindow)
            }
            share("https://example.org/first.mp4 https://example.org/second.mp4")
            waitFor("No se sustituyó el primer panel") {
                !original.isShown && nodes().filterIsInstance<TextView>().any {
                    it.text.toString() == uiText("Desmarcar todo") || it.text.toString() == uiText("Seleccionar todo")
                }
            }
            scenario.onActivity { it.back() }
            waitFor("La pestaña no se recuperó al volver") { browser.isCurrent() && original.isShown }
            assertSame(original, browser.web)
            evaluate("if(window.snapSealFixture!==42) throw Error()")
        }
    }

    @Test fun persistentSessionSurvivesProcessRestartAndRespectsSignOut() {
        val step = InstrumentationRegistry.getArguments().getString("sessionFixture")
        assumeTrue(step in setOf("write", "read", "cleared"))
        requireIsolatedApp()
        val start = if (step == "write") "/login" else "/home"
        fixture(origin + start, "<p>Local</p>") {
            // loadDataWithBaseURL deliberately retains its history URL for
            // pushState. Navigate to a second offline main frame, like a sign-in
            // redirect. BrowserXReturnDeviceTest covers X's same-document flow.
            fun redirect(path: String) {
                val page = origin + path
                scenario.onActivity {
                    checkNotNull(browser.web).loadDataWithBaseURL(page,
                        "<title>Complete</title>", "text/html", "utf-8", page)
                }
                waitFor("La página local no completó la navegación") {
                    browser.active.entry.url == page && browser.web?.title == "Complete" && browser.web?.progress == 100
                }
            }
            scenario.onActivity { assertFalse(browser.active.privateTab) }
            when (step) {
                "write" -> {
                    writeMarker(sessionKey, null)
                    writeMarker(sessionKey, "present")
                    redirect("/home")
                    expectMarker(sessionKey, "present")
                }
                "read" -> {
                    expectMarker(sessionKey, "present")
                    writeMarker(sessionKey, null)
                    redirect("/logout")
                    expectMarker(sessionKey, null)
                }
                "cleared" -> expectMarker(sessionKey, null)
            }
            scenario.moveToState(Lifecycle.State.CREATED)
            // The cookie check must also pass without a delay. DOM storage is
            // persisted separately by Chromium. Exercise its normal background
            // write in the second series, with no waits in production code.
            if (step != "cleared" && includeLocalStorage) android.os.SystemClock.sleep(6_500L)
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
    }
}
