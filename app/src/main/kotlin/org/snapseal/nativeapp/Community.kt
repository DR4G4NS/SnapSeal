package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.content.SharedPreferences
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.json.JSONArray

private val Context.community get() = getSharedPreferences("community", Context.MODE_PRIVATE)
private val defaultLists = linkedMapOf("later" to "Ver más tarde", "likes" to "Me gusta", "watched" to "Historial")

/** Only the automatic history is subject to this filter. Explicit user
 * collections retain their own semantics, including stable direct files. */
internal fun Clip.watchedClip(): Clip? {
    if (itemIndex < 0) return null
    val page = playbackHistoryPage(url) ?: return null
    return Clip(page, browserTitle(title.playbackText(), page), author.playbackText(),
        playbackHistoryPage(cover).orEmpty(), seconds.coerceAtLeast(0), playbackHistoryPage(channelUrl).orEmpty(),
        views.coerceAtLeast(0), published = published.playbackText(), itemIndex = itemIndex)
}

private fun Context.storeOnline(key: String, values: List<Clip>) {
    community.edit { putString(key, JSONArray(values.map { it.encodeClip() }).toString()) }
}

private fun Context.watchedItems(): List<Clip> {
    val store = community
    val raw = try {
        store.getString("watched", null) ?: return emptyList()
    } catch (_: ClassCastException) {
        store.edit { remove("watched") }
        return emptyList()
    }
    val rows = runCatching { JSONArray(raw) }.getOrNull()
    val safe = rows.items().asSequence().mapNotNull { decodeClip(it).watchedClip() }
        .distinctBy { it.identity }.take(200).toList()
    // Compare the actual record, not just the decoded fields. An older
    // writer might have included headers or tokens unknown to decodeClip.
    val clean = JSONArray(safe.map { it.encodeClip() }).toString()
    if (clean != raw && store.getString("watched", null) == raw) store.edit {
        if (safe.isEmpty()) remove("watched") else putString("watched", clean)
    }
    return safe
}

fun Context.onlineItems(key: String): List<Clip> = runCatching {
    if (key == "watched") watchedItems() else
        JSONArray(community.getString(key, "[]")).items().map(::decodeClip).filter { linkIn(it.url) == it.url }
}.getOrDefault(emptyList())

internal fun Context.writeOnline(key: String, values: List<Clip>) {
    storeOnline(key, if (key == "watched") values.mapNotNull { it.watchedClip() }.distinctBy { it.identity }.take(200)
        else values)
}

internal const val LIST_CAPACITY = 1000
internal const val LIST_FULL = "Has alcanzado el límite de 1000 elementos."

/** Adding to a saved list never evicts a different item. Only watch history rolls over. */
fun Context.saveOnlineItem(key: String, clip: Clip, add: Boolean = true): Boolean {
    val candidate = if (key == "watched" && add) {
        if (!prefs.getBoolean("watchHistory", true)) return false
        clip.watchedClip() ?: return false
    } else clip
    if (key == "watched" && !add) forgetPlaybackPosition(clip)
    val rest = onlineItems(key).filterNot { it.identity == candidate.identity }
    if (add && key != "watched" && rest.size >= LIST_CAPACITY) {
        message(LIST_FULL)
        return false
    }
    val result = if (add) listOf(candidate) + rest else rest
    storeOnline(key, if (key == "watched") result.take(200) else result)
    return true
}

fun MainActivity.addHistory(clip: Clip) {
    saveOnlineItem("watched", clip)
}

fun Context.clearWatched() {
    clearPlaybackQueue()
    clearPlaybackPositions()
    community.edit { remove("watched") }
}

internal fun Context.listNames() = defaultLists + community.all.keys.filter { it.startsWith("list:") }
    .sorted().associateWith { it.removePrefix("list:") }

internal fun MainActivity.newOnlineList(existing: String? = null, then: (String) -> Unit) {
    if (existing != null && (!existing.startsWith("list:") || !community.contains(existing))) return
    val title = field("Nombre de la lista").apply {
        pad(16)
        if (existing != null) { setText(existing.removePrefix("list:")); selectAll() }
    }
    sheet(column().apply {
        put(heading(if (existing == null) "Nueva lista" else "Cambiar nombre"), full, 52)
        put(title, full, 50)
    }, pill(if (existing == null) "Crear" else "Guardar") {
        val name = title.text.toString().trim().take(80).trimEnd { it.isHighSurrogate() }
        if (name.isEmpty() || listNames().filterKeys { it != existing }.any { (key, label) ->
                label.equals(name, true) || !key.startsWith("list:") && uiText(label).equals(name, true)
            }) {
            title.error = uiText("Escribe un nombre diferente.")
        } else {
            val id = "list:$name"
            if (existing == null) writeOnline(id, emptyList())
            else if (id != existing) {
                val old = community.getString(existing, null) ?: return@pill
                community.edit { putString(id, old); remove(existing) }
            }
            pop()
            then(id)
        }
    })
    title.showKeyboard()
}

fun MainActivity.saveOnline(clip: Clip) {
    val lists = column()
    lists.put(heading("Guardar en una lista"), full, 52)
    listNames().filterKeys { it != "watched" }.forEach { (key, label) ->
        val saved = onlineItems(key).any { it.identity == clip.identity }
        val shown = if (key.startsWith("list:")) label else uiText(label)
        lists.put(dataOption(if (saved) R.drawable.ic_check else R.drawable.lib_playlist, shown,
            if (saved) uiText("Quitar de la lista") else "") {
            if (!saveOnlineItem(key, clip, !saved)) return@dataOption
            pop()
            message(uiFormat(if (saved) "Se quitó de {0}" else "Se guardó en {0}", shown))
        })
    }
    lists.put(option(R.drawable.lib_plus, "Crear lista") {
        newOnlineList { saveOnlineItem(it, clip); pop(); message(uiFormat("Se guardó en {0}", it.removePrefix("list:"))) }
    })
    sheet(lists)
}

internal fun MainActivity.watchCommunity(screen: View, onBack: () -> Boolean = { false }, update: () -> Unit) {
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        screen.post { if (screen.isAttachedToWindow) update() }
    }
    community.registerOnSharedPreferenceChangeListener(listener)
    push(screen, dispose = { community.unregisterOnSharedPreferenceChangeListener(listener) }, onBack = onBack)
    update()
}

fun MainActivity.youtubeAccount() {
    val screen = column()
    screen.put(topBar("Cuenta de YouTube", buttonIcon(R.drawable.ic_search, "Buscar") { search() }), full, 56)
    val items = column()
    screen.put(scroll(items), full, 0, 1f)
    watchCommunity(screen) {
        items.removeAllViews()
        items.put(row().apply {
            put(FrameLayout(this@youtubeAccount).apply {
                background = shape(surface, 28)
                place(icon(R.drawable.youtube, null), 34, 34)
            }, 56, 56)
            put(column().apply {
                put(uiLabel("Abrir YouTube", 17, ink, true))
                put(uiLabel("La cuenta se gestiona en el sitio oficial de YouTube.", 13, soft, lines = 3), top = 4)
            }, 0, wrap, 1f, left = 16, right = 12)
            put(icon(R.drawable.ic_forward, soft), 16, 16)
            action { browser("https://m.youtube.com/feed/you") }
        }, left = 16, right = 16, top = 16, bottom = 16)
        items.put(option(R.drawable.ic_history, "Historial de YouTube") {
            browser("https://m.youtube.com/feed/history")
        })
        items.put(option(R.drawable.lib_playlist, "Listas de YouTube") {
            browser("https://m.youtube.com/feed/playlists")
        })
        items.put(option(R.drawable.lib_star, "Ver más tarde en YouTube") {
            browser("https://m.youtube.com/playlist?list=WL")
        })
        items.put(option(R.drawable.youtube, "Suscripciones de YouTube") {
            browser("https://m.youtube.com/feed/subscriptions")
        })
        items.put(View(this).apply { setBackgroundColor(line) }, full, 1, top = 6, bottom = 6)
        items.put(switchOption("Modo restringido", "youtubeRestricted", false,
            "Aplica el filtro estricto de YouTube a las nuevas búsquedas y reproducciones nativas. El navegador usa los ajustes de YouTube."))
        items.put(option(R.drawable.tool_youtube, "Cambiar cuenta") {
            browser("https://www.youtube.com/channel_switcher")
        })
        items.put(option(R.drawable.site_external, "Abrir con YouTube") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, "https://www.youtube.com/feed/you".toUri())) }
                .onFailure { message("No hay ninguna aplicación disponible.") }
        })
        items.put(option(R.drawable.ic_close, "Cerrar sesión", "Administrar en YouTube") {
            browserConfirm("Cerrar sesión", uiText("Abre el menú del perfil de YouTube y selecciona Cerrar sesión."),
                "Abrir YouTube") { browser("https://m.youtube.com/feed/you") }
        })
        items.put(option(R.drawable.ic_folder, "Importar desde YouTube", "Suscripciones o listas de Google Takeout") {
            takeoutGuide()
        })
        items.put(heading("Tu biblioteca"), full, 48, top = 10)
        items.put(uiLabel("Estas listas se guardan solo en este dispositivo.", 13, soft, lines = 2),
            left = 16, bottom = 8, right = 16)
        val watched = onlineItems("watched").take(12)
        if (watched.isNotEmpty() && prefs.getBoolean("watchHistory", true)) {
            items.put(recentlyWatched(watched), full, 120, top = 8, bottom = 8)
        }
        val count = onlineItems("subscriptions").size
        items.put(option(R.drawable.lib_star, "Suscripciones",
            if (count == 1) "1 canal en SnapSeal" else "$count canales en SnapSeal") {
            val subscriptions = column()
            val page = column().apply {
                put(topBar("Suscripciones", buttonIcon(R.drawable.ic_search, "Buscar un canal") { search(initialCategory = Category.CHANNEL) }), full, 56)
                put(scroll(subscriptions), full, 0, 1f)
            }
            watchCommunity(page) { populateSubscriptions(subscriptions) }
        })
        items.put(option(R.drawable.lib_playlist, "Cola de reproducción") { playback.openQueue() })
        listNames().forEach { (key, name) ->
            val icon = when (key) {
                "watched" -> R.drawable.ic_history
                "likes" -> R.drawable.lib_heart
                else -> R.drawable.lib_playlist
            }
            val size = onlineItems(key).size
            items.put(dataOption(icon, if (key.startsWith("list:")) name else uiText(name),
                uiText(if (size == 1) "1 elemento" else "$size elementos")) { showOnlineList(key) })
        }
        items.put(option(R.drawable.lib_plus, "Nueva lista") { newOnlineList { showOnlineList(it) } })
    }
}

internal fun MainActivity.showOnlineList(firstKey: String) {
    var key = firstKey
    val raw = listNames()[key] ?: return
    val custom = key.startsWith("list:")
    var title = if (custom) raw else uiText(raw)
    val screen = column()
    val header = column()
    val controls = column()
    val searchBar = row().apply { visibility = View.GONE }
    val search = field("Buscar en la lista")
    val nothing = noResults("Aún no hay vídeos.")
    val noMatch = noResults("Sin coincidencias")
    val list = ListView(this).apply { divider = null }
    var all = emptyList<Clip>()
    var shown = emptyList<Clip>()
    var order = 0

    fun reorder(item: Clip, destination: Int) {
        val current = onlineItems(key).toMutableList()
        val from = current.indexOfFirst { it.identity == item.identity }
        if (from < 0 || destination !in current.indices) return
        current.add(destination, current.removeAt(from))
        writeOnline(key, current)
    }

    fun options(clip: Clip) {
        val at = all.indexOfFirst { it.identity == clip.identity }
        sheet(column().apply {
            put(label(clip.title, 16, ink, true, 2).apply { pad(16, 12) })
            put(dataOption(R.drawable.ic_trash, uiFormat("Quitar de {0}", title)) {
                saveOnlineItem(key, clip, false)
                pop()
            })
            if (key != "watched" && order == 0 && search.text.isBlank()) {
                if (at > 0) put(option(R.drawable.site_up, "Mover al principio") {
                    reorder(clip, 0); pop()
                })
                if (at > 1) put(option(R.drawable.site_up, "Subir una posición") {
                    reorder(clip, at - 1); pop()
                })
                if (at in 0 until all.lastIndex) put(option(R.drawable.site_down, "Bajar una posición") {
                    reorder(clip, at + 1); pop()
                })
                if (at in 0 until all.lastIndex - 1) put(option(R.drawable.site_down, "Mover al final") {
                    reorder(clip, all.lastIndex); pop()
                })
            }
            put(option(R.drawable.ic_more, "Más opciones") { pop(); onlineMenu(clip, shown) })
        })
    }

    val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val clip = getItem(position)
            return onlineRow(clip, batch = { shown }, menu = { options(clip) }, open = {
                val index = shown.indexOfFirst { it.identity == clip.identity }
                if (index >= 0) playback.openList(shown, index)
            })
        }
    }

    fun refresh() {
        val term = search.text.toString().trim()
        val matching = if (term.isBlank()) all else all.filter {
            it.title.contains(term, true) || it.author.contains(term, true)
        }
        shown = when (order) {
            1 -> matching.sortedBy { it.title.lowercase() }
            2 -> matching.sortedBy { it.author.lowercase() }
            3 -> matching.sortedByDescending { it.seconds }
            else -> matching
        }
        nothing.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        noMatch.visibility = if (all.isNotEmpty() && shown.isEmpty()) View.VISIBLE else View.GONE
        controls.removeAllViews()
        if (shown.isNotEmpty()) controls.put(collectionButtons(shown), full, 46, top = 8, bottom = 8)
        adapter.notifyDataSetChanged()
    }

    fun closeSearch() {
        search.setText("")
        searchBar.visibility = View.GONE
        header.visibility = View.VISIBLE
        hideKeyboard()
    }

    fun deleteList() {
        val prompt = uiFormat(if (custom) "¿Eliminar «{0}»?" else "¿Vaciar «{0}»?", title)
        sheet(column().apply {
            put(dataHeading(prompt).apply { maxLines = 3 }, full, wrap, top = 16, bottom = 14)
            put(uiLabel("Los archivos descargados se conservarán.", 14, soft, lines = 2), left = 16, right = 16)
        }, pill("Confirmar") {
            if (key == "watched") clearWatched() else community.edit { remove(key) }
            pop()
            if (custom) pop()
        })
    }

    fun buildHeader() {
        header.removeAllViews()
        header.put(dataBar(title, buttonIcon(R.drawable.ic_search, "Buscar en la lista") {
            header.visibility = View.GONE
            searchBar.visibility = View.VISIBLE
            search.showKeyboard()
        }, buttonIcon(R.drawable.ic_more, "Opciones de la lista") {
            sheet(column().apply {
                if (custom) put(option(R.drawable.ic_edit, "Cambiar nombre") {
                    pop()
                    newOnlineList(key) {
                        key = it
                        title = it.removePrefix("list:")
                        buildHeader()
                    }
                })
                put(option(R.drawable.lib_sort, "Ordenar por") {
                    pop()
                    choices("Ordenar por", listOf("Orden original", "Título", "Autor", "Duración"), order) {
                        order = it
                        refresh()
                        list.setSelection(0)
                    }
                })
                if (shown.isNotEmpty()) put(option(R.drawable.lib_select, "Seleccionar varios") {
                    pop(); batchLinks(shown)
                })
                put(dataOption(R.drawable.ic_trash, uiFormat("Borrar {0}", title)) {
                    pop(); deleteList()
                })
            })
        }), full, 56)
    }
    buildHeader()
    searchBar.put(buttonIcon(R.drawable.ic_back, "Volver", run = ::closeSearch), 48, 48)
    searchBar.put(search, 0, 46, 1f)
    searchBar.put(buttonIcon(R.drawable.ic_close, "Borrar texto") { search.setText("") }, 44, 44)
    search.doAfterTextChanged { refresh(); list.setSelection(0) }
    list.adapter = adapter
    screen.put(header)
    screen.put(searchBar, full, 56)
    screen.put(controls)
    screen.put(nothing)
    screen.put(noMatch)
    screen.put(list, full, 0, 1f)
    watchCommunity(screen, onBack = {
        if (searchBar.isVisible) { closeSearch(); true } else false
    }) {
        all = onlineItems(key)
        refresh()
    }
}

fun Context.subscribed(channel: Clip) = onlineItems("subscriptions").any { it.url == channel.url }

fun MainActivity.subscription(channel: Clip, active: Boolean, updated: () -> Unit = {}) {
    fun applyChoice() {
        if (!saveOnlineItem("subscriptions", channel, active)) return
        message(if (active) "Suscripción guardada en SnapSeal" else "Se canceló la suscripción")
        updated()
    }
    if (active) return applyChoice()
    centeredCard(column().apply {
        put(label(uiFormat("¿Cancelar la suscripción a {0}?", channel.title), 17, ink, true, 4),
            left = 20, top = 20, right = 20)
        put(row().apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            put(uiLabel("Cancelar", 14, ink, true).apply { pad(12); action { pop() } }, wrap, 44)
            put(pill("Darse de baja") { pop(); applyChoice() }, wrap, 40, left = 8)
        }, top = 16, right = 16, bottom = 16)
    })
}

fun MainActivity.populateSubscriptions(items: LinearLayout) {
    items.removeAllViews()
    val channels = onlineItems("subscriptions")
    if (channels.isNotEmpty()) items.put(subscriptionStrip(channels), full, 64, top = 8)
    items.put(option(R.drawable.ic_search, "Buscar canales") { search(initialCategory = Category.CHANNEL) })
    if (channels.isEmpty()) {
        items.put(noResults("Abre un canal y pulsa Suscribirme para ver sus vídeos aquí."))
    } else {
        items.put(option(R.drawable.ic_video, "Novedades", "Vídeos recientes de tus canales") { subscriptionFeed(channels) })
        channels.take(8).forEach { channel -> items.put(subscriptionRow(channel), full, 72) }
        if (channels.size > 8) items.put(option(R.drawable.lib_playlist, "Todos los canales") { subscriptionDirectory() })
    }
    items.put(option(R.drawable.youtube, "Suscripciones de YouTube", "Abrir en el navegador") {
        browser("https://m.youtube.com/feed/subscriptions")
    })
}

private fun MainActivity.subscriptionFeed(channels: List<Clip>) {
    val items = column()
    val page = column().apply {
        put(topBar("Novedades"), full, 56)
        put(scroll(items), full, 0, 1f)
    }
    var job: Job? = null
    fun load(offset: Int) {
        job = lifecycleScope.launch {
            for (clip in channels.drop(offset).take(5)) {
                val target = clip.url.substringBefore('?').trimEnd('/') + "/videos"
                items.put(label(clip.title, 17, ink, true).apply {
                    pad(16)
                    action { showChannel(clip) }
                }, full, 50)
                val busy = loading(64)
                items.put(busy)
                try {
                    val videos = app.engine.collection(target, 1, 4).clips
                    items.removeView(busy)
                    if (videos.isEmpty()) error("No hay vídeos recientes.")
                    videos.forEach { items.put(onlineRow(it, batch = { videos })) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    items.removeView(busy)
                    items.put(option(R.drawable.ic_world, "Abrir canal", e.userMessage()) { browser(clip.url) })
                }
            }
            if (channels.size > offset + 5) {
                val next = pill("Más canales", false) {}
                next.action { items.removeView(next); load(offset + 5) }
                items.put(next, full, 44, left = 16, right = 16, bottom = 16)
            }
        }
    }
    push(page, dispose = { job?.cancel() })
    load(0)
}
