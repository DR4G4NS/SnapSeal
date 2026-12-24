package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.AbsListView
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.LinearLayout
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.isEmpty
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Created only by LibraryPage, never inflated. Gesture dispatch needs this page's
// existing list and its optional vault action, which a Context-only constructor lacks.
@SuppressLint("ViewConstructor")
private class LibrarySurface(
    private val owner: MainActivity, private val list: ListView, private val open: (() -> Unit)?
) : FrameLayout(owner) {
    private var start = 0f
    private var possible = false

    init {
        if (open != null) ViewCompat.addAccessibilityAction(this, owner.getString(R.string.lib_vault_open)) { _, _ ->
            open.invoke()
            true
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (open != null) when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                start = event.y
                possible = !list.canScrollVertically(-1)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> possible = false
            MotionEvent.ACTION_UP -> {
                if (possible && event.y - start > owner.dp(138)) {
                    possible = false
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                    open.invoke()
                    return true
                }
                possible = false
            }
        }
        return super.dispatchTouchEvent(event)
    }
}

internal class LibraryPage(
    private val library: Library,
    private val title: () -> String,
    private val source: () -> List<Transfer>,
    private val main: Boolean = false,
    private val folder: FolderPage? = null,
    private val shelf: String? = null,
    private val searching: Boolean = false
) {
    private val activity = library.activity
    private val rows: MediaRows = MediaRows(activity, ::click, ::more, { select(it) }, compact = shelf != null)
    private val controls = activity.column()
    private val extras = activity.column()
    private val footer = if (searching) activity.column() else null
    private val index = if (searching) LibrarySearch() else null
    private var scan: Job? = null
    private var cachedSource: List<Transfer>? = null
    private var cachedOrder = LibraryOrder.NEWEST
    private var cachedKind = 0
    private var cachedTerm = ""
    private var cachedView = LibraryMatches(emptyList())
    private val empty = FrameLayout(activity)
    private val heading by lazy(LazyThreadSafetyMode.NONE) { activity.label("", 16, activity.ink, true) }
    private val search by lazy(LazyThreadSafetyMode.NONE) {
        activity.field(if (shelf == null) "Buscar archivos locales" else "Buscar en la lista")
    }
    private val query get() = if (searching) search.text.toString().trim() else ""
    private var sort = if (main) LibraryOrder.entries.getOrNull(activity.prefs.getInt("fileSort", 0))
        ?: LibraryOrder.NEWEST else LibraryOrder.NEWEST
    private var kind = 0
    private val filterNames = listOf("Todo", "Solo vídeo", "Solo música", "Imágenes")
    private val filterAccent get() = if (activity.dark) 0xffe38f02.toInt() else 0xfffc9f03.toInt()
    private val tools = activity.row()
    private val filterButton by lazy(LazyThreadSafetyMode.NONE) {
        activity.buttonIcon(R.drawable.lib_filter, "Filtrar archivos") {
            filterPopup()
        }.apply {
            pad(8, 8)
            setOnLongClickListener { sorting(); true }
        }
    }
    private val layer = LibrarySurface(activity, rows.list, if (main) library::openVault else null)
    private val toTop = lazy(LazyThreadSafetyMode.NONE) {
        activity.buttonIcon(R.drawable.lib_top, "Volver al principio") {
            rows.list.setSelection(0)
        }.apply {
            background = activity.shape(activity.page, 25, activity.line)
            elevation = activity.dp(3).toFloat()
            layer.place(this, 44, 44, Gravity.END or Gravity.BOTTOM, 16, 28)
        }
    }

    private fun showTop(visible: Boolean) {
        if (visible || toTop.isInitialized()) toTop.value.isVisible = visible
    }

    private fun updateTools(visible: Boolean): Unit = with(activity) {
        tools.isVisible = visible
        if (!visible) return@with
        if (tools.isEmpty()) {
            tools.put(filterButton, 40, 40)
            tools.put(buttonIcon(R.drawable.ic_trash, "Seleccionar archivos") {
                select(null)
            }.apply { pad(8, 8) }, 40, 40)
            tools.put(buttonIcon(R.drawable.ic_search, "Buscar archivos") {
                openSearch()
            }.apply { pad(8, 8) }, 40, 40)
            if (shelf != null) tools.put(buttonIcon(R.drawable.ic_more, "Opciones de lista") {
                playlists.get(shelf)?.let { library.playlistActions(it, closeOnDelete = true) }
            }, 40, 40)
        }
        filterButton.setColorFilter(if (kind == 0) ink else filterAccent)
        filterButton.isSelected = kind != 0
        ViewCompat.setStateDescription(filterButton, uiText(filterNames[kind]))
    }

    val view: LinearLayout = with(activity) {
        rows.list.addHeaderView(extras, null, false)
        if (footer != null) rows.list.addFooterView(footer, null, false)
        column().apply {
            if (searching) put(row().apply {
                put(buttonIcon(R.drawable.ic_back, "Atrás") { pop() }, 48, 48)
                put(search, 0, 48, 1f)
                put(buttonIcon(R.drawable.ic_close, "Borrar búsqueda") { search.setText("") }, 48, 48)
            }, full, 56) else {
                put(row().apply {
                    if (main) setPadding(0, dp(8), 0, 0)
                    else put(buttonIcon(R.drawable.ic_back, "Atrás") { pop() }, 46, 46)
                    if (main) {
                        put(row().apply {
                            put(heading, wrap, full, left = 16)
                            put(icon(R.drawable.ic_forward, soft).apply { rotation = 90f }, 14, 14, left = 5)
                            contentDescription = uiText("Mis archivos. Más opciones")
                            action { library.settings() }
                        }, 0, full, 1f)
                    } else put(heading, 0, full, 1f, left = 6)
                    put(tools, wrap, 48, right = 8)
                }, full, 56)
            }
            put(controls)
            put(layer.apply {
                place(rows.list)
                place(empty)
            }, full, 0, 1f)
        }
    }

    init {
        rows.list.setPadding(0, 0, 0, activity.dp(64))
        rows.list.clipToPadding = false
        rows.list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                showTop(first > 7)
            }
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        })
        if (searching) search.doAfterTextChanged { render() }
    }

    fun show() {
        library.observe(view, { scan?.cancel(); rows.clear() }, ::render)
        if (searching) search.showKeyboard()
        else if (shelf != null) PlaybackService.instance?.current?.local?.uri?.let { rows.reveal(it) }
    }

    fun revealFile(task: Transfer): Boolean {
        if (task.stage != Stage.DONE || task.privateDownload || !task.uri.startsWith("content://")) return false
        if (source().none { it.uri == task.uri }) return false
        kind = 0
        render()
        return rows.reveal(task.uri)
    }

    fun selectKind(type: Int) {
        kind = type
        render()
        rows.list.setSelection(0)
    }

    private fun openSearch() {
        val screen = LibraryPage(library, title, source, folder = folder, shelf = shelf, searching = true)
        screen.kind = kind
        screen.sort = sort
        screen.show()
    }

    private fun online(term: String, missing: Boolean): View = with(activity) {
        val template = if (missing) "Sin resultados. Buscar «{0}» en línea"
            else "¿No encuentras lo que buscas? Buscar «{0}» en línea"
        // Compute the argument offset independently of the user's text. A one-letter
        // query may also occur in the sentence after the link.
        val formatted = uiFormat(template, "\uFFFC")
        val start = formatted.indexOf('\uFFFC')
        val wording = formatted.replace("\uFFFC", term)
        val prompt = label("", if (missing) 16 else 12, soft, lines = 5)
        prompt.gravity = Gravity.CENTER
        prompt.minimumHeight = dp(48)
        prompt.pad(24)
        prompt.text = SpannableString(wording).apply {
            if (start >= 0) {
                setSpan(StyleSpan(Typeface.BOLD), start, start + term.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(filterAccent), start, start + term.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        prompt.action {
            if (query == term && term.isNotBlank()) {
                hideKeyboard()
                activity.search(initial = term, submitInitial = true)
            }
        }
        prompt
    }

    fun render() {
        val term = query
        val input = if (searching && term.isBlank()) emptyList() else source()
        val same = cachedSource === input && cachedKind == kind && cachedOrder == sort && cachedTerm == term
        if (same) {
            if (scan?.isActive != true) showResults(cachedView)
            return
        }
        scan?.cancel()
        cachedSource = input
        cachedKind = kind
        cachedOrder = sort
        cachedTerm = term
        if (index == null) {
            val display = if (kind == 0) input else input.filter { it.matchesKind(kind) }
            cachedView = LibraryMatches(sort.applyTo(display), folder?.folders.orEmpty())
            showResults(cachedView)
            return
        }
        // No stale rows can be clicked while the latest query is being scanned.
        rows.list.isVisible = false
        empty.isVisible = false
        showTop(false)
        footer?.removeAllViews()
        if (term.isEmpty()) {
            cachedView = LibraryMatches(emptyList())
            showResults(cachedView)
            return
        }
        scan = activity.lifecycleScope.launch {
            val result = index.find(input, term, kind, sort, grouped = shelf == null && folder == null,
                folders = folder?.folders.orEmpty())
            if (query != term || cachedSource !== input) return@launch
            cachedView = result
            showResults(result)
            rows.list.setSelection(0)
        }
    }

    private fun showResults(result: LibraryMatches): Unit = with(activity) {
        val items = result.items
        if (!searching) {
            heading.text = title()
            updateTools(!main || items.isNotEmpty() || kind != 0)
        }
        val term = query
        val children = result.folders
        rows.update(items, folders = children, openFolder = library::browse, sections = result.sections)
        controls.removeAllViews()
        extras.removeAllViews()
        if (!searching && !main && kind != 0) {
            controls.put(row().apply {
                put(uiLabel(filterNames[kind], 13, soft), 0, full, 1f, left = 16)
                put(buttonIcon(R.drawable.ic_close, "Quitar filtro") { selectKind(0) }, 40, 40)
            }, full, 40)
        }
        if (!searching && shelf != null && items.any { !it.image }) {
            controls.put(row().apply {
                put(uiLabel(fileCount(items.size), 14, soft, true), 0, full, 1f, left = 16)
                val active = PlaybackService.instance?.current?.local?.uri
                if (active != null && items.any { it.uri == active }) {
                    put(buttonIcon(R.drawable.lib_locate, "Ir al archivo en reproducción") {
                        rows.reveal(active)
                    }, 42, 42)
                }
                put(buttonIcon(R.drawable.lib_shuffle, "Aleatorio") {
                    library.play(items.first { !it.image }, items, true)
                }, 42, 42)
                put(row().apply {
                    put(icon(R.drawable.ic_play, ink), 16, 16, left = 6)
                    put(uiLabel("Reproducir todo", 14, ink, true), wrap, full, left = 4, right = 8)
                    action { library.play(items.first { !it.image }, items) }
                }, wrap, full, right = 8)
            }, full, 48)
        }
        if (folder != null && !searching) {
            if (items.isNotEmpty()) {
                extras.put(option(R.drawable.lib_plus, "Vincular estos archivos",
                    "Se conservarán los originales en su carpeta.") {
                    library.makeAvailable(items)
                    message("Archivos vinculados")
                })
            }
        }
        val noItems = items.isEmpty() && children.isEmpty() && extras.isEmpty()
        footer?.removeAllViews()
        if (searching && term.isNotBlank() && !noItems)
            footer?.put(online(term, false), top = 12, bottom = 66)
        rows.list.isVisible = !noItems
        empty.isVisible = noItems && (!searching || term.isNotBlank())
        empty.removeAllViews()
        if (empty.isVisible) empty.place(when {
            searching -> scroll(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                put(icon(R.drawable.ic_search, soft), 80, 80, top = 80)
                put(online(term, true), top = 16)
            })
            kind != 0 -> emptyLibrary(R.drawable.lib_empty, when (kind) {
                1 -> "Aún no hay vídeos"
                2 -> "Aún no hay música"
                else -> "Aún no hay imágenes"
            }, action = "Ver todo") { selectKind(0) }
            folder != null -> emptyLibrary(R.drawable.ic_folder, "Carpeta vacía")
            shelf == HISTORY -> emptyLibrary(R.drawable.ic_history, "Aún no hay reproducciones",
                if (playlists.recording) "Tus reproducciones locales aparecerán aquí."
                else "El historial está desactivado.", "Ajustes del historial") {
                playlists.get(HISTORY)?.let { library.playlistActions(it) }
            }
            shelf != null -> emptyLibrary(R.drawable.lib_playlist, "La lista está vacía",
                "Añade música o vídeos desde Mis archivos.", "Añadir archivos") {
                library.pickForPlaylist(shelf)
            }
            else -> emptyDownloads()
        })
        showTop(rows.list.firstVisiblePosition > 7 && !noItems)
    }

    private fun emptyDownloads(): View = with(activity) {
        scroll(column().apply {
            gravity = Gravity.CENTER
            pad(32, 12)
            put(icon(R.drawable.lib_empty, if (dark) soft else 0xffe4e4e4.toInt()), 80, 80)
            put(uiLabel("Aún no hay archivos. Prueba las formas de abajo para descargar", 14, soft,
                lines = 3).apply { gravity = Gravity.CENTER }, top = 24)
            put(row().apply {
                gravity = Gravity.CENTER
                background = shape(0, 24, line)
                put(icon(R.drawable.ic_search), 20, 20, right = 8)
                put(uiLabel("Buscar", 14, ink, true), wrap, full)
                action { activity.select(0); activity.search() }
            }, 168, 36, top = 24)
        })
    }

    private fun filterPopup(): Unit = with(activity) {
        val panel = column().apply {
            background = shape(page, 8)
            pad(0, 4)
        }
        val popup = PopupWindow(panel, dp(170), wrap, true).apply {
            elevation = dp(2).toFloat()
            isOutsideTouchable = true
            setBackgroundDrawable(0.toDrawable())
        }
        val ids = listOf(R.drawable.ic_close, R.drawable.ic_video, R.drawable.ic_music, R.drawable.lib_photo)
        val options = listOf("Cancelar filtro", "Solo vídeo", "Solo música", "Imagen, etc.")
        for (index in listOf(2, 1, 3, 0)) {
            if (index == 0) {
                if (kind == 0) break
                panel.put(View(activity).apply { setBackgroundColor(line) }, full, 1,
                    left = 16, right = 16, top = 4, bottom = 4)
            }
            val color = if (kind == index) filterAccent else ink
            panel.put(row().apply {
                isSelected = kind == index
                put(icon(ids[index], color), 24, 24, left = 16)
                put(uiLabel(options[index], 14, color, lines = 2), 0, full, 1f, left = 16, right = 8)
                action {
                    popup.dismiss()
                    if (index != kind) selectKind(index)
                }
            }, full, 48)
        }
        val offset = if (filterButton.layoutDirection == View.LAYOUT_DIRECTION_RTL) -dp(45) else -dp(85)
        popup.showAsDropDown(filterButton, offset, 0)
    }

    internal fun sorting(): Unit = with(activity) {
        sheet(column().apply {
            put(heading("Ordenar por"), full, 48)
            for (choice in LibraryOrder.entries) {
                val label = if (choice == LibraryOrder.NEWEST && !main) "Orden original" else choice.label
                put(option(if (choice == sort) R.drawable.ic_check else R.drawable.lib_sort, label) {
                    sort = choice
                    if (main) prefs.edit { putInt("fileSort", choice.ordinal) }
                    pop()
                    render()
                    rows.list.setSelection(0)
                })
            }
            gap(12)
        })
    }

    private fun select(item: Transfer?) {
        if (rows.items.isEmpty()) {
            activity.message("No hay archivos para seleccionar.")
            return
        }
        library.selectFiles(rows.items, item, shelf)
    }

    private fun click(item: Transfer): Unit = library.play(item, rows.items)
    private fun more(item: Transfer): Unit = library.fileActions(item, rows.items, shelf)
}
