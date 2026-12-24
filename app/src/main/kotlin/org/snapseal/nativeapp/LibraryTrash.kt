package org.snapseal.nativeapp

import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Library.bin get() = RecycleBin(File(activity.noBackupFilesDir, "recycle"))

internal class OriginalKept : Exception()

/** Only published SnapSeal downloads may be removed. Check that the source still
 * matches the verified copy, even when an outside editor kept its original size.
 */
internal suspend fun FileBatch.discardOriginal(item: Transfer, proof: CopyProof, movedTo: String? = null) {
    val storage = library.storage
    val activity = library.activity
    if (!storage.owned(item)) throw OriginalKept()
    val uri = item.uri.toUri()
    try {
        withContext(Dispatchers.IO) {
            check(localDocumentUri(item.uri))
            if (item.destination.isNotBlank()) {
                check(localDocumentUri(item.destination, tree = true))
                val tree = item.destination.toUri()
                check(DocumentsContract.isDocumentUri(activity, uri) && DocumentsContract.isTreeUri(uri) &&
                    uri.authority == tree.authority && DocumentsContract.getTreeDocumentId(uri) ==
                    DocumentsContract.getTreeDocumentId(tree) && DocumentsContract.getDocumentId(uri) !=
                    DocumentsContract.getTreeDocumentId(tree))
            } else {
                val parts = uri.pathSegments
                check(uri.authority == MediaStore.AUTHORITY && parts.size == 3 && parts[1] == "downloads" &&
                    (parts.last().toLongOrNull() ?: 0L) > 0L)
            }
            activity.contentResolver.verifyCopy(uri, proof)
        }
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            check(storage.owned(item))
            activity.playback.stopIfPlaying(setOf(item.uri))
            withContext(Dispatchers.IO) {
                if (item.destination.isNotBlank()) check(DocumentsContract.deleteDocument(activity.contentResolver, uri))
                else check(activity.contentResolver.delete(uri, null, null) == 1)
            }
            forget(item, movedTo)
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        throw OriginalKept()
    }
}

internal fun Library.confirmTrash(items: List<Transfer>, after: () -> Unit = {}): Unit = with(activity) {
    val applicable = items.distinctBy { it.uri }.filter { storage.owned(it) || storage.linked(it) }
    if (applicable.isEmpty()) {
        message("Solo puedes quitar archivos descargados o vinculados.")
        return@with
    }
    // Freeze the distinction the user saw in the confirmation. A link can never
    // become a request to delete a public file while the dialog is open.
    val owned = applicable.filter(storage::owned).mapTo(hashSetOf()) { it.uri }
    val count = owned.size
    val links = applicable.size - count
    val details = listOfNotNull(
        when (count) {
            0 -> null
            1 -> "Se moverá un archivo de SnapSeal a la Papelera. Podrás restaurarlo."
            else -> "Se moverán $count archivos de SnapSeal a la Papelera. Podrás restaurarlos."
        },
        when (links) {
            0 -> null
            1 -> "Se quitará un vínculo. Se conservará el original externo."
            else -> "Se quitarán $links vínculos. Se conservarán los originales externos."
        }
    ).joinToString(" ") { uiText(it) }
    val choice = if (count == 0) null else recoveryChoice(applicable, storage.downloaded())
    libraryConfirm(if (count > 0) "¿Mover a la Papelera?" else "¿Desvincular archivos?",
        details, if (count > 0) "Mover" else "Desvincular", choice?.view) {
        val permission = choice?.permit()
        fileOperation(applicable, "Quitando archivos…", "Archivos retirados", after) { item ->
            if (item.uri !in owned) {
                unlink(item)
                return@fileOperation
            }
            check(storage.owned(item))
            val saved = bin.save(item) {
                contentResolver.openInputStream(item.uri.toUri()) ?: error("Sin acceso al archivo.")
            }
            discardOriginal(item, saved.proof())
            deleted(item, saved, permission)
        }
    }
}

// Cancelling stops future copies. Only the final, verified handoff is non-cancellable.
internal fun <T> Library.fileOperation(
    items: List<T>, title: String, done: String, after: () -> Unit = {}, run: suspend FileBatch.(T) -> Unit
): Unit = with(activity) {
    val status = label("", 15, ink, true)
    val body = column().apply {
        gravity = Gravity.CENTER
        put(spinner(), 44, 44)
        put(status, wrap, 44, top = 12)
        put(pill("Cancelar", false) { pop() }, wrap, 44, top = 12)
    }
    var work: Job? = null
    push(body, { work?.cancel() })
    work = lifecycleScope.launch {
        try {
            val completion = runBatch(items, { index ->
                status.text = getString(R.string.lib_operation_progress, uiText(title), index + 1, items.size)
            }, run)
            if (isTop(body)) {
                pop()
                message(completion.message(activity, done))
            }
        } finally {
            // runBatch finishes registration of completed items even when Cancel was tapped.
            if (!isFinishing && !isDestroyed) {
                refresh()
                after()
            }
        }
    }
}

internal class LibraryTrash(private val library: Library) {
    private val activity = library.activity
    private val positions = Array(4) { RowPosition() }
    private val center = activity.column()
    private var firstPhoto = 0
    private val controls = activity.row()
    private val actions = activity.row()
    private val selectionBar = activity.row()
    private var refreshMarks: (() -> Unit)? = null
    private val selected = mutableSetOf<String>()
    private var kind = 0
    private var entries = emptyList<Trashed>()
    private var unreadable = 0
    private var job: Job? = null
    private var showing = emptyList<Trashed>()
    private var monitor: Job? = null
    private var emptyLink: View? = null
    private val history = activity.buttonIcon(R.drawable.ic_history, "Ver historial de descargas") {
        activity.showDeletedSources()
    }.apply { isVisible = false }

    private fun updateLink() {
        val any = !activity.deletedSources.changes.value.isNullOrEmpty()
        history.isVisible = any && showing.isNotEmpty()
        emptyLink?.isVisible = any
    }

    fun show(): Unit = with(activity) {
        val body = column().apply {
            put(libraryBar(uiText("Recuperar archivos eliminados")) {
                put(history, 46, 46)
                put(buttonIcon(R.drawable.ic_trash, "Vaciar Papelera") { delete(entries) }, 46, 46)
            }, full, 56)
            put(controls, full, 44)
            put(center, full, 0, 1f)
            put(actions, full, 76)
        }
        push(body, { job?.cancel(); monitor?.cancel() }, {
            if (selected.isEmpty()) false else {
                selected.clear()
                updateSelection()
                true
            }
        })
        monitor = lifecycleScope.launch {
            withContext(Dispatchers.IO) { deletedSources.entries() }
            deletedSources.changes.collect { updateLink() }
        }
        load()
    }

    private fun load() {
        job?.cancel()
        job = activity.lifecycleScope.launch {
            val listing = withContext(Dispatchers.IO) { library.bin.listing() }
            entries = listing.entries
            unreadable = listing.unreadable
            selected.clear()
            render()
        }
    }

    private fun toggle(entry: Trashed) {
        val id = entry.task.id
        if (!selected.add(id)) selected.remove(id)
        updateSelection()
    }

    private fun render(): Unit = with(activity) {
        controls.removeAllViews()
        center.removeAllViews()
        emptyLink = null
        showing = if (kind == 0) entries else entries.filter { it.task.matchesKind(kind) }
        refreshMarks = null
        val grid = kind == 3 && showing.isNotEmpty()
        actions.removeAllViews()
        actions.isVisible = showing.isNotEmpty()
        listOf("Todo", "Vídeo", "Música", "Foto").forEachIndexed { index, name ->
            controls.put(uiLabel(name, 14, if (index == kind) blackInk else ink, true).apply {
                gravity = Gravity.CENTER
                if (index == kind) background = shape(yellow, 18)
                action { kind = index; selected.clear(); render() }
            }, 0, 34, 1f, left = 5, right = 5)
        }
        if (unreadable > 0) center.put(label(uiFormat(
            "Se conservan los archivos que no se pudieron abrir ({0}).", unreadable.toString()),
            13, soft, lines = 4), left = 16, top = 10, right = 16)
        if (showing.isEmpty()) {
            val reason = when {
                entries.isNotEmpty() -> "No hay archivos de este tipo"
                unreadable > 0 -> "No hay archivos disponibles."
                else -> "La Papelera está vacía"
            }
            center.put(column().apply {
                gravity = Gravity.CENTER
                put(icon(R.drawable.ic_trash, yellow), 72, 72)
                put(uiLabel(reason, 16, ink, true), wrap, wrap, top = 18)
                val link = pill("Ver historial de descargas", false) { showDeletedSources() }
                emptyLink = link
                put(link, wrap, 44, top = 12)
            }, full, 0, 1f)
            updateLink()
            return@with
        }
        updateLink()
        center.put(uiLabel("Los archivos se guardan aquí hasta que los restaures, los borres " +
            "o desinstales SnapSeal.", 13, soft, lines = 4), left = 16, top = 10, right = 16)
        center.put(selectionBar, full, 48)
        if (grid) {
            val photos = showing.map { entry ->
                LocalPhoto(entry.task, { entry.data.inputStream() }, { toggle(entry) },
                    { actions(entry) }, { preview(entry) })
            }
            val gallery = privatePhotos(photos, selected, firstPhoto) { firstPhoto = it }
            center.put(gallery, full, 0, 1f)
            refreshMarks = { gallery.refreshPhotoChecks(selected) }
        } else {
            val rows = LibraryCheckRows<Trashed>(activity, false, saved = positions[kind], task = { it.task },
                checked = { it.task.id in selected }, toggle = ::toggle, open = {
                    if (selected.isEmpty()) actions(it) else toggle(it)
                }, thumbnail = { entry, pixels -> entry.thumbnail(pixels) }, preview = ::preview)
            rows.update(showing)
            center.put(rows.list, full, 0, 1f)
            refreshMarks = rows::refreshChecks
        }
        updateSelection()
    }

    /** Do not tear down the list, lose focus, re-open storage or decode the
     * same pictures every time the user checks a row. */
    private fun updateSelection(): Unit = with(activity) {
        refreshMarks?.invoke()
        selectionBar.removeAllViews()
        actions.removeAllViews()
        val chosen = showing.filter { it.task.id in selected }
        val checked = chosen.size == showing.size
        val count = chosen.ifEmpty { showing }
        selectionBar.apply {
            put(checkmark(checked), 20, 20, left = 16)
            put(uiLabel(if (checked) "Ninguno" else "Seleccionar todo", 14, ink),
                0, full, 1f, left = 8)
            put(label("${count.size}  ·  ${bytesText(count.sumOf { it.task.size })}", 13, soft),
                wrap, full, right = 16)
            action {
                if (checked) selected.clear() else selected.addAll(showing.map { it.task.id })
                updateSelection()
            }
        }
        val all = chosen.isEmpty()
        actions.put(pill(if (all) "Eliminar todo" else "Eliminar", false) {
            delete(count)
        }, 0, 44, 1f, left = 16, right = 4)
        actions.put(pill(if (all) "Restaurar todo" else "Restaurar (${chosen.size})") {
            restore(count)
        }, 0, 44, 1f, left = 4, right = 16)
    }

    private fun preview(entry: Trashed): Unit = with(activity) {
        val preview = LibraryPreview(activity, entry.task,
            restore = { restore(listOf(entry), it) }, delete = { delete(listOf(entry), it) })
        push(preview.view, preview::dispose)
        preview.start({ entry.data.inputStream() }, { entry.data.inputStream().channel })
    }

    private fun actions(entry: Trashed): Unit = with(activity) {
        sheet(column().apply {
            put(dataHeading(entry.task.title), full, 48)
            put(option(R.drawable.ic_play, "Vista previa") {
                pop()
                preview(entry)
            })
            put(option(R.drawable.lib_restore, "Restaurar") { pop(); restore(listOf(entry)) })
            put(option(R.drawable.ic_trash, "Eliminar definitivamente") { pop(); delete(listOf(entry)) })
        })
    }

    private fun restore(items: List<Trashed>, preview: LibraryPreview? = null) {
        fun restoreTo(original: Boolean) {
            if (preview?.closeForCommit() == false) return
            library.fileOperation(items, "Restaurando…", "Restauración completada", ::load) { entry ->
                val item = activity.publishLocal(entry.task, original, entry.savedHash) { entry.data.inputStream() }
                restore(item, entry)
            }
        }
        val title = "¿Restaurar ${fileCount(items.size)}?"
        if (items.none { it.task.destination.isNotBlank() }) {
            activity.libraryConfirm(title, "Los archivos restaurados aparecerán en Descargas/SnapSeal.",
                "Restaurar") { restoreTo(false) }
        } else with(activity) {
            sheet(column().apply {
                put(heading(title), full, 48)
                put(option(R.drawable.lib_restore, "Carpeta original",
                    "Si se ha perdido el permiso, el archivo seguirá en la Papelera.") {
                    pop()
                    restoreTo(true)
                })
                put(option(R.drawable.ic_download, "Descargas/SnapSeal") {
                    pop()
                    restoreTo(false)
                })
                gap(12)
            })
        }
    }

    private fun delete(items: List<Trashed>, preview: LibraryPreview? = null) {
        if (items.isEmpty()) return
        val retained = activity.deletedSources.changes.value.orEmpty().mapTo(hashSetOf()) { it.entry }
        val message = activity.uiText("Esta operación no se puede deshacer.") +
            if (items.any { it.task.id in retained }) " " +
                activity.uiText("Los enlaces que elegiste guardar seguirán en el historial.") else ""
        activity.libraryConfirm("¿Eliminar ${fileCount(items.size)} definitivamente?", message, "Eliminar") {
            if (preview?.closeForCommit() == false) return@libraryConfirm
            library.fileOperation(items, "Eliminando…", "Archivos eliminados", ::load) { entry ->
                withContext(Dispatchers.IO) { entry.erase() }
            }
        }
    }
}
