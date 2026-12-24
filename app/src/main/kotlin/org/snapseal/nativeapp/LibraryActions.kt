package org.snapseal.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.InputFilter
import android.view.View
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun MainActivity.shareLocal(items: List<Transfer>, targetPackage: String? = null) {
    val files = items.filter { it.uri.startsWith("content://") && !it.privateDownload }
    if (files.isEmpty()) return message("No se pueden compartir estos archivos.")
    runCatching {
        val uris = ArrayList(files.map { it.uri.toUri() })
        val types = files.map { it.mime }.distinct()
        val groups = types.map { it.substringBefore('/') }.distinct()
        val send = Intent(if (uris.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
            type = when {
                types.size == 1 -> types.first()
                groups.size == 1 -> "${groups.first()}/*"
                else -> "*/*"
            }
            if (uris.size > 1) putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            else putExtra(Intent.EXTRA_STREAM, uris.first())
            clipData = ClipData.newRawUri("SnapSeal", uris.first()).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (targetPackage == null) startActivity(Intent.createChooser(send, uiText("Compartir")))
        else startActivity(send.setPackage(targetPackage))
    }.onFailure { message("No se pudieron compartir los archivos.") }
}

internal fun Library.fileActions(
    item: Transfer, items: List<Transfer>, shelfId: String?
): Unit = with(activity) {
    val owned = storage.owned(item)
    val linked = storage.linked(item)
    val shelf = shelfId?.let { playlists.get(it) }
    val url = storage.origin(item)
    sheet(column().apply {
        put(row().apply {
            put(libraryCover(item, 80), 80, 80, left = 16)
            put(column().apply {
                put(label(item.title, 14, ink, true, 2))
                val origin = url?.toUri()?.host.orEmpty()
                val sub = listOf(origin, item.extension.uppercase(), bytesText(item.size))
                    .filter { it.isNotBlank() }.joinToString("  ·  ")
                put(label(sub, 12, soft).apply {
                    if (url != null) {
                        contentDescription = uiText("Ir al sitio web")
                        action { pop(); storage.origin(item)?.let { browser(it) } }
                    }
                }, top = 8)
            }, 0, wrap, 1f, left = 16, right = 8)
            if (owned || item.canEditTags && app.engine.canConvert) put(buttonIcon(R.drawable.ic_edit,
                if (item.canEditTags && app.engine.canConvert) "Editar info" else "Cambiar nombre") {
                pop()
                if (item.canEditTags && app.engine.canConvert) tags.show(item) else rename(item)
            }, 46, 46, right = 6)
        }, full, 80, top = 6, bottom = 12)
        put(View(activity).apply { setBackgroundColor(line) }, full, 1, bottom = 4)
        fun optionRow(icon: Int, name: String, run: () -> Unit) {
            put(row().apply {
                put(icon(icon), 24, 24, left = 16)
                put(uiLabel(name, 14, ink, lines = 2), 0, full, 1f, left = 16, right = 16)
                action { pop(); run() }
            }, full, 48)
        }
        optionRow(if (item.image) R.drawable.lib_photo else R.drawable.ic_play,
            if (item.image) "Ver imagen" else "Reproducir") { play(item, items) }
        if (!item.image) {
            if (!item.format.audio) optionRow(R.drawable.ic_music, "Reproducir como audio") {
                makeAvailable(listOf(item))
                playback.local(item.copy(format = item.format.copy(audio = true)))
            }
            optionRow(R.drawable.lib_sharenext, "Reproducir a continuación") {
                makeAvailable(listOf(item))
                playback.enqueue(listOf(item), next = true)
            }
            optionRow(R.drawable.lib_plus, "Añadir a la cola") {
                makeAvailable(listOf(item))
                playback.enqueue(listOf(item))
            }
            optionRow(R.drawable.lib_playlist, "Añadir a una lista") {
                makeAvailable(listOf(item))
                addToPlaylist(listOf(item))
            }
            val favorite = isFavorite(item)
            optionRow(R.drawable.lib_heart, if (favorite) "Quitar de Favoritos" else "Añadir a Favoritos") {
                makeAvailable(listOf(item))
                val now = toggleFavorite(item)
                refresh()
                message(if (now) "Añadido a Favoritos" else "Se quitó de Favoritos")
            }
        }
        if (shelf != null) {
            if (shelf.id != HISTORY) {
                val position = shelf.uris.indexOf(item.uri)
                if (position > 0) optionRow(R.drawable.lib_sort, "Subir en la lista") {
                    moveInPlaylist(shelf, item, -1)
                }
                if (position > 1) optionRow(R.drawable.lib_top, "Mover al principio") {
                    moveInPlaylist(shelf, item, -position)
                }
                if (position >= 0 && position < shelf.uris.lastIndex - 1)
                    optionRow(R.drawable.lib_sort, "Mover al final") {
                        moveInPlaylist(shelf, item, shelf.uris.lastIndex - position)
                    }
                if (position >= 0 && position < shelf.uris.lastIndex)
                    optionRow(R.drawable.lib_sort, "Bajar en la lista") { moveInPlaylist(shelf, item, 1) }
            }
            optionRow(R.drawable.lib_locate, "Mostrar en Mis archivos") {
                activity.select(1)
                revealFile(item)
            }
            optionRow(R.drawable.ic_close, "Quitar de la lista") { removeFromPlaylist(shelf.id, listOf(item)) }
        }
        if (!owned && !linked) optionRow(R.drawable.ic_folder, "Vincular a Mis archivos") {
            makeAvailable(listOf(item))
            message("Archivo vinculado")
        }
        optionRow(R.drawable.ic_share, "Compartir archivo") { shareLocal(listOf(item)) }
        optionRow(R.drawable.ic_copy, "Copiar a una carpeta") { copies.choose(listOf(item)) }
        if (owned) optionRow(R.drawable.ic_folder, "Mover a otra carpeta") {
            copies.choose(listOf(item), move = true)
        }
        optionRow(R.drawable.ic_folder, "Abrir con otra aplicación") {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri.toUri(), item.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(intent, uiText("Abrir con")))
            }.onFailure { message("No se pudo abrir el archivo.") }
        }
        if (url != null) {
            optionRow(R.drawable.ic_world, "Ir al sitio web") { storage.origin(item)?.let { browser(it) } }
            optionRow(R.drawable.ic_download, "Descargar de nuevo") {
                storage.origin(item)?.let { choose(it, item.format.audio, itemIndex = item.format.playlistIndex) }
            }
        }
        if (item.canEditTags && app.engine.canConvert) {
            optionRow(R.drawable.ic_edit, "Editar info") { tags.show(item) }
            if (owned) optionRow(R.drawable.ic_edit, "Cambiar nombre") { rename(item) }
        }
        if (!item.image) optionRow(R.drawable.ic_music,
            if (item.format.audio) "Cortar o convertir audio" else "Convertir a MP3") { mediaTools(item) }
        optionRow(R.drawable.lib_lock, if (owned) "Mover a la Bóveda" else "Copiar a la Bóveda") {
            VaultScreen(this@fileActions).show(listOf(item))
        }
        optionRow(R.drawable.ic_folder, "Ubicación del archivo") { showDetails(item, locationOnly = true) }
        optionRow(R.drawable.ic_info, "Detalles") { showDetails(item) }
        optionRow(R.drawable.lib_select, "Seleccionar varios") { selectFiles(items, item, shelfId) }
        if (owned) optionRow(R.drawable.ic_close, "Quitar solo de Mis archivos") {
            libraryConfirm("¿Quitar de Mis archivos?", "Se quitarán la entrada y sus referencias en las listas. " +
                "Si el archivo existe, se conservará en su carpeta.", "Quitar") {
                if (storage.owned(item)) {
                    playback.stopIfPlaying(setOf(item.uri))
                    playlists.forget(setOf(item.uri))
                    app.queue.remove(item.id)
                    forgetMetadata(item.uri)
                    refresh()
                }
            }
        }
        if (owned || linked) optionRow(R.drawable.ic_trash,
            if (owned) "Mover a la Papelera" else "Desvincular") { confirmTrash(listOf(item)) }
        gap(12)
    })
}

private fun Library.rename(item: Transfer): Unit = with(activity) {
    val name = field("Nombre de archivo").apply {
        filters = arrayOf(InputFilter.LengthFilter(70))
        setText(item.title)
        selectAll()
    }
    sheet(column().apply {
        put(heading("Cambiar nombre"), full, 48)
        put(row().apply {
            put(name, 0, full, 1f)
            put(label(".${item.extension}", 15, soft), wrap, full)
        }, full, 48, left = 16, right = 16)
    }, pill("Guardar") {
        val value = name.text.toString().trim()
        if (value.isBlank() || value != fileTitle(value)) {
            name.error = uiText("Elige un nombre sin caracteres especiales.")
            return@pill
        }
        pop()
        if (value == item.title || !storage.owned(item)) return@pill
        playback.stopIfPlaying(setOf(item.uri))
        lifecycleScope.launch {
            try {
                withContext(NonCancellable) {
                    val uri = item.uri.toUri()
                    val target = "$value.${item.extension}"
                    val next = withContext(Dispatchers.IO) {
                        if (item.destination.isNotBlank()) renameTreeDownload(item, value)
                        else {
                            val parts = uri.pathSegments
                            check(uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY &&
                                parts.size == 3 && parts[1] == "downloads" && parts.last().toLongOrNull() != null)
                            val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, target) }
                            check(contentResolver.update(uri, values, null, null) == 1)
                            uri
                        }
                    }
                    if (!storage.owned(item)) return@withContext
                    forgetMetadata(item.uri)
                    playlists.replace(item.uri, next.toString())
                    app.queue.change(item.id) { it.copy(title = value, uri = next.toString()) }
                    refresh()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: LibraryNameConflict) {
                message("Escribe un nombre que no esté en uso.")
            } catch (_: Exception) {
                message("Android no permitió cambiar el nombre.")
            }
        }
    })
    name.showKeyboard()
}

private fun Library.showDetails(item: Transfer, locationOnly: Boolean = false): Unit = with(activity) {
    val payload = column()
    val task = lifecycleScope.launch {
        val meta = if (locationOnly) LocalMetadata() else localMetadata(item)
        val uri = item.uri.toUri()
        val location = withContext(Dispatchers.IO) {
            runCatching {
                if (DocumentsContract.isDocumentUri(activity, uri)) DocumentsContract.getDocumentId(uri)
                else contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0).orEmpty() + it.getString(1) else null
                }
            }.getOrNull()
        }
        fun value(name: String, value: String) {
            if (value.isBlank()) return
            payload.put(uiLabel(name, 12, soft), top = 12)
            payload.put(label(value, 15, ink, lines = 5).apply { setTextIsSelectable(true) }, top = 3)
        }
        if (locationOnly) {
            val path = location?.takeIf { it.isNotBlank() } ?: item.uri
            payload.put(label(path, 15, ink, lines = 8).apply { setTextIsSelectable(true) }, top = 12)
            payload.put(option(R.drawable.ic_copy, "Copiar ubicación") {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(uiText("Ubicación"), path))
                pop()
                message("Ubicación copiada")
            }, top = 8)
            return@launch
        }
        value("Archivo", item.localName)
        value("Artista", meta.artist)
        value("Álbum", meta.album)
        value("Duración", durationText((meta.durationMs / 1000).toInt()))
        value("Tipo", item.mime)
        value("Tamaño", bytesText(item.size))
        value("Resolución", meta.dimensions)
        if (!item.image && !item.format.audio) value("Subtítulos", item.format.subtitle)
        if (meta.bitrate > 0) value("Tasa de bits", "${meta.bitrate} kb/s")
        value("Ubicación", location ?: uri.lastPathSegment.orEmpty())
        value("Enlace de origen", storage.origin(item).orEmpty())
        payload.gap(12)
    }
    sheet(column().apply {
        put(heading(if (locationOnly) "Ubicación del archivo" else "Detalles"), full, 48)
        put(payload, left = 16, right = 16)
    }, pill("Aceptar") { pop() }, { task.cancel() })
}
