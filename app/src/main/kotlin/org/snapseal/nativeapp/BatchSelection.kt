package org.snapseal.nativeapp

/** Each row owns one public item, even if a post supplies several items at
 * one URL. Keep the input snapshot independent of later paging and edits. */
internal class BatchSelection(links: List<Clip>, anchor: Clip? = null) {
    val items = links.asSequence().filter { clip ->
        !clip.live && clip.itemIndex >= 0 && linkIn(clip.url) == clip.url &&
            (anchor == null || !clip.playlist && !isCollectionUrl(clip.url))
    }.distinctBy { it.identity }.toMutableList()

    val focus = if (anchor == null || anchor.live || anchor.playlist || isCollectionUrl(anchor.url)) -1
        else items.indexOfFirst { it.identity == anchor.identity }
    val initialRow = if (focus > 4) focus - 2 else 0

    private val chosen = linkedSetOf<Pair<String, Int>>()

    init {
        if (anchor == null) selectAll()
        else if (focus >= 0) chosen.add(items[focus].identity)
    }

    val size get() = chosen.size
    val all get() = items.isNotEmpty() && size == items.size

    fun selected(clip: Clip) = clip.identity in chosen
    fun active() = items.filter(::selected)

    fun toggle(index: Int) {
        val id = items[index].identity
        if (!chosen.add(id)) chosen.remove(id)
    }

    private fun selectAll() {
        items.mapTo(chosen) { it.identity }
    }

    fun toggleAll() {
        if (all) chosen.clear() else selectAll()
    }
}
