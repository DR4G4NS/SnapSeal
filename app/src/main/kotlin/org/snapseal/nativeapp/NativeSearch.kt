package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Parse only a search response's primary list. Sidebars, ads and menu endpoints are not results. */
internal class NativeSearch {
    internal data class Window(val clips: List<Clip>, val next: String?, val shorts: List<Clip> = emptyList())
    private data class Query(val url: String, val language: String, val restricted: Boolean)
    private class State(val version: String) {
        val clips = ArrayList<Clip>()
        val known = hashSetOf<String>()
        val shelf = LinkedHashMap<String, Clip>()
        val cursors = hashSetOf<String>()
        var next: String? = null
        @Volatile var updated = System.nanoTime()

        @Synchronized fun append(window: Window) {
            window.clips.filterTo(clips) { known.add(it.url) }
            for (item in window.shorts) {
                if (shelf.size == 24) break
                shelf.putIfAbsent(item.url, item)
            }
            next = window.next?.takeIf { cursors.add(it) }
            updated = System.nanoTime()
        }
    }

    private val locks = Array(16) { Mutex() }
    private val windows = LinkedHashMap<Query, State>(4, .75f, true)
    /** Only unfiltered results can supply a Shorts shelf. A topic, locale or policy
     * change starts a separate session and never sees the previous shelf. */
    fun shorts(query: String, filters: QueryFilters, language: String, restricted: Boolean): List<Clip> {
        if (filters != QueryFilters(Category.SHORTS)) return emptyList()
        val key = Query(QueryFilters(Category.ALL).url(query), language, restricted)
        return synchronized(windows) {
            val state = windows[key] ?: return@synchronized emptyList()
            if (System.nanoTime() - state.updated !in 0L..20_000_000_000L) emptyList()
            else synchronized(state) { state.shelf.values.toList() }
        }
    }

    suspend fun load(
        query: String, filter: QueryFilters, page: Int, count: Int, language: String, restricted: Boolean,
        fetch: suspend (String, String, Boolean, JSONObject?) -> String = PublicSearch.VIDEOS::fetch
    ): List<Clip>? = withContext(Dispatchers.IO) {
        if (page !in 0..99 || count !in 1..50 || query.isBlank() ||
            filter.category !in setOf(Category.VIDEO, Category.ALL, Category.CHANNEL, Category.PLAYLIST) ||
            filter.provider != SearchProvider.YOUTUBE) return@withContext null
        // Apply the displayed length boundaries to public results locally. Provider buckets
        // change independently of the app, and a duration filter can redirect away from results.
        val duration = filter.duration.takeIf { it in 1..3 && filter.category in setOf(Category.VIDEO, Category.ALL) } ?: 0
        val address = if (duration == 0) filter.url(query) else filter.copy(duration = 0).url(query)
        fun matches(clip: Clip): Boolean = when (duration) {
            1 -> clip.seconds in 1..239
            2 -> clip.seconds > 1200
            3 -> clip.seconds in 240..1200
            else -> true
        } && (duration == 0 || !clip.live && !clip.playlist)
        val key = Query(address, language, restricted)
        // Two views asking for the same slice share the result. Keep unrelated searches
        // independent and never hold the LRU monitor while waiting for a response.
        locks[key.hashCode() and 15].withLock {
            val state = synchronized(windows) {
                val at = System.nanoTime()
                windows.entries.removeAll { at - it.value.updated !in 0L..180_000_000_000L }
                windows[key]?.takeIf { page > 0 || it.clips.isNotEmpty() && at - it.updated < 20_000_000_000L }
            } ?: run {
                val html = fetch(address, language, restricted, null)
                val response = NativeYouTube.initialData(html) ?: return@withLock null
                val section = parse(response, filter.category, restricted, false) ?: return@withLock null
                State(publicSearchVersion(html)).apply { append(section) }
            }
            val begin = page * count
            var requests = 0
            fun available() = if (duration == 0) state.clips.size else state.clips.count(::matches)
            while (available() < begin + count && state.version.isNotEmpty() && requests++ < 6) {
                ensureActive()
                val cursor = state.next ?: break
                val client = JSONObject().put("clientName", "WEB").put("clientVersion", state.version).put("hl", language)
                val body = JSONObject().put("context", JSONObject().put("client", client)).put("continuation", cursor)
                val response = JSONObject(fetch(address, language, restricted, body))
                val next = parse(response, filter.category, restricted, true) ?: break
                state.append(next)
            }
            synchronized(windows) {
                windows[key] = state
                if (windows.size > 4) windows.remove(windows.keys.first())
            }
            state.clips.asSequence().filter(::matches).drop(begin).take(count).toList()
        }
    }

    internal fun parse(doc: JSONObject, category: Category, restricted: Boolean, more: Boolean): Window? {
        val entries = if (more) {
            val actions = doc.optJSONArray("onResponseReceivedCommands") ?: doc.optJSONArray("onResponseReceivedActions")
            actions.ytRows(10).mapNotNull { it.optJSONObject("appendContinuationItemsAction") }
                .firstOrNull { it.text("targetId") in setOf("", "search-feed", "search-results") }
                ?.optJSONArray("continuationItems")
        } else {
            val view = doc.ytAt("contents", "twoColumnSearchResultsRenderer", "primaryContents")
                ?: doc.ytAt("contents", "sectionListRenderer")?.let { JSONObject().put("sectionListRenderer", it) }
            view?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
        } ?: return null
        val meta = CollectionPage("", "", "", "", emptyList())
        fun parser(tab: String) = NativeChannelCards(NativeChannelRoute("", tab), meta, restricted)
        val videos = parser("videos")
        val lists = parser("playlists")
        val shortCards = if (category == Category.ALL) parser("shorts") else null
        val shelf = mutableListOf<Clip>()
        val rows = mutableListOf<Clip>()
        var next: String? = null
        fun read(row: JSONObject) {
            if (shortCards != null && shelf.size < 24) {
                val inline = row.optJSONObject("reelShelfRenderer")?.optJSONArray("items")
                    ?: row.ytAt("shelfRenderer", "content", "horizontalListRenderer")?.optJSONArray("items")
                    ?: row.optJSONObject("gridShelfViewModel")?.optJSONArray("contents")
                if (inline != null) inline.ytRows(24).mapNotNull(shortCards::parse).forEach(shelf::add)
                else shortCards.parse(row)?.let(shelf::add)
            }
            val candidate = when (category) {
                Category.VIDEO -> videos.parse(row)
                Category.PLAYLIST -> lists.parse(row)
                Category.CHANNEL -> channel(row, restricted)
                Category.ALL -> videos.parse(row) ?: lists.parse(row) ?: channel(row, restricted)
                else -> null
            }
            if (candidate != null) {
                val icon = row.ytAt("videoRenderer", "channelThumbnailSupportedRenderers",
                    "channelThumbnailWithLinkRenderer", "thumbnail").feedPhoto()
                rows += if (icon.isNotBlank()) candidate.copy(avatar = icon) else candidate
            }
        }
        for (section in entries.ytRows(128)) {
            val contents = section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")
            if (contents != null) contents.ytRows(128).forEach(::read) else {
                read(section)
                val command = section.ytAt("continuationItemRenderer", "continuationEndpoint")
                    ?: section.ytAt("continuationItemViewModel", "continuationCommand", "innertubeCommand")
                if (command != null) next = searchCommand(command) ?: next
            }
        }
        return Window(rows.distinctBy { it.url }, next, shelf.distinctBy { it.url }.take(24))
    }

    private fun searchCommand(command: JSONObject): String? {
        val path = command.ytAt("commandMetadata", "webCommandMetadata")?.text("apiUrl").orEmpty()
        val action = command.optJSONObject("continuationCommand") ?: return null
        val type = action.text("request")
        if (path.isNotBlank() && path != SEARCH_PATH || type.isNotBlank() && type != "CONTINUATION_REQUEST_TYPE_SEARCH")
            return null
        if (path.isBlank() && type.isBlank()) return null
        return action.text("token").takeIf { it.length in 1..8192 && it.all { c -> c in '!'..'~' } }
    }

    private fun channel(row: JSONObject, restricted: Boolean): Clip? {
        val item = row.optJSONObject("channelRenderer") ?: return null
        val id = item.text("channelId")
        val name = item.feedText("title").trim()
        if (name.isBlank() || !publicChannelId.matches(id) || item.optBoolean("isPrivate") ||
            restricted && !item.optBoolean("isFamilySafe", true)) return null
        val address = "$YT_WEB/channel/$id"
        val cover = item.optJSONObject("thumbnail").feedPhoto().ifBlank {
            item.optJSONObject("thumbnail")?.optJSONArray("thumbnails").ytRows(16).mapNotNull {
                val path = it.text("url")
                if (path.startsWith("//")) "https:$path".feedImage() else null
            }.lastOrNull().orEmpty()
        }
        return Clip(address, name.take(512), name.take(200), cover, channelUrl = address, avatar = cover,
            playlist = true, description = item.feedText("descriptionSnippet").take(500))
    }
}
