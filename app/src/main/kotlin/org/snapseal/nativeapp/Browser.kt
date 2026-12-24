package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference

private var visibleBrowser = WeakReference<BrowserWindow>(null)

fun MainActivity.browser(url: String) {
    val address = webUrl(url) ?: return message("Escribe una dirección web HTTPS válida.")
    BrowserWindow(this).start(address)
}

fun MainActivity.browserHub() = BrowserWindow(this).start(null)

/** Cover the current tab rather than discarding the user's live document
 * when Android delivers an external link. No address crosses into the picker. */
internal fun MainActivity.keepBrowserForShare() = visibleBrowser.get()
    ?.takeIf { it.activity === this && it.coverForShare() }

/** Show guidance on the existing page when its own format picker failed. */
fun MainActivity.browserMediaHelp(url: String) {
    val address = screenAsset(url) ?: return message("Abre un enlace público sin credenciales.")
    val current = visibleBrowser.get()
    if (current != null && current.activity === this && current.reviewCurrent(address)) return
    BrowserWindow(this).start(address, showTip = true)
}

private enum class BrowserScan { BADGE, FORMATS, REVIEW, PHOTOS }

/** One live WebView per browser. Inactive tabs retain navigation state, never a running player. */
internal class BrowserWindow(
    val activity: MainActivity,
    private val store: BrowserStore = activity.browserStore,
    private val makeWeb: (MainActivity) -> WebView = { WebView(it) },
    private val inspectHtml: suspend (VisibleHtml) -> Media = activity.app.engine::inspectVisibleHtml,
    network: BrowserNetwork = BrowserNetwork(activity.getSystemService(android.net.ConnectivityManager::class.java)),
    private val loadFirst: (WebView, String) -> Unit = { view, address -> view.loadUrl(address) }
) : DefaultLifecycleObserver {
    private val tabList = BrowserTabList(store)
    private val tabs = tabList.items
    private val profile = PrivateProfile()
    private val attachments = BrowserAttachments(activity)
    private val fileRequest = BrowserFileRequest()
    private val secureBefore = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    private val screen = FrameLayout(activity)
    private val main = activity.column()
    private val top = activity.row()
    private val bottom = activity.row()
    private val host = object : FrameLayout(activity) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && address.hasFocus()) activity.hideKeyboard()
            val handled = super.dispatchTouchEvent(event)
            if (handled && event.actionMasked == MotionEvent.ACTION_UP) {
                if (observedSite(web?.url)) beginDetection(160) else scheduleScan(950)
            }
            return handled
        }
    }
    val navigation = BrowserLoad(this, host, network)
    private val panel = FrameLayout(activity)
    private val address = activity.field("Buscar o escribir URL")
    private val suggestions = BrowserAddressPanel(activity, store, ::navigate)
    private val siteIcon = activity.icon(R.drawable.ic_world)
    private val reload = activity.icon(R.drawable.ic_reload)
    private val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal)
    private val guideTip = activity.browserTip { scan(BrowserScan.REVIEW) }
    private val find = activity.row()
    private val query = activity.field("Buscar en página")
    private val results = activity.label("", 12, activity.soft)
    private var media = emptyList<WebMedia>()
    private var fullVideo: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var failed = false
    private var deniedBySite = false
    private var blockedByPlayer = false
    private var canInspect = false
    private var loading = false
    private var closed = false
    private var generation = 0
    private var scanSequence = 0
    private var busy = false
    private var coveredByShare = false
    private var followUp = 0
    private val refreshMedia = Runnable {
        if (isCurrent() && !busy && (!loading || observedSite(web?.url))) scan(BrowserScan.BADGE)
    }

    lateinit var active: BrowserTab
        private set
    var web: WebView? = null
        private set

    private val download = BatchDownloadButton(activity,
        open = { scan(BrowserScan.FORMATS) },
        review = { scan(BrowserScan.REVIEW) })

    fun start(url: String?, showTip: Boolean = false): Unit = with(activity) {
        PrivateProfile.discardStale()
        screen.place(main)
        main.isFocusableInTouchMode = true
        main.requestFocus()
        siteIcon.pad(7, 7)
        siteIcon.action {
            val current = active.entry.url
            if (current.isEmpty()) siteCatalog(active.privateTab, ::navigate) else siteInfo()
        }
        address.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            textSize = 14f
            setOnFocusChangeListener { _, focused ->
                if (!::active.isInitialized) return@setOnFocusChangeListener
                if (focused) {
                    suggestions.begin(active.privateTab)
                    setText(active.entry.url)
                    selectAll()
                } else {
                    suggestions.close()
                    displayAddress()
                }
            }
            doAfterTextChanged { if (hasFocus()) suggestions.update(it?.toString().orEmpty()) }
            setOnEditorActionListener { _, _, _ ->
                val queryText = text.toString().trim()
                val target = browserInput(queryText) ?: addressSearchQuery(queryText)?.let {
                    "https://m.youtube.com/results?search_query=" + Uri.encode(it)
                }
                if (target == null) message("Introduce una URL HTTPS o un término de búsqueda.")
                else navigate(target)
                true
            }
        }
        reload.pad(8, 8)
        reload.action {
            if (loading) { navigation.cancel(); web?.stopLoading(); progress(100) }
            else if (failed && active.entry.url.isNotBlank()) navigate(active.entry.url)
            else if (web != null) { clearError(); web?.reload() }
            else if (active.entry.url.isNotEmpty()) navigate(active.entry.url)
            else address.showKeyboard()
        }
        top.put(buttonIcon(R.drawable.ic_close, "Cerrar navegador") { pop() }, 44, 44)
        top.put(row().apply {
            background = shape(surface, 18)
            put(siteIcon, 32, 32, left = 3)
            put(address, 0, full, 1f)
            put(reload, 34, 34, right = 3)
        }, 0, 36, 1f, right = 13)
        main.put(top, full, 52)
        setupFind()
        main.put(find, full, 48)
        progress.progressTintList = ColorStateList.valueOf(yellow)
        progress.visibility = View.INVISIBLE
        main.put(progress, full, 2)
        main.put(guideTip)
        panel.place(host)
        placeDownload(panel)
        panel.place(suggestions.view, full, wrap, Gravity.TOP)
        main.put(panel, full, 0, 1f)
        main.put(View(activity).apply { setBackgroundColor(line) }, full, 1)
        main.put(bottom, full, 50)
        pushLayer(screen, dispose = ::dispose, onBack = ::handleBack) {
            visibleBrowser = WeakReference(this@BrowserWindow)
            if (tabList.refresh()) drawNavigation()
            revealIfCurrent()
            // A single-page app may navigate while an overlay covers this tab.
            if (observedSite(web?.url)) beginDetection(90)
        }
        visibleBrowser = WeakReference(this@BrowserWindow)
        lifecycle.addObserver(this@BrowserWindow)
        val existing = if (url != null) tabs.find { it.entry.url == url } else null
        if (existing != null) {
            // A tap on a saved site is still an explicit GET. Restoring other
            // tabs through the picker must never enable automatic replays.
            selectTab(existing, startAt = url)
        } else if (tabList.full(false)) {
            // The landing page is not an extra tab. Never navigate an arbitrary
            // saved tab or evict the last one to make room for a shortcut.
            selectTab(BrowserTab())
            showTabLimit()
        } else selectTab(BrowserTab().also { tabs.add(0, it) }, startAt = url)
        guideTip.isVisible = showTip && active in tabs
    }

    private fun setupFind(): Unit = with(activity) {
        find.visibility = View.GONE
        query.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        query.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        query.setOnEditorActionListener { _, _, _ ->
            web?.findAllAsync(query.text.toString())
            hideKeyboard()
            true
        }
        find.put(query, 0, full, 1f, left = 14)
        find.put(results, wrap, full)
        find.put(buttonIcon(R.drawable.site_up, "Anterior") { web?.findNext(false) }, 42, 42)
        find.put(buttonIcon(R.drawable.site_down, "Siguiente") { web?.findNext(true) }, 42, 42)
        find.put(buttonIcon(R.drawable.ic_close, "Cerrar búsqueda") { closeFind() }, 42, 42)
    }

    private fun openFind() {
        find.visibility = View.VISIBLE
        top.visibility = View.GONE
        web?.setFindListener { position, size, _ ->
            results.text = if (size == 0) "0/0" else "${position + 1}/$size"
        }
        query.showKeyboard()
    }

    private fun closeFind() {
        if (find.visibility != View.VISIBLE) return
        top.visibility = View.VISIBLE
        find.visibility = View.GONE
        results.text = ""
        query.text.clear()
        web?.setFindListener(null)
        web?.clearMatches()
        activity.hideKeyboard()
    }

    private fun displayAddress(): Unit = with(activity) {
        if (!address.hasFocus()) address.setText(browserHost(active.entry.url))
        siteIcon.setImageResource(when {
            active.privateTab -> R.drawable.site_incognito
            failed || loading || active.entry.url.isEmpty() || web?.certificate == null -> R.drawable.ic_world
            else -> R.drawable.site_lock
        })
        siteIcon.contentDescription = uiText(if (active.privateTab) "Pestaña de incógnito" else "Página actual")
        address.hint = uiText(if (active.privateTab) "Incógnito" else "Buscar o escribir URL")
        reload.setImageResource(if (loading) R.drawable.ic_close else R.drawable.ic_reload)
        reload.contentDescription = uiText(if (loading) "Detener carga" else "Recargar")
        displayDownload()
    }

    private fun displayDownload() {
        val page = active.entry.url
        val show = !failed && !deniedBySite && !blockedByPlayer && screenPageAllowed(page) &&
            (!xPage(page) || xPermalink(page) != null || media.isNotEmpty()) &&
            (manualVideoSite(page) == null || canInspect && media.isNotEmpty())
        download.musicInfo(show && NativeOpenMusic.owns(browserHost(page)) && NativeOpenMusic.link(page) != null)
        download.view.isVisible = show
    }

    private fun drawNavigation(): Unit = with(activity) {
        bottom.removeAllViews()
        fun control(id: Int, name: String, enabled: Boolean = true, tap: () -> Unit) {
            bottom.put(buttonIcon(id, name, run = tap).apply {
                isEnabled = enabled
                alpha = if (enabled) 1f else .35f
                pad(12, 12)
                if (id == R.drawable.ic_back || id == R.drawable.ic_forward) {
                    setOnLongClickListener { tabPages(); true }
                }
            }, 0, 46, 1f)
        }
        control(R.drawable.ic_back, "Atrás") { back() }
        control(R.drawable.ic_forward, "Adelante", web?.canGoForward() == true) { web?.goForward() }
        control(R.drawable.site_home, "Sitios web") { siteCatalog(active.privateTab, ::navigate) }
        val saved = store.bookmark(active.entry.url)
        control(if (saved != null) R.drawable.site_booked else R.drawable.site_bookmark,
            if (saved != null) "Editar marcador" else "Añadir marcador") { bookmark() }
        val counter = FrameLayout(activity).apply {
            val group = tabs.count { it.privateTab == active.privateTab }
            place(icon(R.drawable.site_tab), 24, 24)
            place(label(group.toString(), 11, ink, true).apply { gravity = Gravity.CENTER })
            contentDescription = uiText("Pestañas")
            action { overview() }
            setOnLongClickListener { tabActions(); true }
        }
        bottom.put(counter, 0, 46, 1f)
        control(R.drawable.ic_more, "Menú del navegador") { menu() }
        displayAddress()
    }

    /** A transient view of the live tab, independent of the persisted history. */
    private fun tabPages(): Unit = with(activity) {
        val view = web ?: return@with
        val pages = view.copyBackForwardList()
        val current = pages.currentIndex
        val body = column()
        body.put(heading("Páginas de esta pestaña"), full, 52)
        for (index in pages.size - 1 downTo maxOf(0, pages.size - 100)) {
            val entry = pages.getItemAtIndex(index) ?: continue
            val page = entry.url?.takeIf(::screenPageAllowed) ?: continue
            val selected = current == index
            val target = browserHost(page)
            body.put(dataOption(if (selected) R.drawable.site_tab else R.drawable.ic_history,
                browserTitle(entry.title, page), if (selected) uiText("Página actual") + " · " + target else target) {
                pop()
                if (!selected && web === view && isCurrent()) {
                    // A page can rewrite its own stack while this menu is open.
                    val stack = view.copyBackForwardList()
                    if (stack.currentIndex == current && index < stack.size && stack.getItemAtIndex(index)?.url == page) {
                        clearError()
                        view.goBackOrForward(index - current)
                    }
                }
            })
        }
        if (body.childCount == 1) body.put(uiLabel("Sin resultados", 14, soft), left = 16, bottom = 20)
        sheet(body)
    }

    private fun showTabLimit() {
        activity.message("Cierra alguna pestaña antes de abrir otra.")
        overview()
    }

    private fun newTab(privateTab: Boolean, url: String? = null) {
        if (tabList.full(privateTab)) return showTabLimit()
        if (privateTab && !PrivateProfile.supported()) {
            activity.message("El WebView instalado no admite perfiles aislados.")
            return
        }
        val tab = BrowserTab(privateTab = privateTab)
        tabs.add(0, tab)
        selectTab(tab, url)
    }

    private fun closeTabs(group: List<BrowserTab>) {
        if (active in group && active !in tabs) return activity.pop()
        val oldIndex = tabs.indexOf(active).coerceAtLeast(0)
        val closing = active in group
        tabs.removeAll(group.toSet())
        if (closing) {
            val next = tabs.withIndex().filter { it.value.privateTab == active.privateTab }
                .minByOrNull { kotlin.math.abs(it.index - oldIndex) }?.value
                ?: tabs.firstOrNull() ?: BrowserTab().also { tabs += it }
            selectTab(next)
        }
        group.forEach { it.preview = null; it.state = null }
        if (tabs.none { it.privateTab }) profile.release()
        persist()
        drawNavigation()
    }

    private fun tabActions(): Unit = with(activity) {
        sheet(column().apply {
            put(option(R.drawable.site_plus, "Nueva pestaña") { pop(); newTab(false) })
            put(option(R.drawable.site_incognito, "Nueva pestaña de incógnito") { pop(); newTab(true) })
            put(option(R.drawable.ic_close, "Cerrar esta pestaña") { pop(); closeTabs(listOf(active)) })
        })
    }

    private fun overview() {
        tabList.refresh()
        web?.let { active.session.save(it); active.snapshot(it); it.onPause() }
        activity.tabPicker(tabs, active, { if (it in tabs) selectTab(it) }, { newTab(it) }, ::closeTabs, ::secure) {
            web?.onResume()
        }
    }

    private fun secure(value: Boolean) {
        if (secureBefore) return
        if (value) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun selectTab(tab: BrowserTab, startAt: String? = null) {
        if (::active.isInitialized) {
            if (active === tab && startAt == null) return
            dropWeb(active in tabs)
        }
        active = tab
        // The picker restores its saved document without authorizing a retry.
        // A navigation to a different address drops this snapshot in navigate().
        if (tab.restoreAddress && !tab.privateTab && !tab.sensitiveForm)
            tab.reopening = tab.entry.stored()
        guideTip.isVisible = false
        secure(tab.privateTab)
        host.removeAllViews()
        clearError()
        activity.hideKeyboard()
        progress(100)
        if (startAt != null) navigate(startAt)
        else if (tab.entry.url.isNotBlank()) openWeb(tab.entry.url, tab.state)
        else home()
        drawNavigation()
    }

    private fun home(): Unit = with(activity) {
        val landing = column()
        if (active.privateTab) {
            landing.put(icon(R.drawable.site_incognito), 54, 54, left = 18, top = 28)
            landing.put(heading("Nueva pestaña de incógnito"), full, 52)
            landing.put(uiLabel("Sin historial de navegación. Se eliminará el perfil al cerrar las pestañas de incógnito. Las descargas y los marcadores que guardes se conservan.", 14, soft, lines = 7),
                left = 16, right = 16, bottom = 24)
        } else {
            landing.put(heading("Nueva pestaña"), full, 56)
            landing.put(quickSites(::navigate, store))
        }
        landing.put(siteGrid(sites.take(8), ::navigate, options = !active.privateTab))
        landing.put(option(R.drawable.ic_world, "Todos los sitios web") { siteCatalog(active.privateTab, ::navigate) })
        landing.put(option(R.drawable.site_bookmark, "Mis sitios web") { browserList(false, store, ::navigate) })
        landing.put(option(R.drawable.ic_history, "Historial") { browserList(true, store, ::navigate) })
        landing.put(option(R.drawable.site_whats, "Estados de WhatsApp") { statusGallery() })
        host.place(scroll(landing))
    }

    fun navigate(raw: String) = navigate(raw, allowRetry = true)

    internal fun navigate(raw: String, allowRetry: Boolean) {
        val url = webUrl(raw) ?: return activity.message("Dirección web no válida.")
        if (active !in tabs) {
            // A delayed network retry must not reopen a tab closed elsewhere.
            if (!allowRetry) return
            if (tabList.full(active.privateTab)) return showTabLimit()
            // Even the same URL is a new, uncommitted request after a close.
            active.reopening = null
            tabs.add(0, active)
            drawNavigation()
        }
        attachments.cancel()
        activity.hideKeyboard()
        closeFind()
        clearError()
        active.allowPreview = false
        active.restoreAddress = false
        active.preview = null
        clearPendingPost()
        resetDetection()
        generation++
        if (active.reopening?.url != url) active.reopening = null
        fileRequest.begin(url)
        val desktop = active.displayFor(url)
        if (desktop != active.entry.desktop) web?.desktopMode(desktop)
        active.entry = active.entry.copy(url = url, title = browserHost(url), desktop = desktop)
        navigation.navigate(url, allowRetry)
        progress(1)
        val current = web
        if (current == null) openWeb(url, null) else current.loadUrl(url)
        displayAddress()
    }

    private fun openWeb(url: String, state: Bundle?) {
        host.removeAllViews()
        val view = runCatching { makeWeb(activity) }.getOrNull()
            ?: return showError("WebView no está disponible en el dispositivo.")
        if (active.privateTab && !profile.attach(view)) {
            view.destroy()
            return showError("No se pudo crear una sesión de incógnito aislada.")
        }
        web = view
        installClient(view, active.entry.desktop)
        host.place(view)
        val restored = state != null && runCatching { view.restoreState(state) != null }.getOrDefault(false)
        active.state = null
        if (!restored) loadFirst(view, url)
    }

    private fun dropWeb(save: Boolean) {
        navigation.cancel()
        fileRequest.clear()
        attachments.cancel()
        closeFind()
        hideVideo()
        deniedBySite = false
        resetDetection()
        generation++
        val current = web ?: return
        active.session.save(current)
        web = null
        if (save && !active.sensitiveForm) {
            active.snapshot(current)
            active.state = runCatching { Bundle().also { current.saveState(it) } }.getOrNull()
        }
        current.stopLoading()
        current.onPause()
        (current.parent as? ViewGroup)?.removeView(current)
        current.destroy()
    }

    private fun persist() = tabList.save()

    private fun dispose() {
        closed = true
        if (visibleBrowser.get() === this) visibleBrowser.clear()
        activity.lifecycle.removeObserver(this)
        suggestions.close()
        dropWeb(false)
        profile.release()
        secure(false)
        persist()
        tabs.clear()
    }

    private fun handleBack(): Boolean {
        when {
            fullVideo != null -> hideVideo()
            find.isVisible -> closeFind()
            address.hasFocus() -> activity.hideKeyboard()
            web?.canGoBack() == true -> { clearError(); web?.goBack() }
            else -> return false
        }
        return true
    }

    override fun onPause(owner: LifecycleOwner) {
        navigation.cancel()
        clearPendingPost()
        screen.removeCallbacks(refreshMedia)
        web?.let { active.session.save(it); it.onPause() }
    }
    override fun onResume(owner: LifecycleOwner) {
        if (coveredByShare) return
        web?.onResume()
        if (observedSite(web?.url)) beginDetection(180)
    }

    private fun placeDownload(parent: FrameLayout) {
        if (download.view.parent === parent) return
        (download.view.parent as? ViewGroup)?.removeView(download.view)
        // The browser toolbar already reserves its own space. In a custom
        // fullscreen player leave the lower edge for the timeline and controls.
        parent.place(download.view, wrap, 48, Gravity.BOTTOM or Gravity.END, 32, if (parent === panel) 12 else 80)
        if (parent === panel) suggestions.view.bringToFront()
    }

    fun showVideo(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullVideo != null || !isCurrent()) return callback.onCustomViewHidden()
        fullVideo = view
        fullCallback = callback
        main.visibility = View.INVISIBLE
        view.setBackgroundColor(Color.BLACK)
        screen.place(view)
        // WebChromeClient places the custom player above the normal browser.
        // Keep one action above both surfaces, with the same selection and owner.
        placeDownload(screen)
        beginDetection(100)
    }

    fun hideVideo() {
        val current = fullVideo ?: return
        fullVideo = null
        screen.removeView(current)
        main.visibility = View.VISIBLE
        placeDownload(panel)
        beginDetection(140)
        val callback = fullCallback
        fullCallback = null
        callback?.onCustomViewHidden()
    }

    fun isCurrent() = !closed && activity.isTop(screen)

    internal fun coverForShare(): Boolean {
        // Dismiss an existing browser menu or chooser as well as a previous
        // share. Destroying the tab here loses the live document during login.
        if (closed || !activity.dismissUntil(screen) || !isCurrent()) return false
        activity.hideKeyboard()
        hideVideo()
        clearPendingPost()
        screen.removeCallbacks(refreshMedia)
        coveredByShare = true
        // The opaque browser layer stays on top of anything below it. The
        // document, address and suggestions cannot show through the scrim.
        main.visibility = View.INVISIBLE
        web?.let { active.session.save(it); it.onPause() }
        return true
    }

    internal fun revealIfCurrent() {
        if (!coveredByShare || !isCurrent()) return
        coveredByShare = false
        main.visibility = View.VISIBLE
        if (activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            web?.onResume()
    }

    private fun activePage(view: WebView, page: String, stamp: Int) =
        generation == stamp && !loading && !failed && !deniedBySite && !blockedByPlayer &&
            isCurrent() && view === web && fullVideo == null && view.url == page &&
            active.entry.url == page && screenPageAllowed(page)

    fun chooseAttachments(
        view: WebView, params: WebChromeClient.FileChooserParams, reply: (Array<Uri>?) -> Unit
    ) {
        val stamp = generation
        val page = view.url ?: return reply(null)
        if (!activePage(view, page, stamp)) return reply(null)
        val spec = browserAttachmentSpec(params.acceptTypes.orEmpty().toList(), params.mode, params.isCaptureEnabled)
        if (spec == null) {
            activity.message("Solo puedes adjuntar fotos o vídeos con el selector del sistema.")
            return reply(null)
        }
        attachments.choose(page, spec, current = { activePage(view, page, stamp) }) { files ->
            if (files != null) {
                // A site may now render a local image or a selected filename in its page.
                active.sensitiveForm = true
                active.restoreAddress = false
                active.reopening = null
                active.allowPreview = false
                active.preview = null
                persist()
            }
            reply(files)
        }
    }

    /** A new-window request has no trustworthy target URL. Resolve the tapped anchor
     * in this view and open a separate tab only after the user has seen the destination. */
    fun requestWindow(view: WebView, fromGesture: Boolean, dialog: Boolean) {
        if (!fromGesture || dialog) return
        val page = view.url ?: return
        val stamp = generation
        if (!activePage(view, page, stamp)) return
        val hidden = active.privateTab
        view.focusedBrowserLink { raw ->
            if (!activePage(view, page, stamp)) return@focusedBrowserLink
            val link = browserWindowLink(page, raw)
            if (link == null) {
                activity.message("No se pudo verificar el enlace de la ventana nueva.")
                return@focusedBrowserLink
            }
            activity.confirmBrowserWindow(link, hidden) {
                if (activePage(view, page, stamp)) newTab(hidden, link)
            }
        }
    }

    fun progress(amount: Int) {
        progress.progress = amount
        loading = amount in 0..99
        progress.visibility = if (loading) View.VISIBLE else View.INVISIBLE
        displayAddress()
    }

    fun clearError() {
        if (!failed) return
        navigation.cancel()
        failed = false
        host.findViewWithTag<View>("web-error")?.let(host::removeView)
    }

    fun showError(detail: String): Unit = with(activity) {
        navigation.cancel()
        fileRequest.clear()
        attachments.cancel()
        clearError()
        resetDetection()
        guideTip.isVisible = false
        active.allowPreview = false
        active.preview = null
        active.restoreAddress = false
        active.reopening = null
        failed = true
        progress(100)
        val content = column().apply {
            tag = "web-error-content"
            gravity = Gravity.CENTER
            pad(4, 14)
            put(icon(R.drawable.ic_world, soft), 52, 52)
            put(uiLabel("No se pudo abrir la página", 18, ink, true, 2).apply { gravity = Gravity.CENTER },
                wrap, wrap, top = 18)
            put(uiLabel(detail, 14, soft, lines = 10).apply {
                gravity = Gravity.CENTER
                pad(28, 12)
            })
            put(pill("Reintentar") { navigate(active.entry.url) }, wrap, 48, top = 6)
        }
        host.place(scroll(content).apply {
            tag = "web-error"
            isClickable = true
            setBackgroundColor(page)
        })
    }

    fun restrictPage() {
        navigation.cancel()
        fileRequest.clear()
        attachments.cancel()
        deniedBySite = true
        active.allowPreview = false
        active.preview = null
        active.restoreAddress = false
        active.reopening = null
        guideTip.isVisible = false
        resetDetection()
        download.view.isVisible = false
    }

    fun canOfferContent(view: WebView): Boolean =
        view === web && isCurrent() && !failed && !deniedBySite && !blockedByPlayer &&
            canInspect && screenPageAllowed(view.url)

    fun changed(url: String, title: String?, complete: Boolean) {
        if (web == null) return
        val value = webUrl(url) ?: return
        // WebView may finish its error document with a normalized URL (e.g.
        // a trailing slash). Do not replace a retained tab with that page.
        if (complete && failed && sameWebDocument(active.reopening?.url, value)) return
        if (active.session.checkpoint(value, complete && !failed && !deniedBySite))
            web?.let(active.session::save)
        if (active.reopening?.let { !sameWebDocument(it.url, value) } == true) active.reopening = null
        fileRequest.page(value, complete)
        if (!complete) deniedBySite = false
        if (!complete || value != active.entry.url) {
            attachments.cancel()
            active.allowPreview = false
            active.preview = null
            active.restoreAddress = false
            clearError()
            generation++
            resetDetection(value)
        }
        active.entry = active.entry.copy(url = value, title = browserTitle(title, value),
            time = System.currentTimeMillis())
        if (complete && !failed && !deniedBySite) {
            active.reopening = null
            active.restoreAddress = !active.sensitiveForm && screenPageAllowed(value)
            if (active.restoreAddress) store.visit(active.entry, active.privateTab)
            persist()
            beginDetection(if (observedSite(value)) 120 else 650)
            web?.let { committed(it, value) }
        }
        drawNavigation()
    }

    fun rendererGone(view: WebView) {
        if (view !== web) return
        attachments.cancel()
        generation++
        web = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        hideVideo()
        showError("El navegador se ha detenido. Vuelve a cargar la página.")
    }

    private fun proceed(next: () -> Unit) {
        if (!active.privateTab) next() else activity.browserConfirm("Salir de la navegación de incógnito",
            activity.uiText("La aplicación que elijas o tus archivos podrán conservar este enlace."), "Continuar", next)
    }

    fun rememberFileLink(view: WebView, target: String) {
        if (canOfferContent(view) && active.entry.url == view.url) fileRequest.begin(target)
    }

    fun offerFile(view: WebView, target: String?, mime: String?) {
        if (view !== web || !isCurrent() || failed || deniedBySite || blockedByPlayer) return
        val direct = fileRequest.take(target)
        if (!direct && (!canOfferContent(view) || active.entry.url != view.url)) return
        val file = browserPublicFile(target, mime)
        val owner = active
        val expected = generation
        // Let WebView unwind onDownloadStart before inspecting the committed navigation stack.
        screen.post {
            if (!isCurrent() || web !== view || owner !== active || generation != expected ||
                failed || deniedBySite || blockedByPlayer) return@post
            if (direct) returnFromFile(view)
            if (file == null) {
                activity.message("Este tipo de archivo no se puede abrir en el navegador.")
                return@post
            }
            val stamp = generation
            fun valid() = isCurrent() && owner === active && generation == stamp &&
                !failed && !deniedBySite && !blockedByPlayer
            activity.browserFilePrompt(file) {
                if (valid()) proceed {
                    if (valid()) when (file.kind) {
                        BrowserFileKind.DOCUMENT -> activity.shareBrowserUrl(file.url, external = true)
                        BrowserFileKind.PHOTO -> {
                            val photo = Clip(file.url, file.name.substringBeforeLast('.'),
                                browserHost(file.url), file.url)
                            activity.webPhotoGallery(listOf(photo), owner.privateTab)
                        }
                        else -> activity.choose(file.url, file.kind == BrowserFileKind.AUDIO)
                    }
                }
            }
        }
    }

    /** An attachment doesn't create a document. Avoid leaving a blank, misleading address behind. */
    private fun returnFromFile(view: WebView) {
        navigation.cancel()
        progress(100)
        val last = view.copyBackForwardList().currentItem
        val previous = webUrl(last?.url)
        if (previous == null) {
            dropWeb(false)
            active.entry = BrowserEntry("", "Nueva pestaña")
            active.restoreAddress = false
            host.removeAllViews()
            home()
        } else {
            active.entry = active.entry.copy(url = previous, title = browserTitle(last?.title, previous))
            active.restoreAddress = !active.sensitiveForm && screenPageAllowed(previous)
            beginDetection(if (observedSite(previous)) 120 else 650)
        }
        drawNavigation()
    }

    fun directMedia(url: String) {
        val view = web ?: return
        if (canOfferContent(view) && screenAsset(url) != null) proceed { activity.choose(url, audioUrl(url)) }
    }

    fun picture(url: String) {
        val view = web ?: return
        if (!canOfferContent(view)) return
        val image = photoUrl(screenAsset(url), displayed = true) ?: return
        val entry = active.entry
        val photo = Clip(entry.url, entry.title, browserHost(image), image)
        proceed { activity.webPhotoGallery(listOf(photo), active.privateTab) }
    }

    fun reviewCurrent(address: String): Boolean {
        if (!isCurrent() || web == null) return false
        if (!active.privateTab && address != active.entry.url && media.none { it.item.url == address }) return false
        if (deniedBySite || failed || blockedByPlayer || !screenPageAllowed(active.entry.url)) {
            activity.message("El reproductor restringe el acceso a este contenido.")
            return true
        }
        activity.hideKeyboard()
        guideTip.isVisible = true
        scheduleScan(350)
        return true
    }

    internal fun contentUpdated(view: WebView) {
        if (view !== web || closed || failed || deniedBySite || busy) return
        val page = view.url ?: return
        if (!observedSite(page)) return
        beginDetection(90)
    }

    // WebView can publish the navigation URL before the new main frame exists.
    // One tap belongs to exactly that public post in this tab. Never run it on
    // the previous document, a redirect to another post or an access screen.
    internal val xPlayerSignal = XPlayerSignal()
    private var committedPost: SocialPost? = null
    private var pendingPost: SocialPost? = null
    private val expirePost = Runnable {
        if (pendingPost != null) {
            clearPendingPost()
            if (isCurrent()) activity.message("El sitio tardó demasiado en responder.")
        }
    }

    private fun clearPendingPost() {
        screen.removeCallbacks(expirePost)
        if (pendingPost != null) download.loading(false)
        pendingPost = null
    }

    internal fun committed(view: WebView, address: String) {
        if (view !== web || closed || failed || deniedBySite || view.url != address) return
        val shown = xPermalink(address) ?: return
        if (shown != xPermalink(active.entry.url)) return
        committedPost = shown
        val tap = pendingPost ?: return
        clearPendingPost()
        if (!isCurrent() || blockedByPlayer) return
        when {
            tap == shown -> scan(BrowserScan.FORMATS)
            tap.firstXVideoOn(shown) -> proceed {
                // Keep the requested number. Only two matching observations
                // of this article may recover an unlabelled first video.
                activity.choosePendingX(tap, tap.url, view, xPlayerSignal)
            }
        }
    }

    private fun beginDetection(delay: Long) {
        followUp = 0
        scheduleScan(delay)
    }

    private fun scheduleScan(delay: Long) {
        screen.removeCallbacks(refreshMedia)
        if (web != null && !closed && !failed && !deniedBySite &&
            activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            screen.postDelayed(refreshMedia, delay)
    }

    private fun resetDetection(keepFor: String? = null) {
        committedPost = null
        pendingPost?.let { tap ->
            val next = xPermalink(keepFor)
            if (tap != next && !tap.firstXVideoOn(next)) clearPendingPost()
        }
        screen.removeCallbacks(refreshMedia)
        scanSequence++
        blockedByPlayer = false
        canInspect = false
        busy = false
        media = emptyList()
        download.reset()
        if (pendingPost != null) download.loading(true)
    }

    private fun scan(what: BrowserScan) {
        val view = web ?: return
        if (failed || deniedBySite || busy || !isCurrent()) return
        val requested = what != BrowserScan.BADGE
        val post = xPermalink(active.entry.url)
        if (post != null && post != committedPost && !canInspect) {
            if (what == BrowserScan.FORMATS && !post.photo) {
                if (pendingPost == post || pendingPost?.firstXVideoOn(post) == true) return
                clearPendingPost()
                pendingPost = post
                download.loading(true)
                screen.postDelayed(expirePost, 10_000)
                return
            }
            if (!requested) return
        }
        val page = view.url
        if (page == null || !screenPageAllowed(page) && !xLoginEntry(page)) {
            if (requested) activity.message("Abre un enlace público sin credenciales.")
            return
        }
        // A history transition inside a single-page application need not emit
        // onPageStarted/onPageFinished. Invalidate the previous selection first.
        if (page != active.entry.url && !observedSite(page)) return
        if (photoUrl(page) != null) {
            canInspect = true
            if (requested) picture(page) else download.show(0, 1)
            return
        }
        screen.removeCallbacks(refreshMedia)
        val stamp = generation
        val sequence = ++scanSequence
        if (requested) {
            busy = true
            download.loading(true)
            screen.postDelayed({
                if (busy && sequence == scanSequence && !closed) {
                    scanSequence++
                    busy = false
                    download.loading(false)
                    if (isCurrent()) guideTip.isVisible = true
                }
            }, 4500)
        }
        view.scanPublicPage(page, includeSources = requested) { result ->
            if (sequence != scanSequence || closed) return@scanPublicPage
            busy = false
            download.loading(false)
            if (!isCurrent() || view !== web || page != view.url || stamp != generation) return@scanPublicPage
            val visiblePage = result.renderedPage ?: page
            if (visiblePage != active.entry.url && result.renderedPage != null && !result.blocked)
                changed(visiblePage, view.title, true)
            // pushState can change a rendered route while WebView.url still
            // points to Home or sign-in. A checked scan of this generation
            // also establishes the route for subsequent overlay changes.
            if (!result.blocked && result.renderedPage != null && visiblePage == active.entry.url)
                committedPost = xPermalink(visiblePage)
            blockedByPlayer = result.blocked
            canInspect = !result.blocked
            active.allowPreview = canInspect && !active.privateTab && !active.sensitiveForm
            if (result.blocked) {
                guideTip.isVisible = false
                active.preview = null
            }
            media = result.media
            download.show(if (result.html != null) 1 else media.size, result.pictures.size)
            displayDownload()
            if (!requested) {
                // Hydration and lazy player insertion can finish after the load event.
                // Retry only on a status without a result. No polling on an idle feed.
                if (!result.blocked && media.isEmpty() && result.pictures.isEmpty() &&
                    xPermalink(visiblePage) != null && followUp < 3) {
                    scheduleScan(360L shl followUp++)
                }
                return@scanPublicPage
            }
            if (result.blocked) {
                activity.message("El reproductor restringe el acceso a este contenido.")
                return@scanPublicPage
            }
            if (what == BrowserScan.PHOTOS) {
                proceed { activity.webPhotoGallery(result.pictures, active.privateTab) }
                return@scanPublicPage
            }
            // A preview in the page does not represent the full recording.
            if (what == BrowserScan.FORMATS && NativeOpenMusic.owns(browserHost(visiblePage))) {
                val card = NativeOpenMusic.link(visiblePage)
                if (card != null) {
                    guideTip.isVisible = false
                    proceed { activity.choose(card.url) }
                    return@scanPublicPage
                }
            }
            if (what == BrowserScan.FORMATS && result.html != null) {
                guideTip.isVisible = false
                proceed { activity.chooseVisibleHtml(result.html, inspectHtml) }
                return@scanPublicPage
            }
            val activePlayer = media.singleOrNull() ?: media.singleOrNull { it.playing }
            if (what == BrowserScan.FORMATS && activePlayer?.fromPost == true) {
                guideTip.isVisible = false
                proceed { activity.choose(activePlayer.item.url, activePlayer.audio) }
                return@scanPublicPage
            }
            val focused = activePlayer?.xVideo
            if (what == BrowserScan.FORMATS && focused != null) {
                guideTip.isVisible = false
                val mixed = if (media.size == 1 && result.pictures.isNotEmpty())
                    xPermalink(visiblePage)?.let { XVisiblePost.from(it, result) } else null
                proceed {
                    if (mixed != null) activity.chooseVisiblePost(mixed)
                    else if (focused.sources.isEmpty()) activity.choosePendingX(focused.post, visiblePage, view, xPlayerSignal)
                    else activity.chooseVisibleVideo(focused)
                }
                return@scanPublicPage
            }
            if (what == BrowserScan.FORMATS && media.size > 1) {
                val group = xPermalink(visiblePage)?.let { XVisiblePost.from(it, result) }
                if (group != null && group.videos.size == media.size) {
                    guideTip.isVisible = false
                    proceed { activity.chooseVisiblePost(group) }
                    return@scanPublicPage
                }
            }
            // A post can defer every player until a gesture, while loading
            // unrelated images first. The explicit button targets the post.
            if (what == BrowserScan.FORMATS && media.isEmpty() && result.publication != null) {
                guideTip.isVisible = false
                proceed { activity.choose(result.publication, playerPublication(result.publication)?.audio == true) }
                return@scanPublicPage
            }
            if (what == BrowserScan.FORMATS && media.isEmpty() && result.pictures.isEmpty()) {
                val selectedPost = xPermalink(visiblePage)?.takeUnless { it.photo }
                proceed {
                    if (selectedPost == null) activity.choose(cleanXShare(visiblePage))
                    else activity.choosePendingX(selectedPost, visiblePage, view, xPlayerSignal)
                }
                return@scanPublicPage
            }
            guideTip.isVisible = false
            activity.mediaSheet(visiblePage, media, result.pictures, active.privateTab, ::proceed,
                retry = { scan(BrowserScan.REVIEW) },
                showTip = { guideTip.isVisible = true })
        }
    }

    private fun bookmark(): Unit = with(activity) {
        val entry = active.entry
        if (entry.url.isEmpty()) browserList(false, store, ::navigate)
        else {
            val old = store.bookmark(entry.url)
            browserEdit(old ?: entry, old?.url, store) { drawNavigation() }
        }
    }

    private fun siteInfo(): Unit = with(activity) {
        val entry = active.entry
        val source = screenAsset(entry.url)
        val site = siteForUrl(entry.url)
        sheet(column().apply {
            put(heading("Información del sitio"), full, 52)
            put(label(browserHost(entry.url), 16, ink, true, 2), left = 16, right = 16)
            if (source != null && entry.title != browserHost(entry.url)) {
                put(label(entry.title, 14, soft, lines = 3), left = 16, right = 16, top = 5)
            }
            if (active.privateTab) put(uiLabel("Pestaña de incógnito", 14, soft), left = 16, top = 8)
            gap(8)
            if (site != null) put(dataOption(site.icon, site.name, browserHost(site.url)) {
                pop()
                navigate(site.url)
            })
            if (source != null) {
                put(option(R.drawable.site_tab, "Abrir en pestaña nueva") { pop(); newTab(active.privateTab, source) })
                val saved = store.bookmark(source)
                put(option(R.drawable.site_bookmark, if (saved == null) "Añadir marcador" else "Editar marcador") {
                    pop()
                    bookmark()
                })
                put(option(R.drawable.ic_copy, "Copiar enlace") { pop(); proceed { copyBrowserUrl(source) } })
                put(option(R.drawable.ic_share, "Compartir") { pop(); proceed { shareBrowserUrl(source) } })
            }
            put(option(R.drawable.ic_more, "Menú del navegador") { pop(); menu() })
        })
    }

    fun linkMenu(url: String): Unit = with(activity) {
        val view = web ?: return@with
        if (!canOfferContent(view) || screenAsset(url) == null) return@with
        sheet(column().apply {
            put(dataHeading(browserHost(url)), full, 46)
            put(option(R.drawable.site_tab, "Abrir en otra pestaña") { pop(); newTab(active.privateTab, url) })
            put(option(R.drawable.site_incognito, "Abrir en incógnito") { pop(); newTab(true, url) })
            put(option(R.drawable.ic_download, "Formatos de descarga") { pop(); directMedia(url) })
            put(option(R.drawable.ic_copy, "Copiar enlace") { pop(); proceed { copyBrowserUrl(url) } })
            put(option(R.drawable.ic_share, "Compartir") { pop(); proceed { shareBrowserUrl(url) } })
        })
    }

    private fun menu(): Unit = with(activity) {
        val entry = active.entry
        sheet(column().apply {
            if (entry.url.isNotEmpty()) put(dataHeading(browserHost(entry.url)), full, 46)
            fun choice(id: Int, title: String, next: () -> Unit) {
                put(option(id, title) { pop(); next() })
            }
            choice(R.drawable.site_plus, "Nueva pestaña") { newTab(false) }
            choice(R.drawable.site_incognito, "Nueva pestaña de incógnito") { newTab(true) }
            choice(R.drawable.ic_close, "Cerrar esta pestaña") { closeTabs(listOf(active)) }
            if (!active.privateTab) choice(R.drawable.web_shortcuts, "Acceso rápido") {
                quickSiteList(store, ::navigate)
            }
            choice(R.drawable.site_bookmark, "Mis sitios web") { browserList(false, store, ::navigate) }
            choice(R.drawable.ic_history, "Historial") { browserList(true, store, ::navigate) }
            if (entry.url.isNotEmpty()) {
                if (!failed && !deniedBySite && screenPageAllowed(entry.url)) {
                    choice(R.drawable.ic_download, "Formatos de descarga") { scan(BrowserScan.FORMATS) }
                    choice(R.drawable.ic_search, "Buscar vídeos e imágenes") { scan(BrowserScan.REVIEW) }
                    choice(R.drawable.lib_photo, "Fotos de la página") { scan(BrowserScan.PHOTOS) }
                }
                if (web?.canGoBack() == true || web?.canGoForward() == true) {
                    choice(R.drawable.ic_history, "Páginas de esta pestaña") { tabPages() }
                }
                choice(R.drawable.ic_search, "Buscar en página") { openFind() }
                choice(R.drawable.site_desktop, if (entry.desktop) "Sitio para móviles" else "Sitio de escritorio") {
                    active.chooseDesktop(!entry.desktop)
                    web?.let {
                        it.desktopMode(!entry.desktop)
                        it.reload()
                    }
                }
                choice(R.drawable.ic_reload, "Recargar") { navigate(entry.url) }
                if (screenAsset(entry.url) != null) {
                    choice(R.drawable.ic_copy, "Copiar enlace") { proceed { copyBrowserUrl(entry.url) } }
                    choice(R.drawable.ic_share, "Compartir") { proceed { shareBrowserUrl(entry.url) } }
                    choice(R.drawable.site_external, "Abrir con otra aplicación") {
                        proceed { shareBrowserUrl(entry.url, true) }
                    }
                }
            }
        })
    }
}



