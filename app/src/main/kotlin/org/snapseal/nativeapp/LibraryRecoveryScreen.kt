package org.snapseal.nativeapp

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ListView
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private object DeletedLinks {
    private var instance: DeletedSourceStore? = null

    @Synchronized fun get(context: Context): DeletedSourceStore {
        instance?.let { return it }
        val app = context.applicationContext
        val data by lazy { app.getSharedPreferences("library-deleted-sources", Context.MODE_PRIVATE) }
        return DeletedSourceStore(
            enabled = { app.prefs.getBoolean("sourceHistory", true) },
            read = { runCatching { data.getString("links", "").orEmpty() }.getOrDefault("") },
            write = { value -> data.edit { if (value.isEmpty()) remove("links") else putString("links", value) } }
        ).also { instance = it }
    }
}

internal val Context.deletedSources get() = DeletedLinks.get(this)
internal fun Context.clearDeletedSources() = deletedSources.clear()

/** Called only after a new public download has been successfully published. */
internal suspend fun Context.forgetRecoveredSource(url: String, index: Int) = withContext(Dispatchers.IO) {
    deletedSources.forgetPage(url, index)
}

/** One dialog, one consent. There is no default or saved checkbox state. */
internal class RemovalChoice(
    val view: View, private val checkbox: CheckBox, private val offer: DeletedSourceStore.Consent
) {
    private var confirmed = false
    fun permit(): DeletedSourceStore.Consent? {
        if (confirmed) return null
        confirmed = true
        return offer.takeIf { checkbox.isChecked }
    }
}

internal fun MainActivity.recoveryChoice(
    items: List<Transfer>, downloaded: List<Transfer>, store: DeletedSourceStore = deletedSources
): RemovalChoice? {
    val offer = store.offer() ?: return null
    if (items.none { it.url.isNotEmpty() }) return null
    val current = downloaded.associateBy { it.id }
    if (items.none { item ->
        item.recoveryPageIfOwned(item.sameRemoval(current[item.id])) != null
    }) return null
    val checkbox = CheckBox(this).apply {
        text = uiText("Guardar enlaces para volver a descargar")
        isChecked = false
        isSaveEnabled = false
        setTextColor(ink)
        buttonTintList = ColorStateList.valueOf(ink)
        textSize = 14f
        minHeight = dp(48)
    }
    val extra = column().apply {
        put(checkbox, top = 8)
        put(uiLabel("Solo se guardarán las páginas públicas disponibles y la posición de cada elemento. " +
            "Los enlaces seguirán en el historial al vaciar la Papelera.", 13, soft, lines = 6), left = 4)
    }
    return RemovalChoice(extra, checkbox, offer)
}

internal fun MainActivity.showDeletedSources(
    store: DeletedSourceStore = deletedSources,
    batch: (List<Clip>) -> Unit = { batchLinks(it) },
    open: (DeletedSource) -> Unit = { choose(it.page, itemIndex = it.index) }
) = RecoveryHistory(this, store, open, batch).show()

/** Only explicit taps leave this local screen. The multi-item path opens the
 * normal batch review, which still requires format and download confirmation. */
private class RecoveryHistory(
    private val activity: MainActivity, private val store: DeletedSourceStore,
    private val open: (DeletedSource) -> Unit, private val batch: (List<Clip>) -> Unit
) : BaseAdapter() {
    private var entries = emptyList<DeletedSource>()
    private var selecting = false
    private val selected = mutableSetOf<DeletedSource>()
    private val toolbar = activity.row()
    private val footer = activity.row()
    private val empty = activity.emptyLibrary(R.drawable.ic_history, "No hay enlaces guardados")
    private val list = ListView(activity).apply {
        divider = null
        setItemsCanFocus(true)
        adapter = this@RecoveryHistory
    }
    private var monitor: Job? = null

    fun show(): Unit = with(activity) {
        val body = column().apply {
            put(toolbar, full, 56)
            put(empty, full, 0, 1f)
            put(list, full, 0, 1f)
            put(footer, full, 72)
        }
        empty.isVisible = false
        footer.isVisible = false
        update()
        push(body, dispose = { monitor?.cancel() }, onBack = {
            if (!selecting) false else {
                cancel()
                true
            }
        })
        monitor = lifecycleScope.launch {
            withContext(Dispatchers.IO) { store.entries() }
            store.changes.filterNotNull().collect { rows ->
                entries = rows
                selected.retainAll(rows.toSet())
                if (rows.isEmpty()) selecting = false
                list.isVisible = rows.isNotEmpty()
                empty.isVisible = rows.isEmpty()
                update()
            }
        }
    }

    private fun cancel() {
        selected.clear()
        selecting = false
        update()
    }

    private fun toggle(item: DeletedSource) {
        if (store.resolve(item) == null) return
        selecting = true
        if (!selected.add(item)) selected.remove(item)
        update()
    }

    private fun display(entry: DeletedSource): String {
        val host = URI(entry.page).host.removePrefix("www.")
        return if (entry.index > 0) host + "  ·  " +
            activity.uiFormat("Elemento {0}", entry.index.toString()) else host
    }

    private fun download(): Unit = with(activity) {
        if (!canFinishAction(footer)) return@with
        val current = store.resolve(selected)
        if (current.size == 1) open(current.first())
        else if (current.isNotEmpty()) batch(current.map {
            Clip(it.page, display(it), itemIndex = it.index, automaticName = true)
        })
    }

    private fun remove(chosen: Set<DeletedSource>): Unit = with(activity) {
        val rows = store.resolve(chosen)
        if (rows.isEmpty()) return@with
        val one = rows.size == 1
        val title = if (one) "¿Quitar este enlace?" else
            uiFormat("Quitar {0} del historial", uiFormat("{0} enlaces", rows.size.toString()))
        val detail = if (one) "Se quitará del historial sin eliminar archivos."
            else "Esta operación no se puede deshacer."
        libraryConfirm(title, detail, "Quitar") {
            val current = store.resolve(rows.toSet())
            if (current.isNotEmpty()) store.forget(current.mapTo(hashSetOf()) { it.entry })
            if (selecting) cancel()
        }
    }

    private fun update(): Unit = with(activity) {
        toolbar.removeAllViews()
        footer.removeAllViews()
        footer.isVisible = selecting
        if (selecting) {
            val count = if (selected.size == 1) uiText("1 seleccionado")
                else uiFormat("{0} seleccionados", selected.size.toString())
            toolbar.put(buttonIcon(R.drawable.ic_close, "Cancelar selección", run = ::cancel), 48, 48)
            toolbar.put(label(count, 17, ink, true), 0, full, 1f, left = 6)
            val all = selected.size == entries.size
            toolbar.put(uiLabel(if (all) "Ninguno" else "Seleccionar todo", 14, ink, true).apply {
                pad(12)
                action {
                    if (all) selected.clear() else selected.addAll(entries)
                    update()
                }
            }, wrap, full, right = 4)
            val removeButton = pill("Quitar", false) {
                if (canFinishAction(footer)) remove(selected.toSet())
            }
            val downloadButton = pill("Descargar de nuevo", run = ::download)
            for (button in listOf(removeButton, downloadButton)) {
                button.isEnabled = selected.isNotEmpty()
                button.alpha = if (button.isEnabled) 1f else .45f
            }
            footer.put(removeButton, 0, 46, 1f, left = 12, right = 5)
            footer.put(downloadButton, 0, 46, 1.6f, left = 5, right = 12)
        } else {
            toolbar.put(libraryBar(uiText("Historial de descargas eliminadas")) {
                if (entries.isNotEmpty()) {
                    put(buttonIcon(R.drawable.lib_select, "Seleccionar varios") {
                        selecting = true
                        update()
                    }, 46, 48)
                    put(buttonIcon(R.drawable.ic_trash, "Borrar historial") {
                        libraryConfirm("Borrar historial",
                            "¿Borrar los enlaces de archivos eliminados? Tus archivos se conservarán.",
                            "Borrar") { store.clear() }
                    }, 46, 48)
                }
            }, full, full)
        }
        notifyDataSetChanged()
    }

    override fun getCount() = entries.size
    override fun getItem(position: Int) = entries[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val binding = convertView?.tag as? HistoryRow ?: HistoryRow()
        binding.bind(entries[position])
        return binding.record
    }

    private inner class HistoryRow {
        private lateinit var entry: DeletedSource
        private val host = activity.label("", 15, activity.ink, true)
        private val page = activity.label("", 12, activity.soft, lines = 2)
        private val marker = activity.row()
        private val controls = activity.row()
        val record = activity.row()

        private fun select() {
            if (!activity.canFinishAction(record)) return
            if (selecting) toggle(entry) else store.resolve(entry)?.let(open)
        }

        init {
            with(activity) {
                record.tag = this@HistoryRow
                record.put(marker, 24, 24, left = 16)
                marker.action(::select)
                record.put(column().apply {
                    put(host)
                    put(this@HistoryRow.page, top = 4)
                    action(::select)
                    setOnLongClickListener {
                        if (canFinishAction(record)) toggle(entry)
                        true
                    }
                }, 0, wrap, 1f, left = 16, top = 14, right = 8, bottom = 14)
                controls.put(buttonIcon(R.drawable.ic_download, "Descargar de nuevo", run = ::select), 48, 48)
                controls.put(buttonIcon(R.drawable.ic_close, "Quitar") {
                    if (canFinishAction(record)) remove(setOf(entry))
                }, 46, 48, right = 6)
                record.put(controls, wrap, 48)
            }
        }

        fun bind(item: DeletedSource) {
            entry = item
            val caption = display(item)
            host.text = caption
            page.text = item.page
            controls.isVisible = !selecting
            marker.isVisible = selecting
            marker.removeAllViews()
            record.isSelected = item in selected
            if (selecting) {
                marker.put(activity.checkmark(record.isSelected), 24, 24)
                marker.isSelected = record.isSelected
                marker.contentDescription = activity.uiFormat("Seleccionar {0}", caption)
            }
        }
    }
}
