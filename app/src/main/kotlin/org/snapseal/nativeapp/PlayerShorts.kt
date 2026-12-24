package org.snapseal.nativeapp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import java.net.URI

/** Search results use a zero-based page. Channels use a one-based first item. */
data class ShortsContinuation(
    val channel: String = "",
    val from: Int = 1,
    val query: String = "",
    val filters: QueryFilters = QueryFilters(Category.SHORTS)
) {
    init {
        require(channel.isBlank() != query.isBlank())
        require(filters.category == Category.SHORTS)
        require(from >= if (channel.isBlank()) 0 else 1)
    }

    internal suspend fun load(engine: Engine): ShortPage {
        if (channel.isNotBlank()) {
            val page = engine.collection(channel, from, 50)
            val next = from + page.clips.size
            val more = page.clips.isNotEmpty() && (page.clips.size >= 50 || next <= page.count)
            return ShortPage(page.clips, if (more) copy(from = next) else null)
        }
        val page = engine.search(query, filters, from)
        return ShortPage(page, if (page.isEmpty() || from >= 99) null else copy(from = from + 1))
    }
}

/** A shelf can seed page zero. If the user reaches its last item, that same
 * page is already in the queue. Skip overlapping pages without losing the next
 * cursor. Do not chase an unbounded chain of duplicate results. */
internal suspend fun ShortsContinuation.nextDistinct(
    queue: List<PlayEntry>, read: suspend (ShortsContinuation) -> ShortPage
): ShortPage {
    var current = this
    repeat(3) {
        val page = read(current)
        val next = page.next
        if (next == null || page.clips.isEmpty() || page.newEntries(queue).isNotEmpty()) return page
        if (next.from <= current.from) return page.copy(next = null)
        current = next
    }
    return ShortPage(emptyList(), null)
}

/** The same video can be a /shorts URL in a search and a /watch URL on a channel. */
internal fun Clip.shortKey(): Pair<String, Int> {
    val uri = runCatching { URI(url) }.getOrNull() ?: return identity
    val host = uri.host?.lowercase() ?: return identity
    val path = uri.path.orEmpty().trim('/')
    val id = when {
        host == "youtu.be" -> path.substringBefore('/')
        host != "youtube.com" && !host.endsWith(".youtube.com") -> null
        path.startsWith("shorts/") -> path.substringAfter('/').substringBefore('/')
        path == "watch" -> uri.query?.split('&')?.firstOrNull { it.startsWith("v=") }?.substring(2)
        else -> null
    }
    return if (id.isNullOrBlank()) identity else "youtube:$id" to itemIndex
}

internal data class ShortPage(val clips: List<Clip>, val next: ShortsContinuation?) {
    fun newEntries(queue: List<PlayEntry>): List<PlayEntry> {
        val seen = queue.mapNotNullTo(hashSetOf()) { it.clip?.shortKey() }
        return clips.filter { !it.playlist && !isCollectionUrl(it.url) && seen.add(it.shortKey()) }
            .map { PlayEntry(clip = it, short = true) }
    }
}

internal fun Context.unmeteredWifi(): Boolean {
    val network = getSystemService(ConnectivityManager::class.java)
    val caps = network.getNetworkCapabilities(network.activeNetwork) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}

/**
 * A single speculative metadata request. No second player, background video
 * stream, history event or persisted signed URL. Once selected, ownership of
 * the request moves to the active resolver so that cancelling a fling is safe.
 */
internal class ShortPreload(
    private val scope: CoroutineScope, private val elapsed: () -> Long = SystemClock::elapsedRealtime
) {
    private var ahead: PlayEntry? = null
    private var request: Deferred<Media?>? = null
    private var started = 0L
    private var currentPolicy: (() -> Boolean)? = null

    fun offer(entry: PlayEntry?, engine: Engine) =
        offer(entry, { engine.mediaRevision }) { engine.inspect(it.url, it.itemIndex) }

    internal fun offer(
        entry: PlayEntry?, mediaRevision: () -> Long = { 0L }, resolve: suspend (Clip) -> Media
    ) {
        if (entry === ahead && currentPolicy?.invoke() == true) return
        clear()
        val clip = entry?.clip ?: return
        if (!entry.short || !entry.recordHistory) return
        val revision = mediaRevision()
        // Capture the revision in the job too. take() hands a pending request
        // to the player, so the result may arrive after this slot is cleared.
        val valid = { mediaRevision() == revision }
        currentPolicy = valid
        started = elapsed()
        ahead = entry
        request = scope.async {
            try {
                if (!valid()) return@async null
                resolve(clip).takeIf { valid() && it.streams.isNotEmpty() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }

    fun take(entry: PlayEntry): Deferred<Media?>? {
        val result = request?.takeIf {
            entry === ahead && !it.isCancelled && currentPolicy?.invoke() == true &&
                elapsed() - started in 0L until 120_000L
        }
        if (result != null) request = null
        clear()
        return result
    }

    fun clear() {
        request?.cancel()
        request = null
        currentPolicy = null
        ahead = null
    }
}
