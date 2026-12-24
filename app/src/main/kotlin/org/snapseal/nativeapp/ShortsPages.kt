package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

/** Cursor advertised by the public search results. Never use a page-supplied URL for the next request. */
internal fun searchCursor(html: String): String? {
    val marker = "\"continuationItemRenderer\":"
    var index = 0
    repeat(12) {
        val start = html.indexOf(marker, index)
        if (start < 0) return null
        index = start + marker.length
        val row = runCatching {
            JSONTokener(html.substring(index, minOf(html.length, index + 32768))).nextValue() as JSONObject
        }.getOrNull() ?: return@repeat
        val endpoint = row.optJSONObject("continuationEndpoint") ?: return@repeat
        if (endpoint.optJSONObject("commandMetadata")?.optJSONObject("webCommandMetadata")
                ?.text("apiUrl") != SEARCH_PATH) return@repeat
        val command = endpoint.optJSONObject("continuationCommand") ?: return@repeat
        if (command.text("request") != "CONTINUATION_REQUEST_TYPE_SEARCH") return@repeat
        val cursor = command.text("token")
        if (cursor.length in 1..8192 && cursor.none { it.isISOControl() }) return cursor
    }
    return null
}

/** Limited in-memory page state shared between a search and the Shorts player it opened. */
internal class ShortsPages(
    private val fetch: suspend (String, String, Boolean, JSONObject?) -> String = PublicSearch.VIDEOS::fetch,
    private val now: () -> Long = System::nanoTime
) {
    private data class Key(val url: String, val language: String, val restricted: Boolean)

    private class Results(val opened: Long) {
        val pages = mutableListOf<List<Clip>>()
        val seen = hashSetOf<String>()
        val cursors = hashSetOf<String>()
        var version: String? = null
        var next: String? = null

        fun append(clips: List<Clip>): List<Clip> {
            val fresh = clips.filter { seen.add(it.url) }
            pages.add(fresh)
            return fresh
        }
    }

    private val sessions = LinkedHashMap<Key, Results>(4, .75f, true)
    private val locks = Array(16) { Mutex() }

    suspend fun load(
        query: String, filters: QueryFilters, index: Int, language: String, restricted: Boolean,
        shelf: List<Clip> = emptyList()
    ): List<Clip> = withContext(Dispatchers.IO) {
        if (index !in 0..99 || query.isBlank() || filters.category != Category.SHORTS ||
            filters.provider != SearchProvider.YOUTUBE) return@withContext emptyList()
        val key = Key(filters.url(query), language, restricted)
        locks[key.hashCode() and 15].withLock {
            val cached = synchronized(sessions) {
                sessions[key]?.takeIf { now() - it.opened in 0L..(if (index == 0) 20_000_000_000L else 180_000_000_000L) }
            }
            val session = cached ?: if (index == 0) Results(now()) else return@withLock emptyList()
            session.pages.getOrNull(index)?.let { return@withLock it }
            if (index != session.pages.size) return@withLock emptyList()

            // When All already contained a Shorts shelf, the first dedicated page is
            // requested only after Show more. The shelf never supplies a cursor.
            val initial = if (index == 0 && filters == QueryFilters(Category.SHORTS)) shelf else emptyList()
            val items = if (initial.isNotEmpty()) initial else {
                var fresh: List<Clip> = emptyList()
                var requests = 0
                while (fresh.isEmpty() && requests++ < 3) {
                    val version = session.version
                    val body = if (version == null) null else {
                        val cursor = session.next ?: break
                        if (version.isBlank()) break
                        val client = JSONObject().put("clientName", "WEB").put("clientVersion", version)
                            .put("hl", language)
                        JSONObject().put("context", JSONObject().put("client", client)).put("continuation", cursor)
                    }
                    val response = fetch(key.url, language, restricted, body)
                    val rows = parseShorts(response, restricted)
                    fresh = rows.filterNot { it.url in session.seen }
                    if (version == null) session.version = publicSearchVersion(response)
                    session.next = searchCursor(response)?.takeIf { session.cursors.add(it) }
                    if (rows.isEmpty()) break
                }
                fresh
            }
            val page = session.append(items)
            if (index == 0 && page.isNotEmpty()) synchronized(sessions) {
                sessions[key] = session
                if (sessions.size > 4) sessions.remove(sessions.keys.first())
            }
            page
        }
    }
}
