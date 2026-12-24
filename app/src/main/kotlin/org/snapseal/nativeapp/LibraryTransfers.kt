package org.snapseal.nativeapp

/** Immutable lists for a single Downloads.items emission. Transfers are
 * immutable. Preserve the completed list when only a progress sample changed.
 */
internal class LibraryTransferView(
    val downloaded: List<Transfer>,
    val queued: List<Transfer>,
    val hasStopped: Boolean
)

internal class LibraryTransfers {
    private var previous: List<Transfer>? = null
    private var view = LibraryTransferView(emptyList(), emptyList(), false)

    @Synchronized fun read(items: List<Transfer>): LibraryTransferView {
        if (items === previous) return view
        val saved = view.downloaded
        var completed = 0
        var changed = false
        val running = ArrayList<Transfer>()
        val waiting = ArrayList<Transfer>()
        val paused = ArrayList<Transfer>()
        val failed = ArrayList<Transfer>()
        for (item in items) {
            when (item.stage) {
                Stage.DONE -> if (!item.privateDownload && item.uri.isNotBlank()) {
                    if (!changed && saved.getOrNull(completed) !== item) changed = true
                    completed++
                }
                Stage.RUNNING -> running += item
                Stage.WAITING -> waiting += item
                Stage.PAUSED -> paused += item
                Stage.ERROR -> failed += item
            }
        }
        val files = if (!changed && saved.size == completed) saved else items.filterTo(ArrayList(completed)) {
            it.stage == Stage.DONE && !it.privateDownload && it.uri.isNotBlank()
        }
        val resume = paused.isNotEmpty() || failed.isNotEmpty()
        running.addAll(waiting)
        running.addAll(paused)
        running.addAll(failed)
        previous = items
        view = LibraryTransferView(files, running, resume)
        return view
    }
}

/** Pin the visible order while selecting. A completed row disappears, a new
 * download starts unchecked, and a status change cannot move a checkbox under
 * the user's finger. Only IDs from a frozen confirmation can be cancelled.
 */
internal class LibraryQueueChoices {
    private val marked = linkedSetOf<String>()
    val selected: Set<String> get() = marked
    var selecting = false
        private set
    var rows = emptyList<Transfer>()
        private set
    val all get() = rows.isNotEmpty() && marked.size == rows.size

    fun update(active: List<Transfer>) {
        if (active.isEmpty()) clear()
        if (!selecting || rows.isEmpty() || sameOrder(active)) {
            rows = active
            return
        }
        val remaining = active.associateByTo(LinkedHashMap()) { it.id }
        val next = ArrayList<Transfer>(active.size)
        for (row in rows) {
            val current = remaining.remove(row.id)
            if (current == null) marked.remove(row.id) else next.add(current)
        }
        next.addAll(remaining.values)
        rows = next
    }

    private fun sameOrder(next: List<Transfer>) =
        rows.size == next.size && rows.indices.all { rows[it].id == next[it].id }

    fun start() {
        selecting = rows.isNotEmpty()
    }

    fun toggle(id: String) {
        if (!selecting || rows.none { it.id == id }) return
        if (!marked.add(id)) marked.remove(id)
    }

    fun toggleAll() {
        if (!selecting) return
        if (all) marked.clear() else rows.mapTo(marked) { it.id }
    }

    fun clear() {
        selecting = false
        marked.clear()
    }
}

internal fun pendingCancellations(requested: Set<String>, latest: List<Transfer>): Set<String> =
    latest.asSequence().filter { it.stage != Stage.DONE && it.id in requested }.map { it.id }.toSet()
