package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** BrowserWindow and its actual toolbar, lifecycle and error sheet. No device
 * settings are altered, no packets are sent, no real browser store is read. */
@RunWith(AndroidJUnit4::class)
class BrowserReconnectDeviceTest {
    private val first = "https://example.org"
    private val second = "https://example.net/other"

    private class Route : BrowserNetwork(null) {
        val states = MutableStateFlow(NetworkReadiness.OFFLINE)
        override fun offline() = states.value == NetworkReadiness.OFFLINE
        override fun state() = states.value
        override fun signals() = states.map { Unit }
    }

    @SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
    private class Document(ctx: Context) : WebView(ctx) {
        val visits = mutableListOf<String>()
        init { settings.blockNetworkLoads = true }
        override fun loadUrl(url: String) {
            visits.add(url)
            webViewClient.onPageStarted(this, url, null)
        }
    }

    private class Frame(val screen: ActivityScenario<MainActivity>, store: BrowserStore, initial: String?) {
        val route = Route()
        lateinit var browserFrame: BrowserWindow
        lateinit var documentView: Document
        init {
            screen.onActivity { activity ->
                browserFrame = BrowserWindow(activity, store, makeWeb = { Document(it).also { v -> documentView = v } }, network = route)
                browserFrame.start(initial)
            }
        }

        fun main(run: MainActivity.() -> Unit) = screen.onActivity { it.run() }
        fun MainActivity.root(): View = findViewById(android.R.id.content)
        fun View.nodes(): Sequence<View> = sequence {
            yield(this@nodes)
            if (this@nodes is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
        }
        fun MainActivity.has(tag: String) = root().findViewWithTag<View>(tag)?.isShown == true
        fun MainActivity.control(label: String) = root().nodes().filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.text.toString() == uiText(label) }
        fun simulateError(target: String = "https://example.org/", method: String = "GET",
                  code: Int = WebViewClient.ERROR_HOST_LOOKUP, redirect: Boolean = false) =
            browserFrame.navigation.error(documentView, target, method, code, redirect)

        fun pickSaved(entry: BrowserEntry) {
            main {
                assertNull(browserFrame.web)
                press(uiText("Pestañas"))
            }
            await { controlNamed(entry.title) != null }
            main { press(entry.title) }
        }

        fun await(condition: MainActivity.() -> Boolean) {
            val start = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - start < 5000) {
                var ready = false
                main { ready = condition() }
                if (ready) return
                SystemClock.sleep(30)
            }
            fail("Expected browser state did not appear")
        }
    }

    private fun isolated(test: (BrowserStore) -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "browserFrame-retry-" + UUID.randomUUID()
        val store = BrowserStore(ctx.getSharedPreferences(name, Context.MODE_PRIVATE))
        try {
            test(store)
        } finally {
            ctx.deleteSharedPreferences(name)
        }
    }

    private fun exercise(
        existing: BrowserEntry? = null, initial: String? = first, expected: BrowserEntry? = existing,
        test: Frame.() -> Unit
    ) = isolated { store ->
        if (existing != null) store.saveTabs(listOf(existing))
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            Frame(screen, store, initial).test()
        }
        assertTrue(store.history.isEmpty())
        assertEquals(listOfNotNull(expected?.stored()), store.tabs)
    }

    @Test fun aFormWithAnAttachmentDoesNotPublishSubsequentTitlesToHistoryOrTabs() {
        exercise {
            main {
                with(browserFrame) {
                    active.sensitiveForm = true
                    changed(first, "Fixture local file", true)
                    assertFalse(active.restoreAddress)
                    changed(second, "Fixture submission", true)
                    assertFalse(active.restoreAddress)
                }
                pop()
            }
        }
    }

    @Test fun nestedWindowsKeepBothChangesAndRefreshThePickerWithoutReloading() = isolated { store ->
        val third = "$first/next"
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            val outer = Frame(screen, store, first)
            outer.main { outer.browserFrame.changed(first, "Outer page", true) }
            val inner = Frame(screen, store, second)
            inner.main {
                inner.browserFrame.changed(second, "Inner page", true)
                pop()
                assertTrue(outer.browserFrame.isCurrent())
                assertEquals(listOf(first), outer.documentView.visits)
                press(uiText("Pestañas"))
            }
            outer.await { controlNamed("Inner page") != null }
            outer.main {
                assertNotNull(controlNamed("Outer page"))
                pop()
                outer.browserFrame.navigate(third)
                outer.browserFrame.changed(third, "Next page", true)
                pop()
            }
        }
        assertEquals(listOf(second, third), store.tabs.map { it.url })
    }

    @Test fun closingATabInAnotherWindowSurvivesALateCallbackAndBothWindowsClosing() = isolated { store ->
        val saved = BrowserEntry(second, "Closed in newer window")
        store.saveTabs(listOf(saved))
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            val outer = Frame(screen, store, first)
            outer.main { outer.browserFrame.changed(first, "Outer page", true) }
            val inner = Frame(screen, store, second)
            inner.main {
                press(uiText("Menú del navegador"))
                press(uiText("Cerrar esta pestaña"))
                assertEquals(listOf(first), store.tabs.map { it.url })
                // The covered WebView can still deliver a final callback.
                outer.browserFrame.changed(first, "Updated title", true)
                pop()
                assertTrue(outer.browserFrame.isCurrent())
                press(uiText("Pestañas"))
            }
            outer.await { controlNamed("Updated title") != null }
            outer.main {
                assertNull(controlNamed(saved.title))
                pop()
                pop()
            }
        }
        assertEquals(listOf("Updated title"), store.tabs.map { it.title })
    }

    @Test fun mergingCannotPublishPrivatePendingOrSensitiveTabsOrResurrectARemovedRow() = isolated { store ->
        val duplicate = BrowserEntry(first, "Same address", time = 1)
        val other = duplicate.copy(time = 2)
        store.saveTabs(listOf(duplicate, other))
        val older = BrowserTabList(store)
        val newer = BrowserTabList(store)
        newer.items.removeAt(0)
        newer.save()
        older.items.first().entry = duplicate.copy(title = "Late event")
        older.items += BrowserTab(BrowserEntry(second, "Private"), privateTab = true)
        older.items += BrowserTab(BrowserEntry(second, "Pending")).apply { restoreAddress = false }
        older.items += BrowserTab(BrowserEntry(second, "Sensitive")).apply { sensitiveForm = true }
        older.save()
        assertEquals(listOf(other), store.tabs)
        assertEquals(4, older.items.size)
    }

    @Test fun aRetryCannotReopenARemotelyClosedTabButAnExplicitNavigationCanStartANewOne() = isolated { store ->
        store.saveTabs(listOf(BrowserEntry(first, "Closed in another window")))
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            val outer = Frame(screen, store, first)
            outer.main { outer.simulateError() }
            val inner = Frame(screen, store, first)
            inner.main {
                press(uiText("Menú del navegador"))
                press(uiText("Cerrar esta pestaña"))
                pop()
                assertTrue(outer.browserFrame.isCurrent())
                outer.browserFrame.navigate(first, allowRetry = false)
                assertEquals(listOf(first), outer.documentView.visits)
                assertTrue(store.tabs.isEmpty())
                outer.browserFrame.navigate(first)
                assertNull(outer.browserFrame.active.reopening)
                assertTrue(store.tabs.isEmpty())
                outer.browserFrame.changed(first, "New page", true)
                pop()
            }
        }
        assertEquals(listOf("New page"), store.tabs.map { it.title })
    }

    @Test fun fullPickerNeverEvictsOrLoadsAnUnrelatedTabAndReusesOnlyAnExplicitMatch() = isolated { store ->
        val entries = (1..BrowserStore.MAX_TABS).map { BrowserEntry("$first/watch?v=$it", "Saved $it") }
        store.saveTabs(entries)
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            for (target in listOf(null, second)) {
                val frame = Frame(screen, store, target)
                frame.await { controlNamed(entries.first().title) != null }
                frame.main {
                    assertNull(frame.browserFrame.web)
                    assertNotNull(controlNamed(entries.last().title))
                    pop()
                    frame.browserFrame.navigate(second)
                    assertNull(frame.browserFrame.web)
                    assertFalse(frame.browserFrame.isCurrent())
                    pop()
                    pop()
                }
                assertEquals(entries, store.tabs)
            }
            val exact = Frame(screen, store, entries.last().url)
            exact.main {
                assertTrue(exact.browserFrame.isCurrent())
                assertEquals(listOf(entries.last().url), exact.documentView.visits)
                pop()
            }
        }
        assertEquals(entries, store.tabs)
        assertTrue(store.history.isEmpty())
    }

    @Test fun aFullPickerCanFreeAPlaceAndSavesTheNewTabOnlyAfterCommit() = isolated { store ->
        val entries = (1..BrowserStore.MAX_TABS).map { BrowserEntry("$first/watch?v=$it", "Saved $it") }
        store.saveTabs(entries)
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            val frame = Frame(screen, store, null)
            frame.await { controlNamed(entries.first().title) != null }
            frame.main {
                press(uiFormat("Cerrar pestaña · {0}", entries.first().title))
                pop()
                assertTrue(frame.browserFrame.isCurrent())
                frame.browserFrame.navigate(second)
                assertEquals(listOf(second), frame.documentView.visits)
                assertEquals(entries.drop(1), store.tabs)
                frame.browserFrame.changed(second, "New page", true)
                pop()
            }
        }
        assertEquals(second, store.tabs.first().url)
        assertEquals(entries.drop(1), store.tabs.drop(1))
    }

    @Test fun reopeningASavedSiteRetriesOnceAndRetainsItsDesktopTabOnFailure() =
        exercise(BrowserEntry(first, "Test fixture", desktop = true)) {
            main {
                assertTrue(browserFrame.active.entry.desktop)
                simulateError()
                assertNotNull(control("Cancelar reintento"))
                assertEquals("Test fixture", browserFrame.active.entry.title)
                route.states.value = NetworkReadiness.READY
            }
            await { documentView.visits.size == 2 }
            main {
                assertEquals(listOf(first, first), documentView.visits)
                route.states.value = NetworkReadiness.OFFLINE
                simulateError()
                assertNull(control("Cancelar reintento"))
                assertTrue(browserFrame.active.entry.desktop)
                assertEquals("Test fixture", browserFrame.active.entry.title)
                assertTrue(browserFrame.active.restoreAddress)
                pop()
            }
        }

    @Test fun selectingASavedTabKeepsItsTitleAfterDnsFailureWithoutReplayingTheGet() {
        val saved = BrowserEntry(first, "Tab from disk", desktop = true)
        exercise(saved, initial = null) {
            pickSaved(saved)
            main {
                assertEquals(listOf(first), documentView.visits)
                simulateError()
                browserFrame.changed("$first/", "Connection error", true)
                assertTrue(has("web-error"))
                assertEquals(saved, browserFrame.active.entry)
                assertTrue(browserFrame.active.restoreAddress)
                assertNull(control("Cancelar reintento"))
                route.states.value = NetworkReadiness.READY
            }
            SystemClock.sleep(150)
            main {
                assertEquals(listOf(first), documentView.visits)
                pop()
            }
        }
    }

    @Test fun closingTheBrowserBeforeFirstCommitKeepsOnlyTheOriginalStoredTab() {
        val saved = BrowserEntry(first, "Original title", desktop = true)
        exercise(saved) {
            main {
                browserFrame.changed("$first/", "Still loading", false)
                assertFalse(browserFrame.active.restoreAddress)
                assertEquals(listOf(first), documentView.visits)
                pop()
            }
        }
        val video = saved.copy(url = "$first/watch?v=123")
        exercise(video, initial = null) {
            pickSaved(video)
            main {
                assertFalse(browserFrame.active.restoreAddress)
                assertEquals(listOf(video.url), documentView.visits)
                pop()
            }
        }
        exercise { main { pop() } }
    }

    @Test fun explicitlyClosingTheTabDuringLoadingDoesNotBringItBack() {
        exercise(BrowserEntry(first, "Closed tab"), expected = null) {
            main {
                press(uiText("Menú del navegador"))
                press(uiText("Cerrar esta pestaña"))
                assertTrue(browserFrame.active.entry.url.isEmpty())
                pop()
            }
        }
    }

    @Test fun pendingRestoreCannotKeepSensitiveDeniedOrSupersededDocuments() {
        val saved = BrowserEntry(first, "Prior document")
        fun reject(change: BrowserWindow.() -> Unit) {
            exercise(saved, expected = null) {
                main {
                    browserFrame.change()
                    pop()
                }
            }
        }
        reject { restrictPage() }
        reject { active.sensitiveForm = true }
        reject { changed("$first/#code=temporary", "Redirect", false) }
        reject { changed("$first/login", "Login", false) }
        reject { navigate(second) }
        assertNull(pendingBrowserTab(saved, first, privateTab = true, sensitive = false))
    }

    @Test fun savedVideoQuerySurvivesTimeoutWithoutAnAutomaticRetry() {
        val saved = BrowserEntry("$first/watch?v=123", "Saved query")
        exercise(saved, initial = saved.url) {
            main {
                simulateError(saved.url, code = WebViewClient.ERROR_TIMEOUT)
                assertTrue(has("web-error"))
                assertEquals(saved, browserFrame.active.entry)
                assertTrue(browserFrame.active.restoreAddress)
                assertNull(control("Cancelar reintento"))
                route.states.value = NetworkReadiness.READY
            }
            SystemClock.sleep(150)
            main {
                assertEquals(listOf(saved.url), documentView.visits)
                pop()
            }
        }
    }

    @Test fun openingShowsANonBlockingHintThenRetriesOneGetOnValidatedUnmeteredNetwork() = exercise {
        await { has("web-wait") }
        main {
            assertFalse(root().findViewWithTag<View>("web-wait").isClickable)
            simulateError()
            assertFalse(has("web-wait"))
            assertTrue(has("web-error"))
            assertNotNull(control("Cancelar reintento"))
            assertEquals(listOf(first), documentView.visits)
            route.states.value = NetworkReadiness.UNSUITABLE
        }
        SystemClock.sleep(150)
        main {
            assertEquals(1, documentView.visits.size)
            route.states.value = NetworkReadiness.READY
        }
        await { documentView.visits.size == 2 }
        main {
            assertEquals(listOf(first, first), documentView.visits)
            assertFalse(has("web-error"))
            route.states.value = NetworkReadiness.OFFLINE
            simulateError()
            assertTrue(has("web-error"))
            assertNull(control("Cancelar reintento"))
            route.states.value = NetworkReadiness.READY
        }
        SystemClock.sleep(150)
        main { assertEquals(2, documentView.visits.size) }
    }

    @Test fun cancelOrBackgroundStopsRetriesAndAllowsManualReload() = exercise {
        main {
            simulateError()
            assertTrue(requireNotNull(control("Cancelar reintento")).performClick())
            assertNull(control("Cancelar reintento"))
            route.states.value = NetworkReadiness.READY
        }
        SystemClock.sleep(150)
        main {
            assertEquals(1, documentView.visits.size)
            requireNotNull(control("Reintentar")).performClick()
            assertEquals(2, documentView.visits.size)
            route.states.value = NetworkReadiness.OFFLINE
            simulateError()
            assertNotNull(control("Cancelar reintento"))
            browserFrame.onPause(this)
            route.states.value = NetworkReadiness.READY
            browserFrame.onResume(this)
        }
        SystemClock.sleep(150)
        main {
            assertTrue(has("web-error"))
            assertNull(control("Cancelar reintento"))
            assertEquals(2, documentView.visits.size)
        }
    }

    @Test fun newAddressAndEnterReplaceTheFailedPageAndIgnoreLateErrors() = exercise {
        main {
            simulateError()
            val bar = root().nodes().filterIsInstance<EditText>().single {
                it.isShown && it.hint.toString() == uiText("Buscar o escribir URL")
            }
            assertTrue(bar.requestFocus())
            bar.setText("http://example.net/other")
            bar.onEditorAction(EditorInfo.IME_ACTION_GO)
            assertEquals(listOf(first, second), documentView.visits)
            assertFalse(has("web-error"))
            assertEquals(second, browserFrame.active.entry.url)
            assertEquals("example.net", bar.text.toString())
            simulateError(first)
            assertFalse(has("web-error"))
            route.states.value = NetworkReadiness.READY
        }
        SystemClock.sleep(150)
        main { assertEquals(listOf(first, second), documentView.visits) }
    }

    @Test fun plainTermsOfferTwoSearchActionsOnlyAfterExplicitUserInput() = exercise {
        main {
            val bar = root().nodes().filterIsInstance<EditText>().single {
                it.isShown && it.hint.toString() == uiText("Buscar o escribir URL")
            }
            assertTrue(bar.requestFocus())
            bar.setText("example.org/sensitive?token=value")
            assertNull(control("Buscar en la web"))
            bar.setText("colibrí verde")
            assertNotNull(control("Buscar en la web"))
            assertNotNull(control("Buscar en YouTube"))
            assertEquals(listOf(first), documentView.visits)
            press(uiText("Buscar en la web"))
            assertEquals("https://www.google.com/search?q=colibr%C3%AD%20verde", documentView.visits.last())
            assertNull(control("Buscar en la web"))
        }
    }

    @Test fun retryAndCancelStayInAScrollableOverlayOnShortScreens() = exercise {
        main {
            simulateError()
            val error = requireNotNull(root().findViewWithTag<android.widget.ScrollView>("web-error"))
            assertTrue(error.isFillViewport)
            assertNotNull(control("Reintentar"))
            assertNotNull(control("Cancelar reintento"))
            error.layoutParams = error.layoutParams.apply { height = dp(96) }
        }
        await { root().findViewWithTag<android.widget.ScrollView>("web-error").canScrollVertically(1) }
    }

    @Test fun noAutomaticReplayForFormRedirectTlsOrValidConnection() = exercise {
        main {
            simulateError(method = "POST")
            assertNull(control("Cancelar reintento"))
            browserFrame.navigate(first)
            simulateError(redirect = true)
            assertNull(control("Cancelar reintento"))
            browserFrame.navigate(first)
            simulateError(code = WebViewClient.ERROR_FAILED_SSL_HANDSHAKE)
            assertNotNull(control("No se pudo establecer una conexión segura con el sitio."))
            assertNull(control("Cancelar reintento"))
            route.states.value = NetworkReadiness.READY
            browserFrame.navigate(first)
            simulateError()
            assertNotNull(control(browserError(WebViewClient.ERROR_HOST_LOOKUP, false)))
            assertNull(control("Cancelar reintento"))
        }
    }
}
