package org.snapseal.nativeapp

import android.view.Gravity
import android.widget.AbsListView
import android.widget.FrameLayout
import androidx.core.view.isVisible

internal fun Library.pickFiles(
    items: List<Transfer>, label: String, checked: Set<String> = emptySet(),
    more: ((List<Transfer>) -> Unit)? = null, accepted: (List<Transfer>) -> Unit
) = showFileSelector(items, label, checked, more, removing = false, accepted = accepted)

private fun Library.showFileSelector(
    items: List<Transfer>, label: String, checked: Set<String>,
    more: ((List<Transfer>) -> Unit)?, removing: Boolean, accepted: (List<Transfer>) -> Unit
): Unit = with(activity) {
    var choices = LibraryChoices(items, checked)
    if (choices.items.isEmpty()) {
        message("No hay archivos disponibles.")
        return@with
    }
    val heading = label("", 16, ink, true)
    val space = label("", 12, soft)
    val toggle = label("", 14, ink, true).apply { gravity = Gravity.CENTER }
    fun deliver(run: (List<Transfer>) -> Unit) {
        val choice = choices.chosen()
        if (choice.isEmpty()) {
            message("Selecciona al menos un archivo.")
            return
        }
        pop()
        run(choice)
    }
    lateinit var submit: () -> Unit
    val button = pill(label) { submit() }
    val extra = more?.let { buttonIcon(R.drawable.ic_more, "Más acciones") { deliver(it) } }
    lateinit var rows: MediaRows
    fun repaint() {
        val count = choices.selected.size
        heading.text = getString(R.string.lib_count_selected, count)
        space.text = choices.bytes?.let(::bytesText).orEmpty()
        space.isVisible = space.text.isNotEmpty()
        toggle.text = uiText(if (choices.all) "Ninguno" else "Todo")
        button.isEnabled = count > 0
        button.alpha = if (count == 0) .45f else 1f
        extra?.isEnabled = button.isEnabled
        extra?.alpha = button.alpha
        rows.update(choices.items, choices.selected)
    }
    fun choose(item: Transfer) {
        choices.toggle(item)
        repaint()
    }
    rows = MediaRows(activity, ::choose, ::choose, ::choose)
    toggle.action { choices.toggleAll(); repaint() }
    val up = buttonIcon(R.drawable.lib_top, "Volver al principio") { rows.list.setSelection(0) }.apply {
        background = shape(page, 24, line)
        elevation = dp(3).toFloat()
        isVisible = false
    }
    rows.list.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
            up.isVisible = first > 7
        }
        override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
    })
    val body = column().apply {
        put(row().apply {
            put(buttonIcon(R.drawable.ic_close, "Cancelar selección") { pop() }, 48, 48)
            put(column().apply {
                gravity = Gravity.CENTER_VERTICAL
                put(heading)
                put(space)
            }, 0, full, 1f)
            put(toggle, 80, 48, right = 4)
        }, full, 48)
        put(FrameLayout(activity).apply {
            place(rows.list)
            place(up, 44, 44, Gravity.END or Gravity.BOTTOM, 16, 28)
        }, full, 0, 1f)
        put(row().apply {
            put(button, 0, full, 1f)
            if (extra != null) put(extra, 48, 44, left = 8)
        }, full, 44, left = 16, top = 16, right = 16, bottom = 16)
    }
    submit = {
        if (!removing) deliver(accepted) else {
            val before = choices
            val first = rows.list.firstVisiblePosition
            val offset = rows.list.getChildAt(0)?.top ?: 0
            confirmTrash(before.chosen()) {
                if (isTop(body) && before === choices) {
                    val updated = before.afterRemoval { storage.owned(it) || storage.linked(it) }
                    if (updated == null) pop() else {
                        val anchor = before.items.getOrNull(first)?.uri
                        choices = updated
                        repaint()
                        val index = updated.items.indexOfFirst { it.uri == anchor }
                        rows.list.setSelectionFromTop(if (index >= 0) index else first.coerceIn(0, updated.items.lastIndex), offset)
                    }
                }
            }
        }
    }
    repaint()
    push(body, rows::clear)
    if (choices.first > 0) rows.list.setSelectionFromTop(choices.first, 0)
}

internal fun Library.selectFiles(
    items: List<Transfer>, first: Transfer?, shelf: String? = null
) {
    val selected = first?.let { setOf(it.uri) }.orEmpty()
    val downloaded = items.any(storage::owned)
    val incoming = items.any { !storage.owned(it) && !storage.linked(it) }
    val action = when {
        shelf != null -> "Quitar de la lista"
        incoming -> "Vincular a Mis archivos"
        !downloaded -> "Desvincular"
        else -> "Eliminar"
    }
    showFileSelector(items, action, selected, more = { bulkActions(it, shelf) },
        removing = shelf == null && !incoming) { chosen ->
        if (shelf != null) removeFromPlaylist(shelf, chosen) else {
            makeAvailable(chosen)
            activity.message("Archivos vinculados")
        }
    }
}

private fun Library.bulkActions(items: List<Transfer>, shelf: String?): Unit = with(activity) {
    val playable = items.filterNot { it.image }
    val allOwned = items.all(storage::owned)
    val known = items.filter { storage.owned(it) || storage.linked(it) }
    sheet(column().apply {
        put(heading(if (items.size == 1) "1 seleccionado" else "${items.size} seleccionados"), full, 48)
        fun add(icon: Int, title: String, run: () -> Unit) {
            put(option(icon, title) { pop(); run() })
        }
        if (playable.isNotEmpty()) {
            add(R.drawable.ic_play, "Reproducir") { play(playable.first(), playable) }
            if (playable.size > 1) add(R.drawable.lib_shuffle, "Aleatorio") {
                play(playable.first(), playable, true)
            }
            add(R.drawable.lib_sharenext, "Reproducir a continuación") {
                makeAvailable(playable)
                playback.enqueue(playable, next = true)
            }
            add(R.drawable.lib_plus, "Añadir a la cola") {
                makeAvailable(playable)
                playback.enqueue(playable)
            }
            if (app.engine.canConvert) add(R.drawable.ic_music,
                if (playable.size == 1) "Convertir y cortar audio" else "Convertir a audio") {
                convertSelection(playable)
            }
            add(R.drawable.lib_playlist, "Añadir a una lista") {
                makeAvailable(playable)
                addToPlaylist(playable)
            }
            val favorites = playlists.get(FAVORITES)?.uris.orEmpty().toHashSet()
            if (playable.any { it.uri !in favorites }) add(R.drawable.lib_heart, "Añadir a Favoritos") {
                makeAvailable(playable)
                playlists.add(FAVORITES, playable.map { it.uri })
                refresh()
                message("Añadidos a Favoritos")
            }
            if (shelf != FAVORITES && playable.any { it.uri in favorites })
                add(R.drawable.lib_heart, "Quitar de Favoritos") { removeFromPlaylist(FAVORITES, playable) }
        }
        if (known.size < items.size) add(R.drawable.lib_plus, "Vincular a Mis archivos") {
            makeAvailable(items)
            message("Archivos vinculados")
        }
        add(R.drawable.ic_share, "Compartir archivos") { shareLocal(items) }
        add(R.drawable.ic_copy, "Copiar a una carpeta") { copies.choose(items) }
        if (allOwned) add(R.drawable.ic_folder, "Mover a otra carpeta") { copies.choose(items, move = true) }
        add(R.drawable.lib_lock, if (items.none(storage::owned)) "Copiar a la Bóveda" else "Mover a la Bóveda") {
            VaultScreen(this@bulkActions).show(items)
        }
        if (shelf != null) add(R.drawable.ic_close, "Quitar de la lista") { removeFromPlaylist(shelf, items) }
        if (known.isNotEmpty()) {
            if (known.any(storage::owned)) add(R.drawable.ic_close, "Quitar solo de Mis archivos") {
                libraryConfirm("¿Quitar de Mis archivos?",
                    "Se quitarán sus accesos en SnapSeal y en las listas. Los originales se conservarán.", "Quitar") {
                    fileOperation(known, "Quitando archivos…", "Archivos retirados") { forget(it) }
                }
            }
            add(R.drawable.ic_trash, if (known.any(storage::owned)) "Eliminar" else "Desvincular") {
                confirmTrash(known)
            }
        }
        gap(12)
    })
}
