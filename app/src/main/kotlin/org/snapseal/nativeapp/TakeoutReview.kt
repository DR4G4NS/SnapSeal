package org.snapseal.nativeapp

import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun MainActivity.takeoutGuide() {
    sheet(column().apply {
        put(heading("Importar desde YouTube"), full, 52)
        put(uiLabel("Elige el CSV de suscripciones o de los vídeos de una lista de YouTube.", 15, ink,
            lines = 4), left = 16, right = 16, bottom = 10)
        put(uiLabel("Extrae primero el CSV de tu copia de Google Takeout. Podrás revisar los elementos antes de añadirlos a SnapSeal. Tu cuenta de YouTube no cambiará.",
            14, soft, lines = 7), left = 16, right = 16, bottom = 12)
    }, pill("Elegir CSV") { pop(); documents.pickYoutubeExport() })
}

internal fun MainActivity.reviewYoutubeExport(uri: Uri) {
    var work: Job? = null
    val progress = loading(88)
    sheet(progress, dispose = { work?.cancel() })
    work = lifecycleScope.launch {
        val data = try {
            withContext(Dispatchers.IO) {
                val name = runCatching {
                    androidx.documentfile.provider.DocumentFile.fromSingleUri(this@reviewYoutubeExport, uri)?.name
                }.getOrNull().orEmpty()
                val export = contentResolver.openInputStream(uri)?.use { it.readTakeout() } ?: error(CSV_WRONG)
                export to name.removeSuffix(".csv").removeSuffix(".CSV").take(80).trimEnd { it.isHighSurrogate() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (canFinishAction(progress)) {
                pop()
                message(if (failure.message == CSV_OVERSIZE) CSV_OVERSIZE else CSV_WRONG)
            }
            return@launch
        }
        if (canFinishAction(progress)) {
            pop()
            takeoutPreview(data.first, data.second)
        }
    }
}

internal fun MainActivity.takeoutPreview(data: Takeout, name: String) {
    val channels = data.subscriptions
    val old = if (channels) onlineItems("subscriptions") else emptyList()
    val known = old.mapTo(hashSetOf()) { it.url }
    val candidates = data.entries.filterNot { it.url in known }
    val maximum = (LIST_CAPACITY - old.size).coerceAtLeast(0)
    if (candidates.isEmpty()) return message("Estos canales ya están en SnapSeal.")
    if (maximum == 0) return message(LIST_FULL)
    val selected = candidates.take(maximum).mapTo(linkedSetOf()) { it.url }
    val note = label("", 13, soft, lines = 3)
    val title = field("Nombre de la lista").apply {
        background = shape(surface, 12)
        pad(12)
        setText(name.trim().take(80))
        setSelection(length())
    }
    val toggle = pill("Seleccionar todo", false) {}
    val confirm = pill("Importar") {}
    val list = ListView(this).apply { divider = null }
    var shown = candidates
    lateinit var update: () -> Unit
    val items = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val item = getItem(position)
            val checked = item.url in selected
            return row().apply {
                isActivated = checked
                minimumHeight = dp(64)
                put(checkmark(checked), 22, 22, left = 16)
                put(column().apply {
                    put(label(item.title, 15, ink, true, 2))
                    if (channels) put(label(item.url.substringAfterLast('/'), 12, soft), top = 3)
                }, 0, wrap, 1f, left = 16, top = 6, right = 16, bottom = 6)
                action {
                    if (!selected.remove(item.url)) {
                        if (selected.size >= maximum) return@action message(LIST_FULL)
                        selected.add(item.url)
                    }
                    update()
                }
            }
        }
    }
    list.adapter = items
    val filter = field(if (channels) "Buscar canales" else "Buscar").apply {
        background = shape(surface, 24)
        pad(14)
        doAfterTextChanged { text ->
            val query = siteSearchKey(text.toString())
            shown = if (query.isBlank()) candidates else candidates.filter {
                query in siteSearchKey(it.title) || query in siteSearchKey(it.url.substringAfterLast('/'))
            }
            update()
        }
    }
    fun allShown() = shown.isNotEmpty() && shown.all { it.url in selected }
    update = {
        toggle.text = uiText(if (allShown()) "Ninguno" else "Seleccionar todo")
        toggle.isEnabled = shown.isNotEmpty()
        confirm.text = uiFormat("Importar ({0})", selected.size.toString())
        confirm.isEnabled = selected.isNotEmpty()
        confirm.alpha = if (selected.isEmpty()) .5f else 1f
        note.text = uiFormat("{0} disponibles · {1} omitidos · Máximo {2}",
            candidates.size.toString(), (data.discarded + data.entries.size - candidates.size).toString(),
            maximum.toString())
        items.notifyDataSetChanged()
    }
    toggle.action {
        if (allShown()) shown.forEach { selected.remove(it.url) }
        else for (entry in shown) {
            if (selected.size >= maximum) break
            selected.add(entry.url)
        }
        update()
    }
    confirm.action {
        if (selected.isEmpty()) return@action
        val listTitle = title.text.toString().trim()
        val key = if (channels) "subscriptions" else "list:$listTitle"
        if (!channels && (listTitle.length !in 1..80 || listTitle.any(Char::isISOControl) ||
            listNames().values.any { it.equals(listTitle, true) || uiText(it).equals(listTitle, true) })) {
            title.error = uiText("Escribe un nombre diferente.")
            return@action
        }
        val before = onlineItems(key)
        val requested = candidates.filter { it.url in selected }
        val add = takeoutAdditions(before, requested)
        if (add.size != requested.size) {
            return@action message("La biblioteca cambió. Abre el CSV de nuevo.")
        }
        writeOnline(key, before + add)
        pop()
        message(uiFormat("Se importaron {0} elementos.", add.size.toString()))
        if (channels) subscriptionDirectory() else showOnlineList(key)
    }
    val page = column().apply {
        put(topBar(if (channels) "Suscripciones" else "Importar lista"), full, 56)
        if (!channels) {
            put(title, full, 44, left = 16, right = 16)
            put(uiLabel("El CSV incluye identificadores. Al reproducir o descargar se consultará el vídeo en YouTube.",
                13, soft, lines = 4), left = 16, top = 8, right = 16)
        }
        put(filter, full, 44, left = 16, top = 10, right = 16)
        put(note, left = 16, top = 10, right = 16, bottom = 8)
        put(FrameLayout(this@takeoutPreview).apply {
            val empty = noResults("Sin coincidencias")
            place(list)
            place(empty, full, wrap, Gravity.CENTER)
            list.emptyView = empty
        }, full, 0, 1f)
        put(row().apply {
            put(toggle, 0, 44, 1f, left = 16)
            put(confirm, 0, 44, 1f, left = 8, right = 16)
        }, full, 68)
    }
    update()
    push(page, dispose = { list.adapter = null })
}
