package org.snapseal.nativeapp

/** Keep the selection by URI, while returning files in the order shown by the active sort. */
internal class LibraryChoices(rows: List<Transfer>, checked: Set<String> = emptySet()) {
    val items = rows.asSequence().filter {
        it.stage == Stage.DONE && !it.privateDownload && it.uri.startsWith("content://")
    }.distinctBy { it.uri }.toList()
    private val marked = linkedSetOf<String>()
    val selected: Set<String> get() = marked
    private var unknown = 0
    private var total = 0L
    val bytes: Long? get() = total.takeIf { unknown == 0 && it > 0 }
    val all get() = marked.size == items.size && items.isNotEmpty()
    val first = items.indexOfFirst { it.uri in checked }.coerceAtLeast(0)

    init {
        if (checked.isNotEmpty()) items.forEach { if (it.uri in checked) toggle(it) }
    }

    fun toggle(item: Transfer) {
        val change = if (marked.add(item.uri)) 1 else {
            marked.remove(item.uri)
            -1
        }
        if (item.size <= 0) unknown += change else total += item.size * change
    }

    fun toggleAll() {
        val wasFull = all
        marked.clear()
        unknown = 0
        total = 0
        if (!wasFull) items.forEach(::toggle)
    }

    fun toggleVisible(visible: List<Transfer>) {
        val remove = visible.all { it.uri in marked }
        for (item in visible) if ((item.uri in marked) == remove) toggle(item)
    }

    fun chosen() = items.filter { it.uri in marked }

    /** Return null when the original selection flow would close. A cancelled
     * batch or any failed removal instead leaves the affected rows checked.
     */
    fun afterRemoval(stillPresent: (Transfer) -> Boolean): LibraryChoices? {
        val left = items.filter(stillPresent)
        if (left.isEmpty()) return null
        val failed = left.any { it.uri in marked }
        if (!failed && (marked.size > 4 || left.size < 3)) return null
        return LibraryChoices(left, marked)
    }
}
