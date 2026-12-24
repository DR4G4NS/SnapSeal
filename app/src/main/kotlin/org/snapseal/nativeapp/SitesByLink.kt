package org.snapseal.nativeapp

import android.content.ClipboardManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import androidx.core.widget.doAfterTextChanged

internal fun MainActivity.referenceRow(entry: SiteReference, show: () -> Unit): View = row().apply {
    minimumHeight = dp(56)
    pad(16, 8)
    put(label(entry.name, 15, ink, true, 2), 0, wrap, 1f, right = 12)
    put(uiLabel(entry.accessLabel, 12, soft, lines = 2).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }, wrap, wrap)
    action(show)
}

/** No network activity until the user chooses a destination for the supplied address. */
internal fun MainActivity.referenceSheet(
    entry: SiteReference,
    catalog: ReferenceCatalog,
    initial: String = "",
    alternative: (Site) -> Unit,
    openPage: (String) -> Unit = ::browser,
    resolve: (String) -> Unit = { choose(it, audioUrl(it)) }
) {
    val input = field("Enlace HTTPS público").apply {
        background = shape(surface, 8)
        pad(14)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        if (initial.isNotBlank()) setText(catalog.submittedUrl(initial).orEmpty())
    }
    val warning = uiLabel("Usa una dirección HTTPS pública y actual, sin datos de sesión ni acortadores antiguos.",
        13, 0xffce4747.toInt(), lines = 4).apply { visibility = View.GONE }
    fun navigate(browser: Boolean) {
        val url = catalog.submittedUrl(input.text.toString())?.takeIf { !browser || screenPageAllowed(it) }
        if (url == null) {
            warning.visibility = View.VISIBLE
            input.requestFocus()
        } else {
            pop()
            if (browser) openPage(url) else resolve(url)
        }
    }
    val submit = pill("Ver formatos") { navigate(false) }
    input.doAfterTextChanged { warning.visibility = View.GONE }
    val paste = pill("Pegar", false) {
        val clipboard = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clipboard?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim()
        if (text.isNullOrBlank()) {
            message("No hay texto en el portapapeles.")
            input.showKeyboard()
        } else {
            input.setText(text.take(8193))
            input.setSelection(input.length())
            warning.visibility = if (catalog.submittedUrl(input.text.toString()) == null) View.VISIBLE else View.GONE
        }
    }
    val notice = when (entry.access) {
        SiteAccess.MANUAL -> "Este sitio no tiene una portada verificada. Pega el enlace público de una publicación, aunque esté alojada en otro dominio."
        SiteAccess.SHORT -> "El acceso antiguo usaba un acortador sin destino verificado. Pega la dirección final de la publicación."
        SiteAccess.HISTORICAL -> entry.notice
    }
    sheet(column().apply {
        pad(16)
        put(label(entry.name, 20, ink, true, 2), top = 8)
        put(uiLabel(entry.accessLabel, 13, soft), top = 4)
        val home = entry.adultHome
        if (home != null) {
            put(uiLabel("Solo para mayores de 18 años. Puedes abrir el sitio o pegar un enlace público.",
                15, lines = 5), top = 14)
            put(dataOption(R.drawable.ic_world, uiText("Abrir sitio"), browserHost(home)) {
                pop()
                openPage(home)
            }, top = 8)
        } else put(uiLabel(notice, 15, lines = 8), top = 14)
        entry.alternative?.let { site ->
            put(uiLabel("También puedes buscar publicaciones del autor en otro sitio.", 14, soft, lines = 4),
                top = 10)
            put(label(uiFormat("Ver {0} en el directorio", site.name), 15, ink, true, 2).apply {
                action { pop(); alternative(site) }
            }, full, 48)
        }
        put(input, full, 48, top = 12)
        put(warning, top = 8)
        put(option(R.drawable.ic_world, "Abrir en el navegador") { navigate(true) },
            full, 48, top = 8, bottom = 4)
    }, row().apply {
        put(paste, 0, 44, 1f, right = 6)
        put(submit, 0, 44, 1.6f, left = 6)
    })
}

internal fun MainActivity.moreSites(catalog: ReferenceCatalog, alternative: (Site) -> Unit,
                                    openPage: (String) -> Unit, resolve: (String) -> Unit) {
    val panel = column()
    val query = field("Buscar por nombre o alias").apply {
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        background = shape(surface, 22)
        pad(15)
    }
    val tabs = row()
    val results = column()
    val scroller = scroll(results)
    var selected: SiteAccess? = null
    fun update() {
        val text = query.text.toString().trim()
        val matches = catalog.search(text, selected)
        results.removeAllViews()
        if (matches.isEmpty()) results.put(uiLabel("Sin coincidencias", 15, soft).apply {
            gravity = Gravity.CENTER
        }, full, 80)
        for (entry in matches) {
            results.put(referenceRow(entry) {
                hideKeyboard()
                referenceSheet(entry, catalog, text, { site -> pop(); alternative(site) },
                    { url -> pop(); openPage(url) }, resolve)
            })
        }
        scroller.scrollTo(0, 0)
    }
    fun drawFilters() {
        tabs.removeAllViews()
        for (access in listOf(null) + SiteAccess.entries) {
            tabs.put(pill(access?.title ?: "Todos", access == selected) {
                selected = access
                drawFilters()
                update()
            }, wrap, 36, left = 8)
        }
    }
    panel.put(row().apply {
        put(buttonIcon(R.drawable.ic_back, "Atrás") { pop() }, 48, 48)
        put(uiLabel("Más sitios", 20, ink, true), 0, full, 1f)
    }, full, 56)
    panel.put(row().apply {
        put(query, 0, 42, 1f)
        put(buttonIcon(R.drawable.ic_close, "Borrar filtro") { query.text.clear() }, 44, 44)
    }, full, 50, left = 16, right = 3)
    tabs.pad(8)
    panel.put(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs, wrap, wrap)
    }, full, 46, top = 8)
    panel.put(uiLabel("Elige un nombre para consultar su estado o pegar un enlace.", 13, soft, lines = 3),
        left = 16, right = 16, top = 8, bottom = 6)
    panel.put(scroller, full, 0, 1f)
    query.doAfterTextChanged { update() }
    query.setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
    drawFilters()
    update()
    push(panel)
}
