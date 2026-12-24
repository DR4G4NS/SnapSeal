package org.snapseal.nativeapp

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.EditText
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** All interactive tests use an isolated preference file and do not load web content. */
@RunWith(AndroidJUnit4::class)
class BrowserTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val example = BrowserEntry("https://example.org/watch?v=123", "Página de prueba", quick = true)

    private fun isolated(test: (BrowserStore) -> Unit) {
        val context = instrumentation.targetContext
        val name = "browser_test_" + UUID.randomUUID()
        val data = BrowserStore(context.getSharedPreferences(name, Context.MODE_PRIVATE))
        try { test(data) } finally { context.deleteSharedPreferences(name) }
    }

    private fun MainActivity.overlay(): View {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return root.getChildAt(root.childCount - 1)
    }

    private fun View.match(wanted: String): View? {
        if (visibility != View.VISIBLE) return null
        if (contentDescription?.toString() == wanted || this is TextView && text.toString() == wanted)
            return this
        if (this is ViewGroup) {
            for (i in 0 until childCount) getChildAt(i).match(wanted)?.let { return it }
        }
        return null
    }

    private fun View.tap(wanted: String) {
        var node = requireNotNull(match(wanted)) { "Falta el control $wanted" }
        while (!node.isClickable) node = node.parent as View
        assertTrue(node.performClick())
    }

    private fun View.fieldByHint(wanted: String): EditText? {
        if (this is EditText && hint?.toString() == wanted) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) getChildAt(index).fieldByHint(wanted)?.let { return it }
        }
        return null
    }

    @Test fun internationalHomesAreExplicitAndKeepTheSameSite() {
        val choices = mapOf("Youku" to "https://www.youku.tv/", "iQIYI" to "https://www.iq.com/")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                for ((name, url) in choices) {
                    val site = sites.single { it.name == name }
                    assertEquals(site, siteForUrl(url))
                    var opened = ""
                    val grid = a.siteGrid(listOf(site), { opened = it })
                    a.push(grid)
                    val tile = checkNotNull(grid.match(name)).parent as View
                    assertTrue(tile.performLongClick())
                    assertEquals("", opened)
                    a.overlay().tap(a.uiText("Versión internacional"))
                    assertEquals(url, opened)
                    a.back()
                }
            }
        }
    }

    @Test fun referenceDirectoryStaysLocalAndOffersTheCurrentCatalogEntry() {
        val opened = mutableListOf<String>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.siteCatalog { opened += it }
                activity.overlay().tap(activity.uiText("Más sitios"))
                val filter = requireNotNull(activity.overlay().fieldByHint(activity.uiText("Buscar por nombre o alias")))
                filter.setText("musically")
                assertNull(activity.overlay().match("Kill Virus"))
                activity.overlay().tap("Musical.ly")
                val record = activity.referenceCatalog().search("musically").single()
                assertNotNull(activity.overlay().match(activity.uiText(record.notice)))
                activity.overlay().tap(activity.uiFormat("Ver {0} en el directorio", "TikTok"))
                assertNotNull(activity.overlay().match("TikTok"))
                val mainQuery = requireNotNull(activity.overlay().fieldByHint(activity.uiText("Buscar sitio o escribir URL")))
                mainQuery.setText("Vid.me")
                assertNull(activity.overlay().match(activity.uiText("Abrir dirección")))
                mainQuery.onEditorAction(EditorInfo.IME_ACTION_GO)
                assertNotNull(activity.overlay().match(activity.uiText("Histórico")))
                assertTrue(opened.isEmpty())
                activity.pop()
                activity.pop()
            }
        }
    }

    @Test fun referenceFormatsRequireAButtonPressAndKeepTheExactPublicUrl() {
        val submitted = mutableListOf<String>()
        val synthetic = ReferenceCatalog("""[
            {"name":"Example","url":"","aliases":["Original"],"status":"manual"},
            {"name":"Short","url":"","aliases":["short.example.org"],"status":"short"}
        ]""")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.referenceSheet(synthetic.search("Original").single(), synthetic,
                    alternative = { fail("Se abrió una alternativa") }, openPage = { fail("No permitido") },
                    resolve = { submitted += it })
                val input = requireNotNull(activity.overlay().fieldByHint(activity.uiText("Enlace HTTPS público")))
                val submit = activity.uiText("Ver formatos")
                input.setText("https://short.example.org/abc")
                activity.overlay().tap(submit)
                assertTrue(submitted.isEmpty())
                activity.overlay().tap(activity.uiText("Abrir en el navegador"))
                input.setText("https://media.example.org/login?user=test")
                activity.overlay().tap(activity.uiText("Abrir en el navegador"))
                assertTrue(submitted.isEmpty())
                val sample = "https://media.example.org/art.mp4?id=1"
                input.setText(sample)
                input.onEditorAction(EditorInfo.IME_ACTION_DONE)
                assertTrue(submitted.isEmpty())
                activity.overlay().tap(submit)
                assertEquals(listOf(sample), submitted)
            }
        }
    }

    @Test fun catalogAndAliasesMatchTheShortcuts() {
        val json = instrumentation.context.assets.open("sites_catalog.json")
            .bufferedReader().use { it.readText() }
        val all = JSONArray(json).items()
        val direct = all.filter { it.text("status") == "direct" }
        fun fixtures(asset: String) = instrumentation.context.assets.open(asset).bufferedReader().use {
            JSONArray(it.readText().removePrefix("\uFEFF")).items().map { row -> row.getString("name") }
        }
        assertEquals(42, direct.size)
        assertEquals(fixtures("public_media.json"), sites.take(39).map { it.name })
        assertEquals(fixtures("open_music.json"), sites.drop(39).map { it.name })
        assertEquals(listOf("Shazam", "Deezer", "Spotify"), sites.filter { it.extractor == "OpenMusic" }.map { it.name })
        assertEquals(sites.map { it.url }, direct.map { it.text("url") })
        assertEquals(sites.map { it.name }, direct.map { it.text("name") })
        assertEquals(sites.size, sites.distinctBy { it.url }.size)
        assertTrue(all.filterNot { it in direct }.all { it.text("url").isEmpty() })
        sites.forEach {
            assertEquals(it.url, webUrl(it.url))
            assertEquals(it, siteForUrl(it.url))
            assertTrue(it.name, instrumentation.targetContext.getDrawable(it.icon) != null)
        }
        direct.zip(sites).forEach { (row, site) ->
            assertEquals(site.extractor, row.text("engine"))
            val aliases = row.getJSONArray("aliases")
            assertEquals(site.aliases, (0 until aliases.length()).map { aliases.getString(it) })
        }
        assertEquals("X", siteForUrl("https://mobile.twitter.com/status/5")?.name)
        assertEquals("Pinterest", siteForUrl("https://pin.it/abc")?.name)
        assertEquals("YouTube", siteForUrl("https://youtu.be/abc")?.name)
        assertEquals("YouTube", siteForUrl("https://www.youtube.com/watch?v=abc")?.name)
        assertEquals("YouTube Shorts", siteForUrl("https://www.youtube.com/shorts/abc")?.name)
        assertEquals("Instagram Reels", siteForUrl("https://www.instagram.com/reel/abc/")?.name)
        assertNull(siteForUrl("https://youtube.com.example.org/falso"))
    }

    @Test fun filtersUnsafeLinksAndNonMediaDownloads() {
        listOf("javascript:alert(1)", "file:///test", "content://provider/item", "http://example.org",
            "https://user:password@example.org", "https://127.0.0.1/test", "https://host.local/",
            "https://example.org/download%2Eapk", "https://example.org:70000/", "blob:https://example.org/1"
        ).forEach { assertNull(it, webUrl(it)) }
        assertEquals("https://example.org/video", browserInput("example.org/video"))
        assertNull(browserInput("intent://example.org"))
        assertNull(mediaUrl("https://example.org/file.zip"))
        assertNull(mediaUrl("https://example.org/video.mp4", "application/vnd.android.package-archive"))
        assertNotNull(mediaUrl("https://example.org/music.mp3"))
        val rows = """[
          {"url":"https://example.org/song.mp3","kind":"audio"},
          {"url":"https://example.org/song.mp3","kind":"link"},
          {"url":"file:///bad.mp4","kind":"video"},
          {"url":"https://example.org/ads/1","kind":"embedded"},
          {"url":"https://www.youtube.com/embed/example","kind":"embedded"}
        ]"""
        val media = pageMedia(rows, example.url)
        assertEquals(2, media.size)
        assertTrue(media.first().audio)
        assertFalse(media.last().audio)
    }

    @Test fun historyRejectsSessionsAndPrivateVisits() = isolated { store ->
        store.visit(example, privateTab = true)
        store.visit(example.copy(url = "https://example.org/oauth/callback"))
        store.visit(example.copy(url = "https://example.org/video?access_token=synthetic"))
        store.visit(example.copy(url = "https://example.org/video?%74oken=synthetic"))
        store.remember = false
        store.visit(example)
        assertTrue(store.history.isEmpty())
        store.remember = true
        store.visit(example)
        store.visit(example.copy(url = example.url + "#fragment"))
        assertEquals(listOf(example.url), store.history.map { it.url })
        store.saveTabs(listOf(example, example.copy(url = "https://example.org/login")))
        assertEquals(listOf(example.url), store.tabs.map { it.url })
        assertTrue(store.bookmark(example))
        assertTrue(store.bookmark(example.copy(title = "Cambio")))
        assertEquals("Cambio", store.bookmarks.single().title)
        val other = example.copy(url = "https://example.org/2")
        assertTrue(store.bookmark(other))
        assertTrue(store.moveShortcut(example.url, other.url))
        assertEquals(listOf(example.url, other.url), store.bookmarks.map { it.url })
        store.remove(setOf(other.url), false)
        store.clearHistory()
        assertTrue(store.history.isEmpty())
        assertEquals(1, store.bookmarks.size)
    }

    @Suppress("SetJavaScriptEnabled")
    @Test fun webViewRecognizesPublicMarkupWithoutNetworkAccess() {
        val base = "https://snapseal.invalid/"
        val html = """
            <!doctype html><html><head><title>Prueba local</title>
            <meta property="og:image" content="/foto.png">
            <script type="application/ld+json">
              {"@type":"VideoObject","name":"Vídeo local","contentUrl":"/video.mp4"}
            </script></head><body>
            <audio preload="none"><source src="/audio.mp3" type="audio/mpeg"></audio>
            <a href="file:///bad.mp4">Archivo local</a>
            <a href="/download.apk">Ejecutable</a>
            </body></html>
        """.trimIndent()
        val media = AtomicReference<List<WebMedia>>(emptyList())
        val pictures = AtomicReference<List<Clip>>(emptyList())
        val done = CountDownLatch(2)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val profile = PrivateProfile()
                val view = WebView(activity)
                if (PrivateProfile.supported()) assertTrue(profile.attach(view))
                view.settings.apply {
                    blockNetworkLoads = true
                    allowFileAccess = false
                    allowContentAccess = false
                    javaScriptEnabled = true
                }
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (view.url != base || !view.isAttachedToWindow) return
                        view.detectPageMedia(base) { media.set(it); done.countDown() }
                        view.detectPictures(base) { pictures.set(it); done.countDown() }
                    }
                }
                activity.push(view, dispose = {
                    view.stopLoading()
                    view.destroy()
                    profile.release()
                })
                view.loadDataWithBaseURL(base, html, "text/html", "utf-8", base)
            }
            assertTrue("La página de prueba no terminó", done.await(12, TimeUnit.SECONDS))
            assertEquals(setOf(base + "audio.mp3", base + "video.mp4"), media.get().map { it.item.url }.toSet())
            assertEquals(listOf(base + "foto.png"), pictures.get().map { it.cover })
            scenario.onActivity { it.pop() }
        }
    }

    @Suppress("SetJavaScriptEnabled")
    @Test fun rescansWebComponentsAndSkipsRestrictedPlayersWithoutNetworkAccess() {
        val base = "https://snapseal.invalid/"
        val html = """
            <!doctype html><html><head><title>Prueba de controles</title></head>
            <body>
              <video id="test" controls preload="none" poster="/poster.webp" width="360" height="220">
                <source src="/stream.m3u8" type="application/vnd.apple.mpegurl">
              </video>
              <div role="img" style="background-image:url('/gallery.png');width:360px;height:240px"></div>
              <div id="component" style="width:340px;height:240px"></div>
              <div itemscope itemtype="https://schema.org/AudioObject">
                <meta itemprop="name" content="Escuchar">
                <link itemprop="contentUrl" href="/sound.ogg">
              </div>
              <video hidden src="/hidden.mp4" preload="none"></video>
              <a href="/private/movie.mp4">Privado</a>
              <a href="/sample.mp4?token=demo">Sesión</a>
            </body></html>
        """.trimIndent()
        val before = AtomicReference<BrowserSources>()
        val after = AtomicReference<BrowserSources>()
        val restricted = AtomicReference<BrowserSources>()
        val done = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val profile = PrivateProfile()
                val view = WebView(activity)
                if (PrivateProfile.supported()) assertTrue(profile.attach(view))
                view.settings.apply {
                    blockNetworkLoads = true
                    allowFileAccess = false
                    allowContentAccess = false
                    javaScriptEnabled = true
                }
                view.webViewClient = object : WebViewClient() {
                    private var ran = false
                    override fun onPageFinished(view: WebView, url: String) {
                        if (ran || view.url != base || !view.isAttachedToWindow) return
                        ran = true
                        val insert = """
                            document.getElementById('component').attachShadow({mode:'open'}).innerHTML =
                                '<video controls width="320" height="180" preload="none" src="/extra.mp4"></video>';
                        """.trimIndent()
                        val block = "document.getElementById('test').setAttribute('controlslist','nodownload')"
                        view.scanPublicPage(base) { initial ->
                            before.set(initial)
                            view.evaluateJavascript(insert) {
                                view.scanPublicPage(base) { updated ->
                                    after.set(updated)
                                    view.evaluateJavascript(block) {
                                        view.scanPublicPage(base) { denied ->
                                            restricted.set(denied)
                                            done.countDown()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                activity.push(view, dispose = {
                    view.stopLoading()
                    view.destroy()
                    profile.release()
                })
                view.loadDataWithBaseURL(base, html, "text/html", "utf-8", base)
            }
            assertTrue("La prueba local no terminó", done.await(15, TimeUnit.SECONDS))
            val original = setOf(base + "stream.m3u8", base + "sound.ogg")
            assertEquals(original, before.get().media.map { it.item.url }.toSet())
            assertEquals(setOf(base + "poster.webp", base + "gallery.png"), before.get().pictures.map { it.cover }.toSet())
            assertEquals(original + (base + "extra.mp4"), after.get().media.map { it.item.url }.toSet())
            assertEquals(BrowserSources(blocked = true), restricted.get())
            scenario.onActivity { it.pop() }
        }
    }

    @Test fun expandableMediaButtonAndSheetDoNotStartPlaybackOrNavigation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                var opened = 0
                var reviews = 0
                val button = BatchDownloadButton(activity, { opened++ }, { reviews++ })
                button.view.visibility = View.VISIBLE
                val close = activity.uiText("Plegar botón de descarga")
                assertNull(button.view.match(close))
                button.show(4, 2)
                assertNotNull(button.view.match(activity.uiFormat("Descargar ({0})", "4")))
                button.view.tap(close)
                assertNull(button.view.match(close))
                assertTrue(button.view.performLongClick())
                assertTrue(button.view.performClick())
                assertEquals(1, opened)
                assertEquals(1, reviews)
                button.reset()
                button.show(0, 3)
                assertNotNull(button.view.match(activity.uiFormat("{0} imágenes", "3")))
                val media = WebMedia(Clip("https://snapseal.invalid/movie.mp4", "Título local", seconds = 70),
                    audio = false, playing = true, height = 720)
                activity.mediaSheet(example.url, listOf(media), emptyList(), false,
                    proceed = { fail("Se inició una descarga o una reproducción") },
                    retry = { reviews++ }, showTip = { fail("Se abrió otra página") })
                assertNotNull(activity.overlay().match(activity.uiText("Reproduciéndose")))
                assertNotNull(activity.overlay().match("Título local"))
                activity.overlay().tap(activity.uiText("Buscar de nuevo"))
                assertEquals(2, reviews)
            }
        }
    }

    @Test fun shortcutChangesKeepBookmarksAndRejectStaleEdits() = isolated { store ->
        val first = example
        val second = example.copy(url = "https://snapseal.invalid/news", title = "Noticias", quick = false)
        val third = example.copy(url = "https://snapseal.invalid/music", title = "Música")
        for (entry in listOf(first, second, third)) assertTrue(store.bookmark(entry))
        val original = store.bookmarks.filter { it.quick }.map { it.url }
        assertEquals(2, original.size)
        assertFalse(store.arrangeShortcuts(original, listOf(first.url, first.url)))
        assertFalse(store.arrangeShortcuts(original, listOf(second.url)))
        assertTrue(store.arrangeShortcuts(original, original.reversed()))
        assertEquals(original.reversed(), store.bookmarks.filter { it.quick }.map { it.url })
        assertFalse(store.arrangeShortcuts(original, emptyList()))
        store.pinBookmarks(setOf(second.url, third.url), true)
        assertTrue(store.bookmarks.all { it.quick })
        assertTrue(store.arrangeShortcuts(store.bookmarks.map { it.url }, listOf(second.url)))
        assertEquals(second.url, store.bookmarks.single { it.quick }.url)
        assertEquals(3, store.bookmarks.size)
        store.visit(second.copy(title = "Título nuevo"))
        val extra = example.copy(url = "https://snapseal.invalid/extra", title = "Extra")
        store.visit(extra)
        store.bookmarkVisits(setOf(second.url, extra.url))
        assertEquals("Noticias", store.bookmark(second.url)?.title)
        assertEquals(true, store.bookmark(second.url)?.quick)
        assertEquals(false, store.bookmark(extra.url)?.quick)
        assertEquals(4, store.bookmarks.size)
    }

    @Test fun editShortcutsStagesChangesAndCanDiscardOrSaveThem() = isolated { store ->
        val other = example.copy(url = "https://snapseal.invalid/new", title = "Novedades")
        store.bookmark(example)
        store.bookmark(other)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.editQuickSites(store) }
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                a.overlay().tap(a.uiFormat("Quitar {0} de Acceso rápido", other.title))
                assertTrue(store.bookmarks.all { it.quick })
                a.overlay().tap(a.uiText("Deshacer cambios"))
                assertFalse(requireNotNull(a.overlay().match(a.uiText("Guardar"))).isEnabled)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                a.overlay().tap(a.uiFormat("Quitar {0} de Acceso rápido", example.title))
                a.overlay().tap(a.uiText("Guardar"))
                assertEquals(2, store.bookmarks.size)
                assertEquals(other.url, store.bookmarks.single { it.quick }.url)
                a.browserList(false, store) { fail("Se abrió un sitio") }
                a.overlay().tap(a.uiFormat("Más opciones de {0}", a.uiText("Mis sitios web")))
                a.overlay().tap(a.uiText("Seleccionar todo"))
                a.overlay().tap(a.uiText("Añadir a Acceso rápido"))
                assertTrue(store.bookmarks.all { it.quick })
                a.pop()
            }
        }
    }

    @Test fun zoomRespectsLetterboxingAndRecoversAfterExtremeGestures() {
        val image = PhotoTransform()
        val wide = image.move(300, 600, 1200, 300, zoom = 3f, dx = 1000f, dy = 90f)
        assertEquals(300f, wide.x, .001f)
        assertEquals(0f, wide.y, .001f)
        val tall = image.move(600, 300, 300, 1200, zoom = 2f, dx = 80f, dy = -900f)
        assertEquals(0f, tall.x, .001f)
        assertEquals(-150f, tall.y, .001f)
        val left = image.move(300, 300, 300, 300, zoom = 2f, focusX = 30f, focusY = 150f)
        assertEquals(120f, left.x, .001f)
        assertEquals(5f, image.move(300, 300, 300, 300, zoom = 10f).scale, .001f)
        assertEquals(image, tall.move(600, 300, 300, 1200, zoom = 0f))
        assertEquals(image, image.move(600, 0, 100, 1200, zoom = 2f))
        assertEquals(image, image.move(600, 300, 100, 1200, zoom = Float.NaN))
    }

    @Test fun photoPreviewKeepsSelectionAndSavesOnlyTheVisiblePhoto() {
        val first = Clip(example.url, "Una foto", "snapseal.invalid", "https://snapseal.invalid/a.jpg")
        val second = first.copy(title = "Descargar", cover = "https://snapseal.invalid/b.png")
        val selected = mutableSetOf<Int>()
        val saved = mutableMapOf<Int, Transfer>()
        val requests = mutableListOf<Clip>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                a.webPhotoPreview(listOf(first, second), 0, selected, saved,
                    load = { _, _ -> androidx.core.graphics.createBitmap(64, 48) },
                    publish = { item ->
                        requests += item
                        Transfer("sample", item.title, "", Format("PNG", "", false), Stage.DONE, 100)
                    })
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                assertNotNull(a.overlay().match("Una foto"))
                a.overlay().tap(a.uiText("Seleccionar"))
                assertEquals(setOf(0), selected)
                a.overlay().tap(a.uiText("Foto siguiente"))
                assertNotNull(a.overlay().match("Descargar"))
                a.overlay().tap(a.uiText("Seleccionar"))
                assertEquals(setOf(0, 1), selected)
                a.overlay().tap(a.uiText("Descargar foto"))
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                assertEquals(setOf(0), selected)
                assertEquals(setOf(1), saved.keys)
                assertEquals(second.cover, requests.single().cover)
                assertEquals("Descargar - 2", requests.single().title)
                assertNotNull(a.overlay().match(a.uiText("Compartir foto")))
                assertNotNull(a.overlay().match(a.uiText("Ver foto")))
                a.overlay().tap(a.uiText("Foto anterior"))
                assertNotNull(a.overlay().match(a.uiText("Desmarcar")))
                a.pop()
            }
        }
    }

    @Test fun tabFilterAndBackgroundCloseStayInTheChosenGroup() {
        val current = BrowserTab(example)
        val second = BrowserTab(example.copy(title = "Canales", url = "https://channels.invalid/a"))
        val third = BrowserTab(example.copy(title = "Noticias", url = "https://news.invalid/b"))
        val hidden = BrowserTab(example.copy(title = "Reservada", url = "https://private.invalid/a"), true)
        val removed = mutableListOf<BrowserTab>()
        var resumed = false
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                a.tabPicker(listOf(current, second, third, hidden), current,
                    pick = { fail("Se abrió una pestaña") }, create = { fail("Se creó una pestaña") },
                    remove = { removed.addAll(it) }, secure = {}, resume = { resumed = true })
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                a.overlay().tap(a.uiText("Buscar en pestañas"))
                val input = requireNotNull(a.overlay().fieldByHint(a.uiText("Buscar pestañas")))
                input.setText("channels.invalid")
                assertNotNull(a.overlay().match("Canales"))
                assertNull(a.overlay().match("Noticias"))
                a.overlay().tap(a.uiFormat("Cerrar pestaña · {0}", second.entry.title))
                assertEquals(listOf(second), removed)
                assertFalse(resumed)
                assertNotNull(a.overlay().match(a.uiText("Sin coincidencias")))
                a.overlay().tap(a.uiText("Cerrar búsqueda"))
                assertNotNull(a.overlay().match("Noticias"))
                a.overlay().tap(a.uiText("Opciones de pestañas"))
                a.overlay().tap(a.uiText("Cerrar otras pestañas"))
                a.overlay().tap(a.uiText("Cerrar"))
                assertEquals(listOf(second, third), removed)
                assertFalse(resumed)
                assertNotNull(a.overlay().match(example.title))
                a.back()
                assertTrue(resumed)
            }
        }
    }

    @Test fun addressSuggestionsUseOnlyPublicCatalogDataInPrivateTabs() = isolated { store ->
        store.bookmark(example.copy(title = "Cámara crema"))
        store.visit(example.copy(title = "Cámara río", url = "https://river.invalid/abc"))
        val normal = BrowserAddressIndex(store, false)
        assertEquals(listOf("Cámara crema", "Cámara río"), normal.search("camara").map { it.title })
        assertEquals("Cámara río", normal.search("river").single().title)
        for (sensitive in listOf("camara/a", "camara?value=a", "camara#value", "a@camara", "https://camara")) {
            assertTrue(normal.search(sensitive).isEmpty())
        }
        val privateIndex = BrowserAddressIndex(store, true)
        assertTrue(privateIndex.search("camara").isEmpty())
        assertTrue(privateIndex.search("river").isEmpty())
        assertTrue(privateIndex.search("youtube").all { it.site })
        assertEquals("YouTube", privateIndex.search("youtube").first().title)
        store.remember = false
        val paused = BrowserAddressIndex(store, false)
        assertEquals(listOf("Cámara crema"), paused.search("camara").map { it.title })
    }

    @Test fun galleryOnlyOffersDistinctDisplayablePictures() {
        val rows = """[
          {"url":"https://example.org/photo?id=5","kind":"image","width":1280,"height":960},
          {"url":"https://example.org/photo?id=5","kind":"image","width":1280,"height":960},
          {"url":"https://example.org/pixel.gif","kind":"image","width":1,"height":1},
          {"url":"https://example.org/public.png","kind":"link"},
          {"url":"https://example.org/invalid.apk","kind":"image","width":800,"height":600},
          {"url":"https://example.org/bad.svg","kind":"image","width":800,"height":600},
          {"url":"file:///secret.jpg","kind":"link"}
        ]"""
        assertEquals(2, pagePictures(rows, example.url).size)
        assertTrue(pagePictures(rows, "https://example.org/login").isEmpty())
        assertNull(photoUrl("https://example.org/file.jpg", "text/html"))
        assertEquals("https://example.org/path", photoUrl("https://example.org/path", "image/webp"))
    }

    @Test fun bookmarkAndHistoryScreensOpenAndClearTestPages() = isolated { store ->
        val opened = mutableListOf<String>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.browserEdit(example, store = store)
                activity.overlay().tap(activity.uiText("Añadir"))
                assertTrue(store.bookmarks.single().quick)
                activity.browserList(false, store) { opened += it }
                assertNotNull(activity.overlay().match(activity.uiText("Mis sitios web")))
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                activity.overlay().tap(example.title)
                assertEquals(listOf(example.url), opened)
                store.visit(example)
                activity.browserList(true, store) { opened += it }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertNotNull(activity.overlay().match(example.title))
                activity.overlay().tap(activity.uiFormat("Más opciones de {0}", activity.uiText("Historial")))
                activity.overlay().tap(activity.uiText("Borrar historial"))
                activity.overlay().tap(activity.uiText("Eliminar"))
                assertTrue(store.history.isEmpty())
                assertNotNull(activity.overlay().match(activity.uiText("Aún no has visitado ningún sitio web")))
                activity.back()
                activity.browserEdit(example, example.url, store)
                activity.overlay().tap(activity.uiText("Eliminar marcador"))
                activity.overlay().tap(activity.uiText("Eliminar"))
                assertTrue(store.bookmarks.isEmpty())
            }
        }
    }

    @Test fun nativeNewTabAndOverviewDoNotOpenAnyWebsite() = isolated { store ->
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val window = BrowserWindow(activity, store)
                window.start(null)
                assertNull(window.web)
                activity.overlay().tap(activity.uiText("Pestañas"))
                assertNotNull(activity.overlay().match(activity.uiText("Normal")))
                assertNotNull(activity.overlay().match(activity.uiText("Incógnito")))
                activity.overlay().tap(activity.uiText("Nueva pestaña"))
                assertFalse(window.active.privateTab)
                assertNull(window.web)
                activity.back()
                assertTrue(store.history.isEmpty())
                assertTrue(store.tabs.isEmpty())
            }
        }
    }
}
