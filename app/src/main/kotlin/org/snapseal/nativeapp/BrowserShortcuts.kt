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

/** Changes are staged locally. Removing a tile here never deletes its bookmark. */
internal fun MainActivity.editQuickSites(store: BrowserStore, saved: () -> Unit = {}) {
    val initial = store.bookmarks.filter { it.quick }
    if (initial.isEmpty()) return message("No quedan accesos rápidos.")
    val original = initial.map { it.url }
    val order = initial.toMutableList()
    val panel = column()
    val list = ListView(this).apply {
        divider = null
        isVerticalScrollBarEnabled = true
    }
    val empty = uiLabel("No quedan accesos rápidos.", 15, soft, lines = 3).apply {
        gravity = Gravity.CENTER
        pad(20)
    }
    class Tile(val owner: ListView, val url: String)
    lateinit var adapter: BaseAdapter
    val undo = buttonIcon(R.drawable.lib_restore, "Deshacer cambios") {}
    val save = pill("Guardar") {
        if (!store.arrangeShortcuts(original, order.map { it.url })) {
            message("Los accesos han cambiado. Vuelve a abrir la lista.")
            return@pill
        }
        pop()
        saved()
        message("Acceso rápido actualizado")
    }
    fun update() {
        val changed = order != initial
        undo.isEnabled = changed
        undo.alpha = if (changed) 1f else .4f
        save.isEnabled = changed
        save.alpha = if (changed) 1f else .5f
        empty.isVisible = order.isEmpty()
        adapter.notifyDataSetChanged()
    }
    fun move(from: Int, to: Int) {
        if (from !in order.indices || to !in order.indices || from == to) return
        order.add(to, order.removeAt(from))
        update()
        if (to <= list.firstVisiblePosition || to >= list.lastVisiblePosition) list.smoothScrollToPosition(to)
    }
    undo.action {
        order.clear()
        order.addAll(initial)
        update()
    }
    adapter = object : BaseAdapter() {
        override fun getCount() = order.size
        override fun getItem(position: Int) = order[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position)
            val site = siteForUrl(item.url)
            return row().apply {
                minimumHeight = dp(68)
                put(icon(site?.icon ?: R.drawable.ic_world, if (site == null) soft else null), 24, 24, left = 16)
                put(column().apply {
                    put(label(item.title, 15, ink, true, 2))
                    put(label(browserHost(item.url), 12, soft), top = 3)
                }, 0, wrap, 1f, left = 12, top = 8, bottom = 8)
                put(buttonIcon(R.drawable.site_up, uiFormat("Subir {0}", item.title)) {
                    move(position, position - 1)
                }.apply {
                    isEnabled = position > 0
                    alpha = if (isEnabled) 1f else .3f
                }, 44, 48)
                put(buttonIcon(R.drawable.site_down, uiFormat("Bajar {0}", item.title)) {
                    move(position, position + 1)
                }.apply {
                    isEnabled = position < order.lastIndex
                    alpha = if (isEnabled) 1f else .3f
                }, 44, 48)
                put(buttonIcon(R.drawable.ic_close, uiFormat("Quitar {0} de Acceso rápido", item.title)) {
                    order.remove(item)
                    update()
                }, 44, 48, right = 4)
                setOnLongClickListener { source ->
                    source.startDragAndDrop(ClipData.newPlainText(uiText("Reordenar"), ""),
                        View.DragShadowBuilder(source), Tile(list, item.url), 0)
                }
                setOnDragListener { target, event ->
                    val tile = event.localState as? Tile ?: return@setOnDragListener false
                    if (tile.owner !== list) return@setOnDragListener false
                    when (event.action) {
                        DragEvent.ACTION_DRAG_ENTERED -> target.background = shape(surface, 10, yellow)
                        DragEvent.ACTION_DROP -> list.post {
                            move(order.indexOfFirst { it.url == tile.url }, order.indexOf(item))
                        }
                        DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> target.background = null
                    }
                    true
                }
            }
        }
    }
    list.adapter = adapter
    panel.put(row().apply {
        put(buttonIcon(R.drawable.ic_back, "Atrás") { pop() }, 48, 48)
        put(uiLabel("Editar accesos rápidos", 19, ink, true, 2), 0, full, 1f)
        put(undo, 48, 48)
    }, full, 58)
    panel.put(uiLabel("Mantén pulsado y arrastra un sitio para moverlo. Si lo quitas de aquí, seguirá en tus marcadores.",
        14, soft, lines = 5), left = 16, right = 16, top = 6, bottom = 10)
    panel.put(FrameLayout(this).apply { place(list); place(empty) }, full, 0, 1f)
    panel.put(row().apply {
        put(pill("Cancelar", false) { pop() }, 0, 44, 1f, right = 6)
        put(save, 0, 44, 1f, left = 6)
    }, full, 52, left = 16, right = 16, top = 8, bottom = 12)
    update()
    push(panel)
}
