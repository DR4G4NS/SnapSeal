package org.snapseal.nativeapp

/** One edition, two independent pages. No filenames or selection state go to disk. */
internal class StatusAlbums {
    enum class Kind(val label: String) { ALL("Todos"), PHOTOS("Fotos"), VIDEOS("Vídeos") }

    private val filters = arrayOf(Kind.ALL, Kind.ALL)
    private var recent = emptyList<Transfer>()
    private var copies = emptyMap<String, Transfer>()
    private var copyIds = emptySet<String>()
    private val chosen = linkedSetOf<String>()
    private var latestFirst = true

    var album = false
        private set
    val kind: Kind get() = filters[if (album) 1 else 0]
    val newest get() = latestFirst
    val originals get() = recent
    val hasCopies get() = copies.isNotEmpty()
    val savedCount get() = copies.size
    var rows = emptyList<Transfer>()
        private set
    val selecting get() = chosen.isNotEmpty()
    val selection get() = rows.filter { it.id in chosen }
    val selectedCount get() = chosen.size
    val pending get() = rows.filterNot(::saved)

    fun selected(item: Transfer) = item.id in chosen
    fun saved(item: Transfer) = item.id in copies || item.id in copyIds
    fun existingCopy(item: Transfer): Transfer? = copies[item.id]
    fun clear() = chosen.clear()
    fun toggle(item: Transfer) {
        if (rows.none { it.id == item.id }) return
        if (!chosen.add(item.id)) chosen.remove(item.id)
    }

    fun selectAll(unsavedOnly: Boolean = false) {
        chosen.clear()
        (if (unsavedOnly) pending else rows).mapTo(chosen) { it.id }
    }

    fun openSaved(show: Boolean) {
        if (album != show) {
            album = show
            chosen.clear()
            rebuild()
        }
    }

    fun filter(next: Kind) {
        if (next != kind) {
            filters[if (album) 1 else 0] = next
            chosen.clear()
            rebuild()
        }
    }

    fun sort(newestFirst: Boolean) {
        latestFirst = newestFirst
        rebuild()
    }

    fun updateRecent(values: List<Transfer>): Int {
        val old = recent.mapTo(hashSetOf()) { it.id }
        recent = values.distinctBy { it.id }
        rebuild()
        return if (album) 0 else rows.count { it.id !in old }
    }

    fun updateSaved(index: Map<String, Transfer>, afterSave: Boolean = false) {
        copies = index
        copyIds = index.values.mapTo(hashSetOf()) { it.id }
        if (afterSave) chosen.removeAll(copies.keys)
        rebuild()
    }

    private fun rebuild() {
        val data = if (album) copies.values.toList() else recent
        val visible = when (kind) {
            Kind.ALL -> data
            Kind.PHOTOS -> data.filter { it.image }
            Kind.VIDEOS -> data.filterNot { it.image }
        }
        rows = if (latestFirst) visible else visible.asReversed()
        if (chosen.isNotEmpty()) chosen.retainAll(rows.mapTo(hashSetOf()) { it.id })
    }
}
