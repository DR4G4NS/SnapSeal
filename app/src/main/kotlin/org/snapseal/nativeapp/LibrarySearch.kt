package org.snapseal.nativeapp

import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Fold Latin accents and ligatures solely for matching. Preserve marks in
 * other writing systems, emoji variants and all original display names.
 */
internal fun librarySearchKey(text: String): String {
    val base = text.lowercase(Locale.ROOT)
    if (base.all { it.code < 128 }) return base
    val decomposed = Normalizer.normalize(base, Normalizer.Form.NFD)
    return buildString(decomposed.length) {
        var latin = false
        for (char in decomposed) {
            val mark = Character.getType(char) == Character.NON_SPACING_MARK.toInt()
            if (mark && latin && char in '\u0300'..'\u036f') continue
            if (!mark) latin = char in 'a'..'z' || char == 'œ' || char == 'æ'
            when (char) {
                'œ' -> append("oe")
                'æ' -> append("ae")
                else -> append(char)
            }
        }
    }
}

internal enum class LibraryOrder(val label: String) {
    NEWEST("Más recientes"), OLDEST("Más antiguos"), ALPHABETICAL("Nombre de A a Z"),
    REVERSE("Nombre de Z a A"), LARGEST("Mayor tamaño"), SMALLEST("Menor tamaño");

    fun applyTo(items: List<Transfer>): List<Transfer> = when (this) {
        NEWEST -> items
        OLDEST -> items.asReversed()
        ALPHABETICAL -> items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        REVERSE -> items.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title })
        LARGEST -> items.sortedByDescending { it.size }
        SMALLEST -> items.sortedBy { it.size }
    }
}

/** Actual adapter positions, excluding ListView decorations and subfolders.
 * Keep the flat media list free of labels for selection and playback.
 */
internal data class LibraryHeading(val row: Int, val name: String)

internal class LibrarySections(val headers: List<LibraryHeading> = emptyList()) {
    fun at(row: Int) = headers.firstOrNull { it.row == row }
    fun itemAt(row: Int) = row - headers.count { it.row < row }
    fun rowOf(index: Int): Int {
        var position = index
        for (header in headers) if (header.row <= position) position++
        return position
    }
}

internal class LibraryMatches(
    val items: List<Transfer>, val folders: List<LocalFolder> = emptyList(),
    val sections: LibrarySections = LibrarySections()
)

internal class LibraryHits<T>(
    val items: List<T> = emptyList(), val sections: LibrarySections = LibrarySections()
)

/** A single screen reads immutable snapshots. Build the name index lazily
 * and reuse a completed prefix when the next keystroke interrupts a scan.
 * The two callers own separate instances and reject each other's rows.
 */
private class LibraryKeyIndex<T>(
    private val third: String, private val resolve: (T) -> Transfer?
) {
    private var snapshot: List<T>? = null
    private var keys = arrayOfNulls<String>(0)
    private val access = Mutex()

    suspend fun scan(
        source: List<T>, term: String, kind: Int = 0, grouped: Boolean = true,
        sort: (List<T>) -> List<T> = { it }
    ): LibraryHits<T> = access.withLock {
        val job = kotlinx.coroutines.currentCoroutineContext()
        if (snapshot !== source) {
            keys = arrayOfNulls(source.size)
            snapshot = source
        }
        val groups = Array(if (grouped) 3 else 1) { arrayListOf<T>() }
        for ((index, row) in source.withIndex()) {
            if (index % 128 == 0) job.ensureActive()
            val item = resolve(row) ?: continue
            val type = when {
                item.format.audio -> 2
                item.image -> 3
                else -> 1
            }
            if (kind != 0 && type != kind) continue
            if (term.isNotEmpty()) {
                val name = keys[index] ?: librarySearchKey(if (item.extension.isBlank()) item.title
                    else "${item.title}.${item.extension}").also { keys[index] = it }
                if (term !in name) continue
            }
            val group = when {
                !grouped || type == 2 -> 0
                type == 1 -> 1
                else -> 2
            }
            groups[group].add(row)
        }
        if (!grouped) return@withLock LibraryHits(sort(groups[0]))
        val found = ArrayList<T>(groups.sumOf { it.size })
        val headers = mutableListOf<LibraryHeading>()
        val labels = listOf("Música", "Vídeo", third)
        for ((index, entries) in groups.withIndex()) {
            job.ensureActive()
            if (entries.isEmpty()) continue
            headers.add(LibraryHeading(found.size + headers.size, labels[index]))
            found.addAll(sort(entries))
        }
        LibraryHits(found, LibrarySections(headers))
    }
}

internal class LibrarySearch {
    private val index = LibraryKeyIndex<Transfer>("Otros") { row ->
        row.takeIf { !it.privateDownload && it.stage == Stage.DONE && it.uri.startsWith("content://") }
    }

    suspend fun find(
        source: List<Transfer>, query: String, kind: Int = 0, order: LibraryOrder = LibraryOrder.NEWEST,
        grouped: Boolean = true, folders: List<LocalFolder> = emptyList()
    ): LibraryMatches = withContext(Dispatchers.Default) {
        val term = librarySearchKey(query.trim())
        if (term.isEmpty()) return@withContext LibraryMatches(emptyList())
        val found = index.scan(source, term, kind, grouped, order::applyTo)
        val directories = folders.filter { folder ->
            ensureActive()
            term in librarySearchKey(folder.title)
        }
        LibraryMatches(found.items, directories, found.sections)
    }
}

/** Only an unlocked view owns this instance. No URI lookups or external search. */
internal class VaultSearch<T>(task: (T) -> Transfer) {
    private val index = LibraryKeyIndex<T>("Foto") { row ->
        task(row).takeIf { it.privateDownload && it.stage == Stage.DONE && it.uri.isEmpty() }
    }

    suspend fun find(source: List<T>, query: String): LibraryHits<T> = withContext(Dispatchers.Default) {
        index.scan(source, librarySearchKey(query.trim()))
    }
}

/** Merging downloaded and linked files once avoids rebuilding the same
 * URI set on every playback refresh and on each letter of a search.
 */
internal class LibrarySources {
    private var previousFiles: List<Transfer>? = null
    private var previousLinks: List<Transfer>? = null
    private var combined: List<Transfer> = emptyList()

    @Synchronized fun read(files: List<Transfer>, links: List<Transfer>): List<Transfer> {
        if (previousFiles === files && previousLinks === links) return combined
        val seen = HashSet<String>(files.size + links.size)
        combined = buildList(files.size + links.size) {
            for (rows in listOf(files, links)) for (file in rows)
                if (file.stage == Stage.DONE && !file.privateDownload && file.uri.startsWith("content://") &&
                    seen.add(file.uri)) add(file)
        }
        previousFiles = files
        previousLinks = links
        return combined
    }
}
