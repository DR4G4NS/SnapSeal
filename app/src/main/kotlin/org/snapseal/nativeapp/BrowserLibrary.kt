package org.snapseal.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.BaseAdapter
import android.widget.AbsListView
import android.view.ViewGroup
import androidx.core.net.toUri
import androidx.core.widget.doAfterTextChanged
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

fun MainActivity.browserBookmarks() = browserList(false)
fun MainActivity.browserHistory() = browserList(true)

internal fun MainActivity.copyBrowserUrl(url: String) {
    val value = webUrl(url) ?: return
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("URL", value))
    if (android.os.Build.VERSION.SDK_INT < 33) message("Enlace copiado")
}

internal fun MainActivity.shareBrowserUrl(url: String, external: Boolean = false) {
    val value = webUrl(url) ?: return
    val action = if (external) Intent(Intent.ACTION_VIEW, value.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        else Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value)
    val chooser = Intent.createChooser(action, uiText(if (external) "Abrir con" else "Compartir"))
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(componentName))
    runCatching { startActivity(chooser) }.onFailure { message("No hay una aplicación disponible.") }
}

/** Description may be a bookmark name or a hostname. Localize only app prose at its call site. */
internal fun MainActivity.browserConfirm(title: String, description: String, button: String, next: () -> Unit) {
    sheet(column().apply {
        put(uiLabel(title, 19, ink, true, 3), left = 16, right = 16, top = 8, bottom = 14)
        put(label(description, 15, soft, lines = 5), left = 16, right = 16, bottom = 10)
    }, row().apply {
        put(pill("Cancelar", false) { pop() }, 0, full, 1f, right = 6)
        put(pill(button) { pop(); next() }, 0, full, 1f, left = 6)
    })
}

internal fun MainActivity.browserEdit(
    item: BrowserEntry,
    previous: String? = null,
    store: BrowserStore = browserStore,
    shortcut: Boolean = false,
    onSaved: () -> Unit = {}
) {
    val name = field("Título").apply {
        setText(item.title)
        background = shape(surface, 8)
        pad(14)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val address = field("Dirección web").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        setText(item.url)
        background = shape(surface, 8)
        pad(14)
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val quick = CheckBox(this).apply {
        setText(R.string.site_also_quick_access)
        setTextColor(ink)
        textSize = 14f
        isChecked = item.quick
    }
    val error = label("", 13, 0xffce4747.toInt(), lines = 3).apply { visibility = View.GONE }
    fun submit() {
        val value = browserInput(address.text.toString())
        if (value == null || rememberedUrl(value) == null) {
            error.setText(R.string.site_invalid_bookmark)
            error.visibility = View.VISIBLE
            address.requestFocus()
            return
        }
        val existing = store.bookmark(value)
        if (shortcut && existing != null && !existing.quick && previous == null) {
            browserConfirm("Añadir acceso rápido",
                uiText("Ya tienes un marcador para este sitio. Puedes fijarlo en Acceso rápido."), "Añadir") {
                if (store.bookmark(value) != existing) {
                    message("El marcador cambió. Vuelve a elegir el sitio.")
                } else {
                    store.pinBookmarks(setOf(existing.url), true)
                    pop()
                    onSaved()
                    message("Acceso rápido actualizado")
                }
            }
            return
        }
        if (existing != null && existing.url != previous) {
            error.text = uiText("Ya hay un marcador con esta dirección.")
            error.visibility = View.VISIBLE
            address.requestFocus()
            return
        }
        val title = browserTitle(name.text.toString(), value)
        if (store.bookmark(item.copy(url = value, title = title, quick = shortcut || quick.isChecked), previous)) {
            pop()
            onSaved()
            message(if (shortcut) "Acceso rápido actualizado" else "Marcador guardado")
        }
    }
    address.doAfterTextChanged { error.visibility = View.GONE }
    address.setOnEditorActionListener { _, _, _ -> submit(); true }
    sheet(column().apply {
        pad(16)
        val title = when {
            shortcut -> "Añadir acceso rápido"
            previous == null -> "Añadir sitio web"
            else -> "Editar marcador"
        }
        put(uiLabel(title, 19, ink, true), full, 46)
        put(name, full, 48, top = 8)
        put(address, full, 48, top = 12)
        put(error, top = 8)
        if (!shortcut) put(quick, top = 6)
        if (previous != null) put(uiLabel("Eliminar marcador", 14, 0xffce4747.toInt()).apply {
            action {
                browserConfirm("Eliminar marcador", item.title, "Eliminar") {
                    store.remove(setOf(previous), false)
                    pop()
                    onSaved()
                }
            }
        }, full, 44)
    }, row().apply {
        put(pill("Cancelar", false) { pop() }, 0, full, 1f, right = 6)
        put(pill(if (previous == null) "Añadir" else "Guardar", run = ::submit), 0, full, 1f, left = 6)
    })
    if (item.title.isBlank()) name.showKeyboard()
}

internal fun MainActivity.browserList(
    history: Boolean,
    store: BrowserStore = browserStore,
    target: ((String) -> Unit)? = null
) {
    val pageView = column()
    val bar = row()
    val heading = if (history) "Historial" else "Mis sitios web"
    val input = field(if (history) "Buscar en historial" else "Buscar marcador").apply {
        background = shape(surface, 22)
        pad(16)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val empty = label("", 14, soft, lines = 4).apply { gravity = Gravity.CENTER }
    val placeholder = scroll(column().apply {
        gravity = Gravity.CENTER
        pad(24, 20)
        put(icon(if (history) R.drawable.web_empty_pages else R.drawable.web_empty_bookmark, null),
            if (history) 100 else 102, 100)
        put(empty, top = 12)
    })
    val list = ListView(this).apply {
        divider = null
        isVerticalScrollBarEnabled = true
    }
    val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, resources.configuration.locales[0])
    val selected = linkedSetOf<String>()
    var selecting = false
    var records = if (history) store.history else store.bookmarks
    var visible = records
    var rows = emptyList<BrowserRow>()
    val days = BrowserDayLabels(LocalDate.now(), resources.configuration.locales[0], uiText("Hoy"), uiText("Ayer"))
    lateinit var drawBar: () -> Unit
    fun refresh() {
        records = if (history) store.history else store.bookmarks
        selected.retainAll(records.mapTo(hashSetOf()) { it.url })
        drawBar()
    }
    fun delete(urls: Set<String>) {
        val all = history && urls.size == records.size
        val prompt = if (all) "Borrar historial" else if (history) "Borrar páginas" else "Eliminar marcadores"
        val description = if (all) uiText("Se eliminará el historial de navegación de este dispositivo.")
            else uiFormat("Elementos seleccionados · {0}", urls.size.toString())
        browserConfirm(prompt, description, "Eliminar") {
            if (all) store.clearHistory() else store.remove(urls, history)
            selected.clear()
            selecting = false
            refresh()
        }
    }
    fun toggle(value: String) {
        selecting = true
        if (!selected.add(value)) selected.remove(value)
        drawBar()
    }
    fun open(url: String) {
        if (target == null) browser(url) else { pop(); target(url) }
    }
    fun actions(entry: BrowserEntry) {
        val bookmark = if (history) store.bookmark(entry.url) else entry
        sheet(column().apply {
            put(dataHeading(entry.title), full, 44)
            if (history) put(label(date.format(Date(entry.time)), 13, soft), left = 16, right = 16, bottom = 4)
            put(label(entry.url, 13, soft, lines = 2), left = 16, right = 16, bottom = 8)
            put(option(R.drawable.ic_world, "Abrir página") { pop(); open(entry.url) })
            put(option(R.drawable.ic_download, "Formatos de descarga") { pop(); choose(entry.url) })
            put(option(R.drawable.site_bookmark, if (bookmark == null) "Añadir marcador" else "Editar marcador") {
                pop()
                browserEdit(bookmark ?: entry, bookmark?.url, store, onSaved = ::refresh)
            })
            put(option(R.drawable.ic_copy, "Copiar enlace") { pop(); copyBrowserUrl(entry.url) })
            put(option(R.drawable.ic_share, "Compartir") { pop(); shareBrowserUrl(entry.url) })
            put(option(R.drawable.site_select, "Seleccionar") { pop(); toggle(entry.url) })
            put(option(R.drawable.ic_trash, "Eliminar") { pop(); delete(setOf(entry.url)) })
        })
    }
    val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = getItem(position) is BrowserRow.Page
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (getItem(position) is BrowserRow.Day) 1 else 0
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position)
            if (item is BrowserRow.Day) return label(days.title(item.date), 14, soft).apply {
                isAccessibilityHeading = true
                pad(16)
                minimumHeight = dp(32)
            }
            val entry = (item as BrowserRow.Page).record
            val site = siteForUrl(entry.url)
            val checked = entry.url in selected
            val stamp = if (!history && entry.quick) uiText("Acceso rápido") + " · " else ""
            return row().apply {
                minimumHeight = dp(64)
                isSelected = checked
                // The bookmark icon enters selection. Its title retains the normal open action.
                put(FrameLayout(this@browserList).apply {
                    if (selecting) place(checkmark(checked), 20, 20)
                    else place(icon(site?.icon ?: R.drawable.ic_world, if (site == null) soft else null), 24, 24)
                    if (selecting || !history) {
                        contentDescription = uiFormat(if (checked) "Desmarcar {0}" else "Seleccionar {0}", entry.title)
                        isSelected = checked
                        action { toggle(entry.url) }
                    }
                }, 48, 48, left = 4)
                put(column().apply {
                    put(label(entry.title, if (history) 15 else 14, ink))
                    put(label(stamp + entry.url, 12, soft), top = 3)
                }, 0, wrap, 1f, left = 4, right = if (selecting) 16 else 2)
                if (!selecting) {
                    if (!history) put(buttonIcon(
                        if (entry.quick) R.drawable.site_booked else R.drawable.site_plus,
                        if (entry.quick) "Quitar de Acceso rápido" else "Añadir a Acceso rápido"
                    ) {
                        store.bookmark(entry.copy(quick = !entry.quick))
                        refresh()
                    }, 44, 44)
                    put(buttonIcon(R.drawable.ic_more, uiFormat("Opciones de {0}", entry.title)) {
                        actions(entry)
                    }, 46, 46, right = 2)
                }
                action { if (selecting) toggle(entry.url) else open(entry.url) }
                setOnLongClickListener { toggle(entry.url); true }
            }
        }
    }
    list.adapter = adapter
    fun options() {
        sheet(column().apply {
            put(heading(heading), full, 48)
            if (visible.isNotEmpty()) put(option(R.drawable.site_select, "Seleccionar todo") {
                pop()
                selecting = true
                selected.addAll(visible.map { it.url })
                drawBar()
            })
            if (history) {
                put(option(R.drawable.ic_history, if (store.remember) "Pausar historial" else "Activar historial") {
                    pop()
                    store.remember = !store.remember
                    drawBar()
                    message(if (store.remember) "Historial activado" else "Historial en pausa")
                })
                if (records.isNotEmpty()) put(option(R.drawable.ic_trash, "Borrar historial") {
                    pop()
                    delete(records.mapTo(hashSetOf()) { it.url })
                })
            } else {
                if (records.any { it.quick }) put(option(R.drawable.ic_edit, "Editar accesos rápidos") {
                    pop()
                    editQuickSites(store, ::refresh)
                })
                put(option(R.drawable.ic_history, "Historial") { pop(); browserList(true, store, ::open) })
            }
        })
    }
    val deleteButton = pill("Eliminar") { if (selected.isNotEmpty()) delete(selected.toSet()) }
    drawBar = {
        bar.removeAllViews()
        val query = input.text.toString().trim()
        visible = records.filter { it.title.contains(query, true) || it.url.contains(query, true) }
        rows = browserRows(visible, history)
        deleteButton.visibility = if (selecting) View.VISIBLE else View.GONE
        deleteButton.isEnabled = selected.isNotEmpty()
        deleteButton.alpha = if (selected.isEmpty()) .5f else 1f
        deleteButton.text = if (selected.isEmpty()) uiText("Eliminar")
            else uiFormat("Eliminar ({0})", selected.size.toString())
        bar.put(buttonIcon(if (selecting) R.drawable.ic_close else R.drawable.ic_back, "Atrás") {
            if (!selecting) pop() else { selecting = false; selected.clear(); drawBar() }
        }, 48, 48)
        val title = when {
            !selecting -> uiText(heading)
            selected.size == 1 -> uiText("1 seleccionado")
            else -> uiFormat("{0} seleccionados", selected.size.toString())
        }
        bar.put(label(title, if (selecting) 15 else 20, ink, true, 2), 0, full, 1f)
        if (selecting) {
            val selection = browserSelection(visible, selected)
            val icon = when (selection) {
                BrowserSelection.NONE -> R.drawable.web_selection_none
                BrowserSelection.PARTIAL -> R.drawable.web_selection_partial
                BrowserSelection.ALL -> R.drawable.web_selection_all
            }
            val all = selection == BrowserSelection.ALL
            bar.put(buttonIcon(icon, if (all) "Desmarcar todo" else "Seleccionar todo") {
                if (all) selected.removeAll(visible.map { it.url }.toSet())
                else selected.addAll(visible.map { it.url })
                drawBar()
            }.apply {
                isSelected = all
                isEnabled = visible.isNotEmpty()
                alpha = if (isEnabled) 1f else .4f
            }, 46, 46)
            val unpin = !history && selected.isNotEmpty() &&
                records.none { it.url in selected && !it.quick }
            val bookmarkAction = when {
                history -> "Añadir a marcadores"
                unpin -> "Quitar de Acceso rápido"
                else -> "Añadir a Acceso rápido"
            }
            bar.put(buttonIcon(if (unpin) R.drawable.site_booked else R.drawable.site_bookmark, bookmarkAction) {
                if (history) store.bookmarkVisits(selected) else store.pinBookmarks(selected, !unpin)
                selecting = false
                selected.clear()
                refresh()
                message(if (history) "Marcadores guardados" else "Acceso rápido actualizado")
            }.apply {
                isEnabled = selected.isNotEmpty()
                alpha = if (isEnabled) 1f else .4f
            }, 46, 46)
            bar.put(buttonIcon(R.drawable.ic_download, "Descargar selección") {
                val clips = records.filter { it.url in selected }.map { Clip(it.url, it.title) }
                if (clips.isNotEmpty()) batchLinks(clips)
            }.apply {
                isEnabled = selected.isNotEmpty()
                alpha = if (isEnabled) 1f else .4f
            }, 46, 46)
        } else {
            if (history && records.isNotEmpty()) bar.put(buttonIcon(R.drawable.ic_trash, "Seleccionar para borrar") {
                selecting = true
                drawBar()
            }, 46, 46)
            if (!history) bar.put(buttonIcon(R.drawable.site_plus, "Añadir sitio web") {
                browserEdit(BrowserEntry("", "", quick = true), store = store, onSaved = ::refresh)
            }, 46, 46)
            bar.put(buttonIcon(R.drawable.ic_more, uiFormat("Más opciones de {0}", uiText(heading)),
                run = ::options), 46, 46)
        }
        empty.text = uiText(when {
            query.isNotEmpty() -> "Sin coincidencias"
            history && !store.remember -> "Historial en pausa"
            history -> "Aún no has visitado ningún sitio web"
            else -> "Pulsa + para añadir tu primer sitio web"
        })
        placeholder.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }
    val toTop = buttonIcon(R.drawable.site_up, "Volver al principio") { list.setSelection(0) }.apply {
        background = shape(page, 24, line)
        elevation = dp(3).toFloat()
        visibility = View.GONE
    }
    list.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView, scrollState: Int) = Unit
        override fun onScroll(view: AbsListView, first: Int, visibleCount: Int, count: Int) {
            toTop.visibility = if (first > 6) View.VISIBLE else View.GONE
        }
    })
    input.doAfterTextChanged {
        drawBar()
        list.setSelection(0)
        toTop.visibility = View.GONE
    }
    pageView.put(bar, full, 56)
    pageView.put(input, full, 42, left = 16, right = 16, bottom = 10)
    pageView.put(FrameLayout(this).apply {
        place(list)
        place(placeholder)
        place(toTop, 46, 46, Gravity.BOTTOM or Gravity.END, 16, 28)
    }, full, 0, 1f)
    pageView.put(deleteButton, full, 44, left = 16, top = 16, right = 16, bottom = 16)
    drawBar()
    push(pageView, onBack = {
        if (!selecting) false else { selecting = false; selected.clear(); drawBar(); true }
    })
}
