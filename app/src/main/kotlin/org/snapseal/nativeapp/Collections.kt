package org.snapseal.nativeapp

import android.graphics.Typeface
import androidx.core.net.toUri
import android.view.*
import android.widget.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

fun MainActivity.collectionButtons(clips: List<Clip>, download: () -> Unit = { batchLinks(clips) }) = row().apply {
    put(pill("Reproducir") { playback.openList(clips.toList()) }, 0, full, 1f, left = 16)
    put(pill("Descargar", false, download), 0, full, 1f, left = 10)
    put(buttonIcon(R.drawable.ic_more, "Opciones de reproducción") {
        sheet(column().apply {
            put(option(R.drawable.lib_shuffle, "Reproducción aleatoria") { pop(); playback.openList(clips.shuffled()) })
            put(option(R.drawable.ic_music, "Escuchar todo") { pop(); playback.openList(clips.toList(), music = true) })
            put(option(R.drawable.lib_playlist, "Añadir a la cola") { pop(); playback.enqueueOnline(clips.toList()) })
            put(option(R.drawable.lib_plus, "Añadir a Ver más tarde") {
                val old = onlineItems("later")
                val known = old.mapTo(hashSetOf()) { it.identity }
                val additions = clips.filter { known.add(it.identity) }
                val accepted = additions.take((LIST_CAPACITY - old.size).coerceAtLeast(0))
                if (accepted.isNotEmpty()) writeOnline("later", accepted + old)
                pop()
                message(when {
                    accepted.size == additions.size -> uiFormat("Se añadieron {0} vídeos", accepted.size.toString())
                    accepted.isEmpty() -> LIST_FULL
                    else -> uiFormat("Se añadieron {0} de {1} vídeos. La lista está llena.",
                        accepted.size.toString(), additions.size.toString())
                })
            })
        })
    }, 44, 44, right = 4)
}

fun MainActivity.showChannel(clip: Clip) {
    val info = clip.channel() ?: return message("No se encontró el canal.")
    if (!isChannelUrl(info.url)) return browser(info.url)
    val uri = info.url.toUri()
    val root = uri.pathSegments.take(if (uri.pathSegments.firstOrNull()?.startsWith("@") == true) 1 else 2)
    val url = uri.buildUpon().path(null).clearQuery().fragment(null).apply {
        root.forEach { appendPath(it) }
    }.build().toString()
    showCollection(info.copy(url = url, playlist = true))
}

fun MainActivity.showCollection(clip: Clip) {
    val channel = isChannelUrl(clip.url)
    val screen = column()
    val header = column()
    val list = column()
    val content = column().apply { put(header); put(list) }
    val scroller = scroll(content)
    val tabs = listOf("Vídeos", "Shorts", "Listas", "En directo", "Información")
    val paths = listOf("videos", "shorts", "playlists", "streams", "about")
    var job: Job? = null
    var tab = 0
    var meta = clip
    var description = clip.description
    val loaded = mutableListOf<Clip>()
    var nextShort: Int? = null
    var nextPage: Int? = null
    val rootUrl = if (channel) clip.url.substringBefore('?').trimEnd('/').replace(
        Regex("/(?:videos|playlists|shorts|streams|about|featured|community)$"), "") else clip.url
    fun tabUrl() = if (channel) "$rootUrl/${paths[tab]}" else rootUrl
    screen.put(topBar(if (channel) "Canal" else "Lista de reproducción",
        buttonIcon(R.drawable.ic_world, "Ver en el navegador") { browser(tabUrl()) },
        buttonIcon(R.drawable.ic_share, "Compartir") { onlineMenu(meta, emptyList()) }), full, 56)
    screen.put(scroller, full, 0, 1f)
    lateinit var load: (Int) -> Unit
    fun renderHeader() {
        header.removeAllViews()
        header.put(row().apply {
            val cover = meta.cover.ifEmpty { loaded.firstOrNull()?.cover.orEmpty() }
            if (cover.isNotEmpty()) put(art(meta.copy(cover = cover), if (channel) 40 else 8),
                if (channel) 68 else 104, 68, right = 12)
            put(column().apply {
                put(label(meta.title, 17, ink, true, 3))
                if (channel) {
                    val sub = subscribed(meta)
                    put(pill(if (sub) "Suscrito" else "Suscribirme", !sub) {
                        subscription(meta, !sub) { renderHeader() }
                    }, wrap, 36, top = 8)
                } else {
                    if (meta.author.isNotBlank()) put(label(meta.author, 13, soft), top = 4)
                    if (loaded.isNotEmpty()) put(uiLabel("${loaded.size} elementos", 13, soft), top = 4)
                }
            }, 0, wrap, 1f)
        }, left = 16, top = 12, right = 16, bottom = 16)
        if (channel) header.put(choiceStrip(tabs, tab) {
            tab = it
            load(1)
        }, full, 48)
        if (description.isNotBlank() && (!channel || tab == 4)) {
            header.put(label(description, 14, soft, lines = if (channel) 100 else 3).apply {
                action { maxLines = if (maxLines == 3) 100 else 3 }
            }, left = 16, top = 8, right = 16, bottom = 16)
        }
        val playable = loaded.filterNot { it.playlist || isCollectionUrl(it.url) }
        if (playable.isNotEmpty()) header.put(collectionButtons(playable) {
            collectForBatch(tabUrl(), playable, if (channel) null else nextPage)
        }, full, 44, top = 8, bottom = 12)
    }

    load = fun(start: Int) {
        job?.cancel()
        if (start == 1) {
            loaded.clear()
            nextShort = null
            nextPage = null
            scroller.scrollTo(0, 0)
            list.removeAllViews()
            renderHeader()
        }
        if (channel && tab == 4) {
            list.put(option(R.drawable.ic_world, "Más información en YouTube") { browser(tabUrl()) })
            return
        }
        val busy = loading()
        list.put(busy)
        val size = 50
        job = lifecycleScope.launch {
            try {
                val page = app.engine.collection(tabUrl(), start, size)
                list.removeView(busy)
                val known = loaded.mapTo(hashSetOf()) { it.identity }
                val new = page.clips.filter { known.add(it.identity) }
                if (start == 1) {
                    meta = meta.copy(
                        title = if (channel) page.author.ifBlank { page.title.substringBeforeLast(" - ") } else page.title,
                        author = page.author, cover = meta.cover.ifBlank { page.cover }, url = rootUrl)
                    if (page.description.isNotEmpty()) description = page.description
                }
                if (new.isEmpty() && loaded.isEmpty()) error("Esta sección no tiene contenido público.")
                loaded.addAll(new)
                nextPage = page.nextIndex(start, size)?.takeIf { new.isNotEmpty() }
                val hasMore = nextPage != null
                nextShort = if (channel && tab == 1) nextPage else null
                renderHeader()
                new.forEach { item ->
                    list.put(onlineRow(item, batch = { loaded.toList() }, open = {
                        if (item.playlist || isCollectionUrl(item.url)) openOnline(item)
                        else {
                            val songs = loaded.filterNot { it.playlist || isCollectionUrl(it.url) }
                            val at = songs.indexOf(item).coerceAtLeast(0)
                            if (channel && tab == 1) playback.openShorts(songs, at,
                                nextShort?.let { ShortsContinuation(channel = tabUrl(), from = it) })
                            else playback.openList(songs, at)
                        }
                    }))
                }
                if (hasMore) {
                    val more = pill("Cargar más", false) {}
                    more.action { list.removeView(more); load(start + size) }
                    list.put(more, full, 44, left = 16, right = 16, top = 12, bottom = 20)
                } else list.gap(18)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                list.removeView(busy)
                val error = column()
                error.put(noResults(e.userMessage()) { list.removeView(error); load(start) })
                error.put(option(R.drawable.ic_world, "Abrir en el navegador") { browser(tabUrl()) })
                list.put(error)
            }
        }
    }
    push(screen, dispose = { job?.cancel() })
    load(1)
}
