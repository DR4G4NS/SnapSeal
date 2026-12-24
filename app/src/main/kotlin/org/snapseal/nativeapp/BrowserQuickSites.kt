package org.snapseal.nativeapp

import android.content.ClipData
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import androidx.core.view.isVisible

private class ShortcutDrag(val url: String, val owner: View)

/** A local drag never puts the page address on the clipboard or in the drag data. */
internal fun MainActivity.allowShortcutDrag(
    tile: View, owner: View, item: BrowserEntry, store: BrowserStore, count: Int
) {
    tile.setOnLongClickListener {
        if (count == 1 || !it.startDragAndDrop(ClipData.newPlainText(uiText("Acceso rápido"), ""),
                View.DragShadowBuilder(it), ShortcutDrag(item.url, owner), 0)) {
            browserEdit(item, previous = item.url, store = store)
        }
        true
    }
    tile.setOnDragListener { view, event ->
        val source = event.localState as? ShortcutDrag
        if (source?.owner !== owner) return@setOnDragListener false
        when (event.action) {
            DragEvent.ACTION_DRAG_ENTERED -> view.background = shape(surface, 10, yellow)
            DragEvent.ACTION_DROP -> owner.post { store.moveShortcut(source.url, item.url) }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> view.background = null
        }
        true
    }
}

/** List mode for the same shortcuts shown in the horizontal strip. */
internal fun MainActivity.quickSiteList(store: BrowserStore = browserStore, target: ((String) -> Unit)? = null) {
    val panel = column()
    val list = ListView(this).apply { divider = null }
    var entries = store.bookmarks.filter { it.quick }
    fun open(url: String) {
        if (target == null) browser(url) else { pop(); target(url) }
    }
    val edit = buttonIcon(R.drawable.ic_trash, "Editar accesos rápidos") { editQuickSites(store) }
    val adapter = object : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val entry = getItem(position)
            val site = siteForUrl(entry.url)
            return row().apply {
                minimumHeight = dp(64)
                put(FrameLayout(this@quickSiteList).apply {
                    background = shape(surface, 16)
                    val size = if (site == null) 24 else 32
                    place(icon(site?.icon ?: R.drawable.ic_world, if (site == null) soft else null), size, size)
                }, 32, 32, left = 16)
                put(column().apply {
                    put(label(entry.title, 15, ink))
                    put(label(entry.url, 12, soft), top = 4)
                }, 0, wrap, 1f, left = 16, right = 4)
                put(buttonIcon(R.drawable.ic_edit, uiFormat("Opciones de {0}", entry.title)) {
                    browserEdit(entry, entry.url, store)
                }, 44, 44, right = 4)
                action { open(entry.url) }
                allowShortcutDrag(this, list, entry, store, entries.size)
            }
        }
    }
    list.adapter = adapter
    val empty = scroll(column().apply {
        gravity = Gravity.CENTER
        pad(22)
        put(icon(R.drawable.web_empty_pages, null), 100, 100, bottom = 12)
        put(uiLabel("Elige sitios de tus marcadores o añade una dirección HTTPS.", 15, soft,
            lines = 4).apply { gravity = Gravity.CENTER }, bottom = 18)
        put(pill("Mis sitios web", false) { browserList(false, store, ::open) }, wrap, 44)
    })
    fun refresh() {
        entries = store.bookmarks.filter { it.quick }
        edit.isEnabled = entries.isNotEmpty()
        edit.alpha = if (edit.isEnabled) 1f else .35f
        empty.isVisible = entries.isEmpty()
        list.isVisible = entries.isNotEmpty()
        adapter.notifyDataSetChanged()
    }
    panel.put(topBar("Acceso rápido",
        buttonIcon(R.drawable.ic_history, "Historial") { browserList(true, store, ::open) },
        edit,
        buttonIcon(R.drawable.site_plus, "Añadir acceso rápido") {
            browserEdit(BrowserEntry("", "", quick = true), store = store, shortcut = true)
        }), full, 56)
    panel.put(View(this).apply { setBackgroundColor(line) }, full, 1)
    panel.put(FrameLayout(this).apply { place(list); place(empty) }, full, 0, 1f)
    refresh()
    val watch = store.observeBookmarks(::refresh)
    push(panel, dispose = { store.stopObserving(watch) })
}
