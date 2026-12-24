package org.snapseal.nativeapp

import android.content.Context
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import android.view.*
import android.widget.*


internal fun Context.availableItems(count: Int) = if (count == 1) uiText("1 elemento disponible")
    else uiFormat("{0} elementos disponibles", count.toString())

fun Context.checkmark(checked: Boolean) = FrameLayout(this).apply {
    background = if (checked) shape(yellow, 12) else shape(page, 12, soft)
    if (checked) place(icon(R.drawable.ic_check, blackInk), 15, 15)
    isSelected = checked
    contentDescription = uiText(if (checked) "Seleccionado" else "Sin seleccionar")
}

fun MainActivity.privateToggle(on: Boolean, apply: (Boolean) -> Unit) = Switch(this).apply {
    setText(R.string.save_private)
    textSize = 14f
    setTextColor(ink)
    pad(16)
    isChecked = on
    setOnCheckedChangeListener { _, checked ->
        if (checked && !vaultReady()) {
            isChecked = false
            sheet(column().apply {
                put(heading("Configura tu bóveda"), full, 48)
                put(uiLabel("Crea un PIN antes de guardar descargas privadas.", 15, soft, lines = 3),
                    left = 16, top = 6, right = 16, bottom = 10)
            }, pill("Crear PIN") { pop(); openVault() })
        } else apply(checked)
    }
}

fun MainActivity.batchLinks(links: List<Clip>, privateSession: Boolean = false) {
    val selection = BatchSelection(links)
    val clips = selection.items
    if (links.any { it.live }) {
        message("Las emisiones en directo no se pueden descargar.")
        if (clips.isEmpty()) return
    }
    if (clips.isEmpty()) return message("No hay enlaces para descargar.")
    showBatch(selection, privateSession)
}

/** Read the current page once at gesture time. A stale or non-video row
 * keeps its normal menu, and can never launch an unrelated preselected batch. */
internal fun MainActivity.batchFromVideo(
    clip: Clip, batch: () -> List<Clip>, fallback: (() -> Unit)? = null
) {
    val links = batch()
    val selection = BatchSelection(links, clip)
    if (selection.focus < 0) {
        if (fallback == null) onlineMenu(clip, links) else fallback()
        return
    }
    showBatch(selection, privateSession = false)
}

private fun MainActivity.showBatch(selection: BatchSelection, privateSession: Boolean) {
    val clips = selection.items
    val active = selection::active
    val screen = column()
    val total = label("", 17, ink, true)
    val selectAll = row()
    val button = pill("Descargar") { batchQuality(active()) }
    val listen = pill("Escuchar", false) { playback.openList(active(), 0, true, privateSession = privateSession) }
    val queue = buttonIcon(R.drawable.lib_playlist, "Añadir a la cola") { playback.enqueueOnline(active(), privateSession = privateSession) }
    val list = ListView(this).apply {
        divider = null
        isVerticalScrollBarEnabled = false
    }
    val coverWidth = (resources.configuration.screenWidthDp - 236).coerceIn(84, 120)
    val top = buttonIcon(R.drawable.site_up, "Volver al principio", soft) {
        list.setSelectionFromTop(0, 0)
    }.apply { isVisible = false }
    list.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView, scrollState: Int) = Unit
        override fun onScroll(view: AbsListView, first: Int, visible: Int, count: Int) {
            top.isVisible = first > 0
        }
    })
    lateinit var adapter: BaseAdapter
    fun update() {
        val all = selection.all
        total.text = getString(R.string.batch_count, selection.size, clips.size)
        button.text = uiText(if (selection.size == 0) "Descargar" else "Descargar (${selection.size})")
        listen.text = if (selection.size == 0) uiText("Escuchar") else uiFormat("Escuchar {0}", selection.size.toString())
        listen.pad(6)
        button.pad(6)
        listOf(button, listen, queue).forEach { it.isEnabled = selection.size > 0; it.alpha = if (it.isEnabled) 1f else .45f }
        selectAll.removeAllViews()
        val mark = if (!all && selection.size > 0) FrameLayout(this).apply {
            background = shape(yellow, 10)
            place(View(context).apply { background = shape(page, 8) }, 16, 16)
            place(View(context).apply { background = shape(yellow, 6) }, 12, 12)
            contentDescription = total.text
        } else checkmark(all)
        selectAll.put(FrameLayout(this).apply { place(mark, 20, 20) }, 24, 24, left = 14)
        selectAll.put(uiLabel(if (all) "Desmarcar todo" else "Seleccionar todo", 14),
            0, full, 1f, left = 10)
        selectAll.put(top, 44, 44, right = 6)
        selectAll.action {
            selection.toggleAll()
            update()
        }
        adapter.notifyDataSetChanged()
    }
    adapter = object : BaseAdapter() {
        override fun getCount() = clips.size
        override fun getItem(position: Int) = clips[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, reuse: View?, parent: ViewGroup): View {
            val clip = clips[position]
            val selected = selection.selected(clip)
            return row().apply {
                minimumHeight = dp(74)
                put(checkmark(selected), 20, 20, left = 16, right = 16)
                if (clip.cover.isNotEmpty()) put(onlineCover(clip), coverWidth, (coverWidth * 3 + 2) / 5,
                    top = 8, right = 16, bottom = 8)
                put(column().apply {
                    put(label(clip.title, 14, ink, true, 2))
                    put(label(clip.author.ifEmpty { clip.url.toUri().host.orEmpty() }, 12, soft), top = 4)
                    val detail = displayViews(clip.views).ifEmpty { clip.published }
                    if (detail.isNotBlank()) put(label(detail, 12, soft), top = 4)
                }, 0, wrap, 1f, top = 6, right = 4, bottom = 6)
                put(buttonIcon(R.drawable.ic_edit, uiFormat("Cambiar nombre de {0}", clip.title), soft) {
                    editDownloadTitle(clip.title) { title ->
                        clips[position] = clip.copy(title = title, automaticName = false)
                        update()
                    }
                }, 44, 44, right = 6)
                isSelected = selected
                isActivated = selected
                action {
                    selection.toggle(position)
                    update()
                }
            }
        }
    }
    list.adapter = adapter
    screen.put(row().apply {
        put(buttonIcon(R.drawable.ic_close, "Cancelar selección") { pop() }, 48, 48)
        put(total, 0, full, 1f)
        put(queue, 44, 44, right = 6)
    }, full, 48)
    screen.put(selectAll, full, 48)
    screen.put(View(this).apply { setBackgroundColor(line) }, full, 1)
    screen.put(list, full, 0, 1f)
    screen.put(row().apply {
        put(listen, 0, full, 1f, right = 10)
        put(button, 0, full, 1.35f)
    }, full, 44, left = 16, top = 14, right = 16, bottom = 16)
    update()
    if (selection.focus >= 0) {
        list.setSelectionFromTop(selection.initialRow, 0)
        // The reference offset assumes several rows fit. Small windows or
        // enlarged fonts can put the pressed item below the visible area.
        list.doOnLayout {
            val target = list.getChildAt(selection.focus - list.firstVisiblePosition)
            if (target == null || target.bottom > list.height || target.top < 0) {
                val rowHeight = target?.height ?: list.getChildAt(0)?.height ?: dp(74)
                list.setSelectionFromTop(selection.focus, ((list.height - rowHeight) / 2).coerceAtLeast(0))
            }
        }
    }
    push(screen)
}

private fun MainActivity.batchQuality(clips: List<Clip>) {
    if (clips.isEmpty()) return
    val formats = batchFormats(app.engine.canConvert)
    val list = column()
    val content = column()
    var locked = false
    var selected = formats.firstOrNull { it.label == prefs.getString("batchQuality", "") }
        ?: formats.firstOrNull { it.label == "Hasta 720p" } ?: formats.first()
    content.put(icon(R.drawable.ic_download), full, 24, top = 22)
    content.put(label(availableItems(clips.size), 16).apply {
        gravity = Gravity.CENTER
    }, top = 10)
    content.put(View(this).apply { setBackgroundColor(line) }, full, 1, top = 10, bottom = 8)
    content.put(uiLabel("Se elegirá el mejor formato disponible de cada archivo dentro de este límite.", 13, soft, lines = 3),
        left = 16, right = 16, bottom = 8)
    content.put(uiLabel("Descargar vídeo como", 20, ink, true), full, 40, left = 17)
    content.put(privateToggle(false) { locked = it }, full, 48)
    content.put(list)
    fun render() {
        list.removeAllViews()
        formats.forEach { format ->
            val on = format == selected
            list.put(row().apply {
                if (on) setBackgroundColor(getColor(R.color.highlight))
                put(icon(if (format.audio) R.drawable.ic_music else R.drawable.ic_video, soft), 22, 22, left = 16)
                put(uiLabel(format.label, 15, ink, on), 0, full, 1f, left = 16)
                put(checkmark(on), 20, 20, right = 18)
                action { if (!on) { selected = format; render() } }
            }, full, 50)
        }
    }
    render()
    lateinit var confirm: TextView
    confirm = pill("Descargar (${clips.size})") {
        if (locked && !vaultReady()) return@pill openVault()
        prefs.edit { putString("batchQuality", selected.label) }
        requestTransfer(clips, selected, locked, confirm)
    }
    sheet(content, confirm)
}
