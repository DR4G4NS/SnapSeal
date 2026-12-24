package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A folder chosen for this action never changes the preferred download destination. */
internal class LibraryCopies(private val library: Library) {
    private data class Request(val items: List<Transfer>, val move: Boolean)

    private val activity = library.activity
    private var pending: Request? = null
    private val picker = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val job = pending
        pending = null
        if (job != null && tree != null) prepare(job, tree)
    }

    fun choose(items: List<Transfer>, move: Boolean = false) {
        if (items.isEmpty() || pending != null) return
        fun launch() {
            pending = Request(items, move)
            runCatching { picker.launch(null) }.onFailure {
                pending = null
                activity.message("No hay un selector de carpetas disponible.")
            }
        }
        if (!move) launch()
        else if (items.all(library.storage::owned)) activity.libraryConfirm("¿Mover los archivos seleccionados?",
            "Elige otra carpeta. SnapSeal solo eliminará cada original cuando haya verificado la copia. " +
                "Tus listas se actualizarán.", "Mover", ::launch)
    }

    private fun prepare(job: Request, tree: Uri): Unit = with(activity) {
        if (!localDocumentUri(tree.toString(), tree = true) || !DocumentsContract.isTreeUri(tree)) return@with
        if (job.move && job.items.any { it.destination == tree.toString() }) {
            message("Elige una carpeta distinta a la de origen.")
            return@with
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val root = DocumentFile.fromTreeUri(activity, tree)
                    check(root != null && root.isDirectory && root.canRead() && root.canWrite())
                    contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message("No hay permiso de escritura en esa carpeta.")
                return@launch
            }
            library.fileOperation(job.items, if (job.move) "Moviendo archivos…" else "Copiando archivos…",
                if (job.move) "Archivos movidos" else "Archivos copiados") { item ->
                check(!job.move || library.storage.owned(item))
                val (copy, proof) = copyToFolder(item, tree)
                queueAddition(copy)
                if (job.move) discardOriginal(item, proof, movedTo = copy.uri)
            }
        }
    }
}

internal suspend fun Context.copyToFolder(source: Transfer, tree: Uri): Pair<Transfer, CopyProof> {
    require(source.stage == Stage.DONE && !source.privateDownload && source.uri.startsWith("content://"))
    require(localDocumentUri(tree.toString(), tree = true) && DocumentsContract.isTreeUri(tree))
    val ext = source.extension.lowercase().takeIf { it.matches(Regex("[a-z0-9]{2,8}")) } ?: "bin"
    val name = "${fileTitle(source.title.localDisplayName())}.$ext"
    val copy = publishRecoverableCopy(name, source.mime, tree.toString(), source.size) {
        checkNotNull(contentResolver.openInputStream(source.uri.toUri()))
    }
    val result = source.localRecord(UUID.randomUUID().toString(), copy.proof.bytes, copy.uri.toString(),
        ext, tree.toString())
    return result to copy.proof
}
