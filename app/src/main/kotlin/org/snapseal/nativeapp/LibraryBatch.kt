package org.snapseal.nativeapp

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Bounded groups avoid rewriting every collection once per successful file.
 * Public copies are registered before the corresponding private backup is removed.
 */
internal class FileBatch(val library: Library) {
    private data class Addition(val task: Transfer, val afterRegistration: (() -> Unit)?)

    private val additions = mutableListOf<Addition>()
    private val dropped = linkedMapOf<String, Transfer>()
    private val links = linkedSetOf<String>()
    private val moves = linkedMapOf<String, String>()
    private val consented = linkedMapOf<String, String>()
    private val restored = mutableMapOf<String, String>()
    private var permit: DeletedSourceStore.Consent? = null

    // Only the explicit trash confirmation calls this, after the verified removal.
    // Generic forget/move operations include moves to the vault and must never opt in.
    fun deleted(item: Transfer, entry: Trashed?, consent: DeletedSourceStore.Consent?) {
        if (consent == null || entry == null || dropped[item.id] !== item || item.url.isEmpty()) return
        permit = consent
        consented[item.id] = entry.task.id
    }

    fun restore(item: Transfer, entry: Trashed) {
        queueAddition(item, entry::erase)
        restored[item.id] = entry.task.id
    }

    fun queueAddition(item: Transfer, afterRegistration: (() -> Unit)? = null) {
        check(item.stage == Stage.DONE && !item.privateDownload && item.uri.startsWith("content://"))
        additions += Addition(item, afterRegistration)
    }

    fun unlink(item: Transfer) {
        if (!library.storage.owned(item) && library.storage.linked(item)) links += item.uri
    }

    fun forget(item: Transfer, movedTo: String? = null) {
        if (library.storage.owned(item)) dropped[item.id] = item
        else unlink(item)
        if (movedTo != null) moves[item.uri] = movedTo
    }

    suspend fun flush(): Int {
        if (additions.isEmpty() && dropped.isEmpty() && links.isEmpty()) return 0
        return withContext(NonCancellable + Dispatchers.Main.immediate) {
            val host = library.activity
            val queue = host.app.queue
            var failures = 0
            val retired = dropped.values.filter(library.storage::owned)
            val recoverable = if (consented.isEmpty()) emptyList() else {
                // A dialog may outlive the original URL. Recheck the current DONE rows.
                val current = queue.items.value.asSequence().filter { it.id in consented }.associateBy { it.id }
                retired.mapNotNull { task ->
                    val live = current[task.id] ?: return@mapNotNull null
                    val id = consented[task.id] ?: return@mapNotNull null
                    if (task.sameRemoval(live)) id to live else null
                }
            }
            val forgotten = retired.mapTo(linkedSetOf()) { it.uri } + links
            if (additions.isNotEmpty()) queue.registerLocals(additions.map { it.task })
            if (forgotten.isNotEmpty()) {
                host.playback.stopIfPlaying(forgotten)
                library.storage.unlinkAll(links)
                host.playlists.applyChanges(forgotten, moves)
                retired.forEach { forgetMetadata(it.uri) }
                queue.forgetLocals(retired.mapTo(hashSetOf()) { it.id })
            }
            if (recoverable.isNotEmpty()) withContext(Dispatchers.IO) {
                val links = recoverable.mapNotNull { (id, task) ->
                    task.recoveryPageIfOwned(true)?.let { DeletedSource(id, it, task.format.playlistIndex) }
                }
                host.deletedSources.remember(permit, links)
            }
            val guards = additions.filter { it.afterRegistration != null }
            if (guards.isNotEmpty()) {
                val confirmed = queue.items.value.associate { it.id to it.uri }
                withContext(Dispatchers.IO) {
                    val recoveredIds = guards.mapNotNull { (task) ->
                        restored[task.id]?.takeIf { confirmed[task.id] == task.uri }
                    }.toSet()
                    if (recoveredIds.isNotEmpty()) host.deletedSources.forget(recoveredIds)
                    for ((task, erase) in guards) {
                        if (confirmed[task.id] != task.uri) failures++
                        else if (runCatching { erase?.invoke() }.isFailure) failures++
                    }
                }
            }
            additions.clear()
            dropped.clear()
            links.clear()
            moves.clear()
            consented.clear()
            restored.clear()
            permit = null
            failures
        }
    }
}

internal class BatchResult {
    var failed = 0
    var kept = 0

    fun message(context: Context, success: String = ""): String {
        if (failed == 0 && kept == 0) return context.uiText(success)
        val detail = mutableListOf<String>()
        if (failed > 0) detail += context.uiText("Hubo errores al procesar ${fileCount(failed)}.")
        if (kept > 0) detail += context.uiText(if (kept == 1)
            "La copia se guardó. No se pudo confirmar la retirada del original."
            else "Se guardaron las copias. Revisa los $kept originales que podrían seguir en su carpeta.")
        return detail.joinToString(" ")
    }
}

internal suspend fun <T> Library.runBatch(
    items: List<T>, progress: (Int) -> Unit = {}, operation: suspend FileBatch.(T) -> Unit
): BatchResult {
    val batch = FileBatch(this)
    val result = BatchResult()
    try {
        for ((index, item) in items.withIndex()) {
            currentCoroutineContext().ensureActive()
            progress(index)
            try { batch.operation(item) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: OriginalKept) { result.kept++ }
            catch (_: Exception) { result.failed++ }
            if ((index + 1) % 32 == 0) {
                result.failed += batch.flush()
                yield()
            }
        }
    } finally {
        // Cancellation stops new items but must not hide copies that are already complete.
        result.failed += batch.flush()
    }
    return result
}
