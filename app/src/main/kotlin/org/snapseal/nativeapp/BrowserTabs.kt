package org.snapseal.nativeapp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Space
import androidx.core.graphics.createBitmap
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.viewpager.widget.ViewPager
import androidx.viewpager.widget.PagerAdapter
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

internal class BrowserTab(
    var entry: BrowserEntry = BrowserEntry("", "Nueva pestaña"),
    val privateTab: Boolean = false
) {
    // The mobile landing page currently renders an empty shell. Use the
    // built-in desktop view only for this exact shortcut or typed origin.
    // A manual choice always wins, including when retrying the page.
    private var autoDesktop = false
    private var manualMode = entry.desktop
    fun chooseDesktop(value: Boolean) {
        manualMode = true
        autoDesktop = false
        entry = entry.copy(desktop = value)
    }
    fun displayFor(address: String): Boolean {
        if (manualMode) return entry.desktop
        if (address.equals("https://www.tudou.com/", true) || address.equals("https://www.tudou.com", true))
            autoDesktop = true
        else if (autoDesktop && !browserHost(address).equals("www.tudou.com", true))
            autoDesktop = false
        return autoDesktop
    }

    val session = BrowserSession(privateTab)
    var state: Bundle? = null
    var preview: Bitmap? = null
    var allowPreview = false
    var sensitiveForm = false
    var restoreAddress = true
    var reopening: BrowserEntry? = null
    fun savedEntry(): BrowserEntry? = when {
        privateTab || sensitiveForm -> null
        restoreAddress -> entry.stored()
        else -> pendingBrowserTab(reopening, entry.url, privateTab, sensitiveForm)
    }

    fun snapshot(web: WebView) {
        if (!allowPreview || privateTab || sensitiveForm || web.width <= 0 || web.height <= 0 ||
            web.url != entry.url || !screenPageAllowed(entry.url)) {
            preview = null
            return
        }
        preview = runCatching {
            val width = 260
            val factor = width.toFloat() / web.width
            val height = (web.height * factor).toInt().coerceIn(1, width * 207 / 164)
            val bitmap = createBitmap(width, height, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            canvas.scale(factor, factor)
            canvas.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
            web.draw(canvas)
            bitmap
        }.getOrNull()
    }
}

/** Each browser window owns its live WebViews, but normal tabs share the same
 * store. Compare against the exact rows this window read, including timestamps.
 * Two tabs at the same address can still be updated or closed independently. */
internal class BrowserTabList(private val store: BrowserStore) {
    val items = store.tabs.mapTo(mutableListOf()) { BrowserTab(it) }
    private var saved = items.associateWith { it.entry }

    fun full(privateTab: Boolean) = items.count { it.privateTab == privateTab } >= BrowserStore.MAX_TABS

    fun save() {
        val next = items.mapNotNull { tab -> tab.savedEntry()?.let { tab to it } }.toMap()
        if (next == saved) return
        val latest = store.tabs
        val previous = saved.toMutableMap()
        val kept = latest.mapNotNull { row ->
            // An unmatched row belongs to another window. In particular, do
            // not replace it with a stale row if our old tab has been closed.
            val tab = previous.entries.firstOrNull { it.value == row }?.key ?: return@mapNotNull row
            previous.remove(tab)
            next[tab]
        }
        val added = next.filterKeys { it !in saved }.values.take(BrowserStore.MAX_TABS - kept.size)
        val merged = added + kept
        if (merged != latest) store.saveTabs(merged)
        saved = next
        refresh(merged)
    }

    /** Keep local state for unchanged tabs, including in-flight and private
     * ones. A remotely closed document can stay on screen until the next
     * explicit navigation but is no longer a candidate for persistence. */
    fun refresh(latest: List<BrowserEntry> = store.tabs): Boolean {
        if (saved.values.toList() == latest) return false
        val incoming = latest.toMutableList()
        val retained = saved.filterValues { incoming.remove(it) }.toMutableMap()
        if (incoming.isEmpty() && retained.size == saved.size) return false
        items.removeAll(saved.keys - retained.keys)
        for (row in incoming.asReversed()) {
            if (full(false)) break
            val tab = BrowserTab(row)
            items.add(0, tab)
            retained[tab] = row
        }
        saved = items.mapNotNull { tab -> retained[tab]?.let { tab to it } }.toMap()
        return true
    }
}

/** Each browser session uses a single isolated profile for its private tabs. */
internal class PrivateProfile {
    companion object {
        private const val PREFIX = "SnapSealPrivate-"
        private val active = mutableSetOf<String>()
        fun supported() = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)

        fun discardStale() {
            runCatching {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    val store = ProfileStore.getInstance()
                    for (profile in store.allProfileNames) {
                        if (profile.startsWith(PREFIX) && profile !in active) {
                            try { store.deleteProfile(profile) }
                            catch (_: IllegalStateException) { /* The provider may still hold the profile. */ }
                        }
                    }
                }
            }
        }
    }

    private var name: String? = null

    // Must be the first operation after constructing the WebView, before settings.
    fun attach(web: WebView): Boolean {
        return runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return false
            val id = name ?: (PREFIX + UUID.randomUUID()).also { name = it; active += it }
            WebViewCompat.setProfile(web, id)
        }.isSuccess
    }

    fun release() {
        val id = name ?: return
        name = null
        active -= id
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().deleteProfile(id)
            }
        }
    }
}

private fun MainActivity.tabThumbnail(
    tab: BrowserTab,
    isActive: Boolean,
    pick: () -> Unit,
    close: () -> Unit
): View = column().apply {
    background = shape(page, 4, if (isActive) yellow else line)
    elevation = dp(1).toFloat()
    pad(1, 1)
    val site = siteForUrl(tab.entry.url)
    val title = if (tab.entry.url.isBlank()) uiText("Nueva pestaña") else tab.entry.title
    put(row().apply {
        val mark = if (tab.privateTab) R.drawable.site_incognito else site?.icon ?: R.drawable.ic_world
        put(icon(mark, if (site != null && !tab.privateTab) null else soft), 16, 16, left = 8)
        put(label(title, 11), 0, full, 1f, left = 8)
        put(buttonIcon(R.drawable.ic_close, uiFormat("Cerrar pestaña · {0}", title), run = close)
            .apply { pad(8, 8) }, 32, 32)
    }, full, 32)
    put(View(this@tabThumbnail).apply { setBackgroundColor(line) }, full, 1)
    put(FrameLayout(this@tabThumbnail).apply {
        background = shape(surface, 4)
        clipToOutline = true
        val image = tab.preview
        if (image == null) {
            val mark = if (tab.privateTab) R.drawable.site_incognito else site?.icon ?: R.drawable.ic_world
            place(icon(mark, if (site != null && !tab.privateTab) null else soft), 42, 42)
        } else place(ImageView(this@tabThumbnail).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(image)
        })
    }, full, 0, 1f)
    isSelected = isActive
    action(pick)
}

internal fun MainActivity.tabPicker(
    all: List<BrowserTab>,
    active: BrowserTab,
    pick: (BrowserTab) -> Unit,
    create: (Boolean) -> Unit,
    remove: (List<BrowserTab>) -> Unit,
    secure: (Boolean) -> Unit,
    resume: () -> Unit
) {
    val panel = column()
    val header = row()
    val pager = ViewPager(this)
    val searchBar = row()
    val search = field("Buscar pestañas").apply {
        background = shape(surface, 22)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        pad(14)
    }
    searchBar.isVisible = false
    val remaining = all.toMutableList()
    val columns = (resources.configuration.screenWidthDp / 170).coerceIn(2, 4)
    val cardWidth = (resources.configuration.screenWidthDp - 16) / columns - 10
    val cardHeight = (33 + cardWidth * 207 / 164).coerceIn(175, 265)
    val lists = listOf(column(), column())
    val pages = lists.map { scroll(it) }
    var index = if (active.privateTab) 1 else 0
    fun newTab(privateTab: Boolean) {
        if (privateTab && !PrivateProfile.supported()) {
            message("El WebView instalado no admite perfiles aislados.")
            return
        }
        pop()
        create(privateTab)
    }
    lateinit var renderTabs: (Int) -> Unit
    fun endSearch() {
        hideKeyboard()
        search.text.clear()
        searchBar.isVisible = false
    }
    fun delete(entries: List<BrowserTab>) {
        if (entries.isEmpty()) return
        if (active in entries) {
            pop()
            remove(entries)
        } else {
            // A background close must leave the current WebView paused and the picker open.
            remaining.removeAll(entries.toSet())
            remove(entries)
            renderTabs(index)
            secure(index == 1 || remaining.any { it.privateTab })
        }
    }
    fun closeOthers(tab: BrowserTab) {
        val group = remaining.filter { it.privateTab == tab.privateTab && it !== tab }
        if (group.isEmpty()) return
        browserConfirm("Cerrar otras pestañas", uiText("Se cerrarán las otras pestañas de este grupo."), "Cerrar") {
            delete(group)
        }
    }
    fun draw() {
        val privateTab = index == 1
        secure(privateTab || remaining.any { it.privateTab })
        header.removeAllViews()
        header.put(buttonIcon(R.drawable.ic_back, "Atrás") { pop() }, 46, 46)
        listOf("Normal", "Incógnito").forEachIndexed { i, title ->
            header.put(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                put(uiLabel(title, 16, if (i == index) ink else soft, i == index).apply {
                    gravity = Gravity.CENTER
                }, full, 0, 1f)
                put(View(this@tabPicker).apply { if (i == index) background = shape(yellow, 2) }, 28, 3)
                action { pager.currentItem = i }
            }, 0, full, 1f)
        }
        header.put(buttonIcon(R.drawable.ic_search, "Buscar en pestañas") {
            if (searchBar.isVisible) endSearch() else {
                searchBar.isVisible = true
                search.showKeyboard()
            }
        }, 42, 46)
        header.put(buttonIcon(R.drawable.site_plus, if (privateTab) "Nueva pestaña de incógnito"
            else "Nueva pestaña") { newTab(privateTab) }, 46, 46)
        header.put(buttonIcon(R.drawable.ic_more, "Opciones de pestañas") {
            val group = remaining.filter { it.privateTab == privateTab }
            val name = if (privateTab) "Cerrar pestañas de incógnito" else "Cerrar pestañas normales"
            sheet(column().apply {
                put(option(R.drawable.site_plus, "Nueva pestaña") { pop(); newTab(false) })
                put(option(R.drawable.site_incognito, "Nueva pestaña de incógnito") { pop(); newTab(true) })
                if (group.size > 1 && active in group) put(option(R.drawable.site_tab, "Cerrar otras pestañas") {
                    pop()
                    closeOthers(active)
                })
                if (group.isNotEmpty()) put(option(R.drawable.ic_close, name,
                    if (group.size == 1) "1 pestaña" else "${group.size} pestañas") {
                    pop()
                    browserConfirm(name, uiText("Se cerrarán todas las pestañas de este grupo."), "Cerrar") {
                        delete(group)
                    }
                })
            })
        }, 46, 46)
    }
    renderTabs = { i ->
        val privateTab = i == 1
        val content = lists[i]
        content.removeAllViews()
        val filter = if (i == index) search.text.toString().trim() else ""
        val group = remaining.filter { tab ->
            val title = if (tab.entry.url.isBlank()) uiText("Nueva pestaña") else tab.entry.title
            tab.privateTab == privateTab && (filter.isBlank() || title.contains(filter, true) ||
                browserHost(tab.entry.url).contains(filter, true))
        }
        content.pad(8, 10)
        if (privateTab) content.put(uiLabel(
            "Las pestañas de incógnito comparten una sesión separada. Al cerrarlas se descarta su perfil. Los sitios y tu red pueden ver la actividad.",
            13, soft, lines = 5
        ), left = 12, top = 6, right = 12, bottom = 16)
        if (group.isEmpty()) {
            content.put(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                put(icon(R.drawable.web_empty_pages, null), 100, 100)
                put(uiLabel(if (filter.isBlank()) "No hay pestañas abiertas." else "Sin coincidencias", 14, soft,
                    lines = 3).apply { gravity = Gravity.CENTER }, top = 12)
            }, top = 20, bottom = 10)
        }
        group.chunked(columns).forEach { items ->
            content.put(row().apply {
                items.forEach { tab ->
                    put(tabThumbnail(tab, tab === active, {
                        pop()
                        pick(tab)
                    }, {
                        delete(listOf(tab))
                    }).apply {
                        if (remaining.count { it.privateTab == tab.privateTab } > 1) {
                            setOnLongClickListener { closeOthers(tab); true }
                        }
                    }, 0, full, 1f, left = 5, right = 5)
                }
                repeat(columns - items.size) { put(Space(this@tabPicker), 0, full, 1f, left = 5, right = 5) }
            }, full, cardHeight, bottom = 10)
        }
        content.put(pill(if (privateTab) "Nueva pestaña de incógnito" else "Nueva pestaña") {
            newTab(privateTab)
        }, full, 44, left = 14, top = 18, right = 14, bottom = 24)
    }
    renderTabs(0)
    renderTabs(1)
    searchBar.put(search, 0, 42, 1f, left = 14)
    searchBar.put(buttonIcon(R.drawable.ic_close, "Cerrar búsqueda", run = ::endSearch), 46, 46)
    search.doAfterTextChanged {
        renderTabs(index)
        pages[index].scrollTo(0, 0)
    }
    pager.adapter = object : PagerAdapter() {
        override fun getCount() = pages.size
        override fun isViewFromObject(view: View, item: Any) = view === item
        override fun instantiateItem(container: android.view.ViewGroup, position: Int): Any =
            pages[position].also { container.addView(it) }
        override fun destroyItem(container: android.view.ViewGroup, position: Int, item: Any) {
            container.removeView(item as View)
        }
    }
    pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageSelected(position: Int) {
            if (position != index) endSearch()
            index = position
            draw()
        }
    })
    panel.put(header, full, 56)
    panel.put(searchBar, full, 52)
    panel.put(pager, full, 0, 1f)
    pager.setCurrentItem(index, false)
    draw()
    push(panel, dispose = {
        secure(active.privateTab)
        resume()
    }, onBack = {
        if (!searchBar.isVisible) false else { endSearch(); true }
    })
}
