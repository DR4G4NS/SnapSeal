package org.snapseal.nativeapp

import android.app.DownloadManager
import android.content.Intent
import android.view.View
import android.widget.LinearLayout

private fun Library.linksPage(
    title: String, add: () -> Unit, binding: LinearLayout.() -> Unit
): Unit = with(activity) {
    val content = column()
    val body = column().apply {
        put(libraryBar(uiText(title)) {
            put(buttonIcon(R.drawable.lib_plus, "Añadir", run = add), 46, 46)
        }, full, 56)
        put(scroll(content), full, 0, 1f)
    }
    observe(body) {
        content.removeAllViews()
        content.binding()
    }
}

internal fun Library.showFolders(): Unit = with(activity) {
    linksPage("Carpetas", ::chooseTree) {
        put(option(R.drawable.ic_download, "Descargas de SnapSeal",
            "${storage.downloaded().size} archivos") {
            LibraryPage(this@showFolders, { uiText("Descargas de SnapSeal") }, storage::downloaded).show()
        })
        put(option(R.drawable.ic_folder, "Abrir Descargas en Android") {
            runCatching { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
                .onFailure { message("No hay un gestor de descargas en este dispositivo.") }
        })
        put(View(activity).apply { setBackgroundColor(surface) }, full, 8, top = 8)
        put(uiLabel("Carpetas vinculadas", 16, ink, true), left = 16, top = 20, bottom = 8)
        for (folder in storage.folders) {
            put(row().apply {
                put(icon(R.drawable.ic_folder, yellow), 32, 32, left = 16)
                put(label(folder.title, 15, ink, true, 2), 0, wrap, 1f, left = 16)
                put(buttonIcon(R.drawable.ic_more, uiFormat("Opciones de {0}", folder.title)) {
                    libraryConfirm(uiFormat("¿Desvincular «{0}»?", folder.title),
                        "Se quitarán sus accesos en SnapSeal y en las listas. Los originales se conservarán.",
                        "Desvincular") {
                        val before = storage.linked.map { it.uri }.toSet()
                        storage.remove(folder)
                        playback.stopIfPlaying(before - storage.linked.map { it.uri }.toSet())
                        refresh()
                    }
                }, 48, 48, right = 4)
                action { browse(folder) }
            }, full, 64)
        }
        put(option(R.drawable.lib_plus, "Vincular carpeta",
            "Elige en Android las carpetas que quieras explorar.") { chooseTree() })
        put(option(R.drawable.lib_plus, "Añadir archivos locales",
            "Elige vídeos, canciones o imágenes.") { chooseFiles() })
        gap(16)
    }
}

internal fun Library.showPlaylists(): Unit = with(activity) {
    val create = {
        namePlaylist(playlists, null) {
            refresh()
            openPlaylist(it)
        }
    }
    linksPage("Listas de reproducción", create) {
        put(option(R.drawable.lib_plus, "Nueva lista", run = create))
        put(option(R.drawable.ic_folder, "Importar lista M3U o M3U8") { exchanges.openImport() })
        put(option(R.drawable.lib_playlist, "Cola de reproducción") { playback.openQueue() })
        put(View(activity).apply { setBackgroundColor(surface) }, full, 8, top = 8, bottom = 8)
        val all = storage.all().associateBy { it.uri }
        for (shelf in playlists.shelves()) {
            val entries = shelf.uris.mapNotNull(all::get)
            put(row().apply {
                val first = entries.firstOrNull()
                if (first != null) put(libraryCover(first, 60), 60, 60, left = 16)
                else put(icon(shelf.icon, soft).apply {
                    background = shape(surface, 8)
                    pad(16, 16)
                }, 60, 60, left = 16)
                put(column().apply {
                    put(label(shelf.displayName(activity), 15, ink, true, 2))
                    put(uiLabel(if (entries.size == 1) "1 archivo" else "${entries.size} archivos", 12, soft),
                        top = 4)
                }, 0, wrap, 1f, left = 14)
                put(buttonIcon(R.drawable.ic_more, uiFormat("Opciones de {0}", shelf.displayName(activity))) {
                    playlistActions(shelf)
                }, 46, 46, right = 6)
                action { openPlaylist(shelf.id) }
                setOnLongClickListener { playlistActions(shelf); true }
            }, full, 80)
        }
        gap(12)
    }
}

internal fun Library.openPlaylist(id: String) {
    val store = activity.playlists
    if (store.get(id) == null) return
    LibraryPage(this, { store.get(id)?.displayName(activity) ?: activity.uiText("Lista de reproducción") }, {
        val current = storage.all().associateBy { it.uri }
        store.get(id)?.uris.orEmpty().mapNotNull(current::get)
    }, shelf = id).show()
}

internal fun Library.pickForPlaylist(id: String) {
    val store = activity.playlists
    val shelf = store.get(id) ?: return
    val known = shelf.uris.toHashSet()
    val candidates = storage.all().filterNot { it.image || it.uri in known }
    if (candidates.isEmpty()) {
        activity.message("No quedan archivos por añadir. Puedes vincular otros.")
        chooseFiles()
        return
    }
    pickFiles(candidates, "Añadir a la lista") { selected ->
        store.add(id, selected.map { it.uri })
        refresh()
    }
}

internal fun Library.removeFromPlaylist(id: String, items: List<Transfer>) {
    val store = activity.playlists
    val shelf = store.get(id) ?: return
    store.assign(id, shelf.uris - items.map { it.uri }.toSet())
    refresh()
    activity.message("Se quitó de la lista")
}

internal fun Library.moveInPlaylist(shelf: Shelf, item: Transfer, delta: Int) {
    val current = activity.playlists.get(shelf.id) ?: return
    if (current.uris != shelf.uris || current.id == HISTORY) return
    val uris = current.uris.toMutableList()
    val index = uris.indexOf(item.uri)
    val target = index + delta
    if (index !in uris.indices || target !in uris.indices) return
    uris.add(target, uris.removeAt(index))
    activity.playlists.assign(shelf.id, uris)
    refresh()
}

internal fun Library.playlistActions(shelf: Shelf, closeOnDelete: Boolean = false): Unit = with(activity) {
    val store = playlists
    sheet(column().apply {
        put(dataHeading(shelf.displayName(activity)), full, 48)
        val known = storage.all().associateBy { it.uri }
        val playable = shelf.uris.mapNotNull(known::get)
        if (playable.isNotEmpty()) {
            put(option(R.drawable.ic_play, "Reproducir todo") {
                pop()
                play(playable.first(), playable)
            })
            put(option(R.drawable.lib_shuffle, "Aleatorio") {
                pop()
                play(playable.first(), playable, true)
            })
            put(option(R.drawable.lib_sharenext, "Reproducir a continuación") {
                pop()
                playback.enqueue(playable, next = true)
            })
            put(option(R.drawable.lib_playlist, "Añadir a una lista") {
                pop()
                addToPlaylist(playable)
            })
            put(option(R.drawable.lib_sharenext, "Añadir a la cola") {
                pop()
                playback.enqueue(playable)
            })
            put(option(R.drawable.ic_share, "Compartir archivos") { pop(); shareLocal(playable) })
            put(option(R.drawable.ic_download, "Exportar lista M3U") { pop(); exchanges.export(shelf, playable) })
        }
        if (shelf.id == HISTORY) {
            val enabled = store.recording
            put(option(R.drawable.ic_history, if (enabled) "Desactivar y borrar historial" else "Activar historial") {
                pop()
                if (enabled) {
                    libraryConfirm("¿Desactivar el historial?",
                        "Se borrarán las reproducciones recientes de este dispositivo.", "Desactivar") {
                        store.recording = false
                        refresh()
                    }
                } else {
                    store.recording = true
                    refresh()
                    message("Historial activado")
                }
            })
        } else put(option(R.drawable.lib_plus, "Añadir archivos") { pop(); pickForPlaylist(shelf.id) })
        if (!shelf.builtIn) {
            put(option(R.drawable.ic_edit, "Cambiar nombre") {
                pop()
                namePlaylist(store, shelf) { refresh() }
            })
        }
        if (shelf.uris.isNotEmpty()) {
            put(option(R.drawable.ic_close, "Vaciar lista") {
                pop()
                libraryConfirm(uiFormat("¿Vaciar «{0}»?", shelf.displayName(activity)), "Se conservarán los archivos.", "Vaciar") {
                    store.assign(shelf.id, emptyList())
                    refresh()
                }
            })
        }
        if (!shelf.builtIn) {
            put(option(R.drawable.ic_trash, "Eliminar lista") {
                pop()
                libraryConfirm(uiFormat("¿Eliminar «{0}»?", shelf.displayName(activity)), "Se conservarán los archivos.", "Eliminar") {
                    store.delete(shelf.id)
                    if (closeOnDelete) pop()
                    refresh()
                }
            })
        }
        gap(12)
    })
}
