package org.snapseal.nativeapp

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.Space
import androidx.core.widget.doAfterTextChanged

private fun MainActivity.shortcut(name: String, id: Int, plain: Boolean, onTap: () -> Unit) =
    column().apply {
        gravity = Gravity.CENTER
        put(FrameLayout(this@shortcut).apply {
            if (plain) background = shape(surface, 24)
            val glyph = if (plain) 22 else 38
            place(icon(id, if (plain) ink else null), glyph, glyph)
        }, 42, 42)
        put(label(name, 12, lines = 2).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL },
            full, 34, top = 5)
        action(onTap)
    }

private fun MainActivity.siteOptions(site: Site, open: (String) -> Unit) {
    val existing = browserStore.bookmark(site.url)
    val item = existing ?: BrowserEntry(site.url, site.name, quick = true)
    sheet(column().apply {
        put(dataHeading(site.name), full, 46)
        put(label(site.url, 13, soft, lines = 2), left = 16, right = 16, bottom = 8)
        put(option(R.drawable.ic_world, "Abrir sitio") { pop(); open(site.url) })
        site.international?.let { url ->
            put(dataOption(R.drawable.site_external, uiText("Versión internacional"), browserHost(url)) {
                pop()
                open(url)
            })
        }
        put(dataOption(R.drawable.ic_copy, uiFormat("Pegar enlace de {0}", site.name)) { pop(); paste(site) })
        put(option(R.drawable.site_bookmark, if (existing == null) "Añadir a mis sitios" else "Editar marcador") {
            pop()
            browserEdit(item, previous = existing?.url)
        })
        if (site.extractor == "OpenMusic") {
            put(option(R.drawable.ic_info, "Fichas musicales",
                "Consulta la ficha y escucha el avance si está disponible.") { pop(); openMusicGuide(site) })
        } else put(option(R.drawable.ic_info, "Cómo descargar", if (site.extractor == "generic")
            "Prueba con un enlace público o un archivo multimedia de la página." else
            "Pega el enlace de un vídeo o una canción públicos.") { pop(); guide(site) })
    })
}

internal fun MainActivity.siteGrid(
    items: List<Site>, open: (String) -> Unit, options: Boolean = true
): View = column().apply {
    val columns = (resources.configuration.screenWidthDp / 84).coerceIn(3, 7)
    pad(8)
    items.chunked(columns).forEach { group ->
        put(row().apply {
            group.forEach { site ->
                put(shortcut(site.name, site.icon, false) { open(site.url) }.apply {
                    if (options) setOnLongClickListener { siteOptions(site, open); true }
                }, 0, full, 1f, left = 2, right = 2)
            }
            repeat(columns - group.size) { put(Space(this@siteGrid), 0, full, 1f) }
        }, full, 88)
    }
}

internal fun MainActivity.quickSites(open: (String) -> Unit, data: BrowserStore = browserStore): View {
    val root = column()
    fun refresh() {
        root.removeAllViews()
        val pinned = data.bookmarks.filter { it.quick }
        if (pinned.isEmpty()) return
        root.put(row().apply {
            put(row().apply {
                put(uiLabel("Acceso rápido", 15, ink, true), wrap, full, left = 16)
                put(icon(R.drawable.ic_forward, soft), 15, 15, left = 4)
                contentDescription = uiText("Ver accesos rápidos")
                action { quickSiteList(data, open) }
            }, 0, full, 1f)
            put(buttonIcon(R.drawable.ic_edit, "Editar accesos rápidos") { editQuickSites(data) }, 44, 44, right = 8)
        }, full, 44)
        val strip = row().apply { pad(8) }
        pinned.forEach { item ->
            val site = siteForUrl(item.url)
            val tile = shortcut(item.title, site?.icon ?: R.drawable.ic_world, site == null) { open(item.url) }
            allowShortcutDrag(tile, root, item, data, pinned.size)
            strip.put(tile, 84, 88)
        }
        root.put(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip, wrap, wrap)
        })
    }
    root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        private var watch: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
        override fun onViewAttachedToWindow(v: View) {
            refresh()
            watch = data.observeBookmarks(::refresh)
        }
        override fun onViewDetachedFromWindow(v: View) {
            watch?.let(data::stopObserving)
            watch = null
        }
    })
    return root
}

/** Embedded in the Más page, below the four social guides. */
fun MainActivity.siteDirectory(): View = column().apply {
    put(row().apply {
        put(heading("Sitios web"), 0, full, 1f)
        put(uiLabel("Ver todos", 14, soft).apply { pad(12); action { browseSites() } }, wrap, full)
        put(icon(R.drawable.ic_forward, soft), 15, 15, right = 16)
        action { browseSites() }
    }, full, 56)
    put(quickSites(::browser))
    put(siteGrid(sites.drop(socials.size).take(12), ::browser))
    put(option(R.drawable.site_whats, "Estados de WhatsApp") { statusGallery() })
    put(option(R.drawable.ic_world, "Navegador") { browserHub() })
    put(option(R.drawable.site_bookmark, "Mis sitios web") { browserBookmarks() })
    put(option(R.drawable.ic_history, "Historial") { browserHistory() })
    gap(16)
}

fun MainActivity.browseSites() = siteCatalog()

internal fun MainActivity.siteCatalog(privateTab: Boolean = false, target: ((String) -> Unit)? = null) {
    val panel = column()
    val query = field("Buscar sitio o escribir URL").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        background = shape(surface, 22)
        pad(15)
    }
    val categories = row()
    val list = column()
    val scroller = scroll(list)
    val groups = listOf("Todos") + sites.map { it.category }.distinct() + "18+"
    val categoriesByName = groups.associateWith { siteSearchKey(uiText(it)) }
    val references = referenceCatalog()
    val statusTitle = uiText("Estados de WhatsApp")
    var selected = groups.first()
    fun open(url: String) {
        hideKeyboard()
        if (target == null) browser(url) else { pop(); target(url) }
    }
    fun leaveBrowser(block: () -> Unit) {
        if (privateTab) browserConfirm("Salir de la navegación de incógnito",
            uiText("La aplicación que elijas o tus archivos podrán conservar este enlace."), "Continuar", block)
        else block()
    }
    fun resolve(url: String) = leaveBrowser { choose(url, audioUrl(url)) }
    fun filtered(): List<Site> {
        val text = query.text.toString().trim()
        val category = siteSearchKey(text)
        return sites.filter { site ->
            (selected == groups.first() || site.category == selected) &&
                (site.matchesText(text) || category.isNotEmpty() && category in categoriesByName.getValue(site.category))
        }
    }
    fun reveal(site: Site) {
        hideKeyboard()
        query.setText(site.name)
        query.setSelection(query.length())
    }
    fun update() {
        list.removeAllViews()
        val text = query.text.toString().trim()
        val rawAddress = browserInput(text)
        val identified = references.forAddress(rawAddress)
        val address = rawAddress?.takeIf { identified.isEmpty() }
        val subset = if (identified.isEmpty()) filtered() else emptyList()
        val extra = when {
            selected == "18+" -> references.search(text).filter { it.adultHome != null }
            identified.isNotEmpty() -> identified
            selected == groups.first() && text.length >= 3 -> references.search(text)
            else -> emptyList()
        }
        val showStatus = (selected == groups.first() || selected == "Social") &&
            (statusTitle.contains(text, true) || "WhatsApp Estados".contains(text, true))
        if (address != null)
            list.put(dataOption(R.drawable.ic_world, uiText("Abrir dirección"), address) { open(address) })
        if (text.isBlank() && selected == groups.first()) {
            if (!privateTab) list.put(quickSites(::open))
            list.put(option(R.drawable.ic_world, "Más sitios",
                uiFormat("{0} sitios por enlace o históricos", references.entries.size.toString())) {
                moreSites(references, ::reveal, ::open, ::resolve)
            })
        }
        if (subset.isNotEmpty()) list.put(siteGrid(subset, ::open, options = !privateTab))
        if (extra.isNotEmpty()) {
            list.put(uiLabel(if (selected == "18+") "Sitios para adultos" else "Más sitios",
                15, ink, true), full, 44, left = 16)
            for (entry in extra) list.put(referenceRow(entry) {
                hideKeyboard()
                referenceSheet(entry, references, text, ::reveal, ::open, ::resolve)
            })
        }
        if (subset.isEmpty() && address == null && !showStatus && extra.isEmpty())
            list.put(uiLabel("Sin coincidencias. Puedes abrir una dirección HTTPS.", 15, soft, lines = 3)
                .apply { gravity = Gravity.CENTER; pad(24, 24) })
        if (showStatus) list.put(dataOption(R.drawable.site_whats, statusTitle) { statusGallery() })
        if (identified.isEmpty()) {
            val card = address?.let { NativeOpenMusic.link(it) }
            val music = subset.singleOrNull()?.takeIf { it.extractor == "OpenMusic" }
            if (card != null) {
                list.put(dataOption(R.drawable.ic_play, uiText("Ver ficha"), card.service.displayName) {
                    hideKeyboard()
                    openMusicCard(card.url, navigate = ::open)
                })
            } else if (music != null) {
                list.put(dataOption(R.drawable.ic_copy, uiFormat("Pegar enlace de {0}", music.name)) {
                    leaveBrowser { paste(music) }
                })
            } else list.put(option(R.drawable.ic_copy, "Pegar enlace para descargar") {
                leaveBrowser { paste(initial = address.orEmpty()) }
            })
            if (!privateTab) list.put(option(R.drawable.site_plus, "Añadir sitio web") {
                browserEdit(BrowserEntry(address.orEmpty(), "", quick = true))
            })
        }
        scroller.scrollTo(0, 0)
    }
    fun tabs() {
        categories.removeAllViews()
        groups.forEach { name ->
            categories.put(pill(name, selected == name) {
                selected = name
                tabs()
                update()
            }, wrap, 35, left = 8)
        }
    }
    panel.put(row().apply {
        put(buttonIcon(R.drawable.ic_back, "Atrás") { pop() }, 48, 48)
        put(uiLabel("Sitios web", 20, ink, true), 0, full, 1f)
        if (!privateTab) put(buttonIcon(R.drawable.web_shortcuts, "Ver accesos rápidos") {
            quickSiteList(target = ::open)
        }, 44, 46)
        put(buttonIcon(R.drawable.site_bookmark, "Mis sitios web") {
            browserList(false, target = ::open)
        }, 46, 46)
        put(buttonIcon(R.drawable.ic_history, "Historial") { browserList(true, target = ::open) }, 46, 46)
    }, full, 56)
    panel.put(row().apply {
        put(query, 0, 42, 1f)
        put(buttonIcon(R.drawable.ic_close, "Borrar filtro") { query.text.clear() }, 44, 44)
    }, full, 50, left = 16, right = 3)
    categories.pad(8)
    panel.put(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(categories, wrap, wrap)
    }, full, 46, top = 8)
    panel.put(scroller, full, 0, 1f)
    query.doAfterTextChanged { update() }
    query.setOnEditorActionListener { _, _, _ ->
        val text = query.text.toString().trim()
        val typed = browserInput(text)
        val matches = if (text.length < 3) emptyList() else references.search(text)
        if (matches.isNotEmpty() && (typed == null || references.forAddress(typed).isNotEmpty())) {
            hideKeyboard()
            matches.singleOrNull()?.let { referenceSheet(it, references, text, ::reveal, ::open, ::resolve) }
            return@setOnEditorActionListener true
        }
        val address = typed ?: filtered().singleOrNull()?.url
        if (address != null) open(address) else hideKeyboard()
        true
    }
    tabs()
    update()
    push(panel)
}

