package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val publicChannelHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")
private val channelName = Regex("""[\p{L}\p{N}\p{M}_.-]{1,100}""")
private val channelTabs = setOf("videos", "shorts", "playlists", "streams")

internal data class NativeChannelRoute(
    val page: String, val tab: String = "", val list: String = "", val owner: String = ""
) {
    companion object {
        fun resolve(url: String): NativeChannelRoute? {
            val uri = youtubeHttps(url) ?: return null
            if (uri.host.lowercase() !in publicChannelHosts || uri.rawPath.contains("%2f", true)) return null
            if (uri.path == "/playlist" || uri.path == "/watch") {
                val id = uri.rawQuery.orEmpty().split('&').singleOrNull { it.startsWith("list=") }
                    ?.drop(5)?.takeIf(publicListId::matches) ?: return null
                return NativeChannelRoute("$YT_WEB/playlist?list=$id", list = id)
            }
            val parts = uri.path.removePrefix("/").removeSuffix("/").split('/')
            val base = when {
                parts.first().startsWith("@") -> 1
                parts.first() in setOf("channel", "user", "c") -> 2
                else -> return null
            }
            if (parts.size !in base..base + 1) return null
            val name = if (base == 1) parts.first().drop(1) else parts[1]
            if (!channelName.matches(name) || name == "." || name == "..") return null
            if (parts.first() == "channel" && !publicChannelId.matches(name)) return null
            val tab = parts.getOrElse(base) { "videos" }.takeIf { it in channelTabs } ?: return null
            val path = "/" + parts.take(base).joinToString("/")
            val owner = YT_WEB + URI(null, null, path, null).toASCIIString()
            return NativeChannelRoute("$owner/$tab", tab, owner = owner)
        }
    }
}

private data class ChannelSection(val meta: CollectionPage, val target: String, val rows: JSONArray)

private fun channelSection(
    route: NativeChannelRoute, page: JSONObject, selected: JSONObject, restricted: Boolean
): ChannelSection? {
    val source = page.ytAt("metadata", "channelMetadataRenderer") ?: return null
    if (restricted && !source.optBoolean("isFamilySafe", true)) return null
    val channel = source.text("externalId")
    if (route.owner.startsWith("$YT_WEB/channel/") && channel.isNotBlank() && !route.owner.endsWith("/$channel"))
        return null
    val endpoint = selected.ytAt("endpoint", "commandMetadata", "webCommandMetadata")
        ?.text("url").orEmpty().substringBefore('?').trimEnd('/')
    val tab = endpoint.substringAfterLast('/').ifEmpty { selected.text("tabIdentifier") }
    if (tab != route.tab) return null
    val title = source.feedText("title").trim().take(512).ifEmpty { return null }
    val meta = CollectionPage(title, title, source.feedText("description").take(3000),
        source.optJSONObject("avatar").feedPhoto(), emptyList())
    val content = selected.optJSONObject("content") ?: return null
    val grid = content.optJSONObject("richGridRenderer") ?: content.optJSONObject("sectionListRenderer")
        ?.optJSONArray("contents").ytRows(8).flatMap {
            it.optJSONObject("itemSectionRenderer")?.optJSONArray("contents").ytRows(6)
        }.firstNotNullOfOrNull { it.optJSONObject("gridRenderer") } ?: return null
    val items = grid.optJSONArray("contents") ?: grid.optJSONArray("items") ?: return null
    return ChannelSection(meta, grid.text("targetId"), items)
}

private fun playlistSection(route: NativeChannelRoute, page: JSONObject, selected: JSONObject): ChannelSection? {
    val list = route.list
    val metadata = page.ytAt("metadata", "playlistMetadataRenderer")
    val header = page.ytAt("header", "playlistHeaderRenderer")
    val side = page.ytAt("sidebar", "playlistSidebarRenderer")?.optJSONArray("items")
    val primary = side.ytRows(8).firstNotNullOfOrNull { it.optJSONObject("playlistSidebarPrimaryInfoRenderer") }
    val owner = side.ytRows(8).firstNotNullOfOrNull {
        it.ytAt("playlistSidebarSecondaryInfoRenderer", "videoOwner", "videoOwnerRenderer")
    }
    val declared = listOfNotNull(header?.text("playlistId"),
        primary?.ytAt("navigationEndpoint", "watchEndpoint")?.text("playlistId"))
    if (declared.any { it.isNotBlank() && it != list }) return null
    val title = metadata.feedText("title").ifBlank { header.feedText("title") }
        .ifBlank { primary.feedText("title") }.trim().take(512).ifEmpty { return null }
    val author = owner.feedText("title").ifBlank { header.feedText("ownerText") }
    val description = metadata.feedText("description").ifBlank { primary.feedText("description") }
    val count = header.feedText("numVideosText").ifBlank {
        val first = primary?.optJSONArray("stats")?.optJSONObject(0)
        first?.optJSONArray("runs")?.optJSONObject(0)?.text("text").orEmpty()
    }.feedCount().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val cover = primary?.ytAt("thumbnailRenderer", "playlistVideoThumbnailRenderer", "thumbnail").feedPhoto()
    val meta = CollectionPage(title, author.take(256), description.take(3000), cover, emptyList(), count)
    val sections = selected.ytAt("content", "sectionListRenderer")?.optJSONArray("contents")
    for (section in sections.ytRows(12)) {
        val block = section.optJSONObject("itemSectionRenderer") ?: continue
        val items = block.optJSONArray("contents") ?: continue
        val renderer = items.ytRows(8).firstNotNullOfOrNull { it.optJSONObject("playlistVideoListRenderer") }
        if (renderer != null) {
            if (renderer.has("playlistId") && renderer.text("playlistId") != list) continue
            return ChannelSection(meta, renderer.text("targetId").ifBlank { list },
                renderer.optJSONArray("contents") ?: continue)
        }
        // The modern layout places tracks directly in the playlist's own
        // section. The sibling continuation belongs to recommendations.
        if (block.text("targetId") == list) return ChannelSection(meta, list, items)
    }
    return null
}

private fun firstSection(route: NativeChannelRoute, data: JSONObject, restricted: Boolean): ChannelSection? {
    val root = data.ytAt("contents", "twoColumnBrowseResultsRenderer")
        ?: data.ytAt("contents", "singleColumnBrowseResultsRenderer") ?: return null
    val tab = root.optJSONArray("tabs").ytRows(32).mapNotNull { it.optJSONObject("tabRenderer") }
        .singleOrNull { it.optBoolean("selected") } ?: return null
    return if (route.list.isEmpty()) channelSection(route, data, tab, restricted)
    else playlistSection(route, data, tab)
}

internal object NativeChannel {
    private data class Query(val page: String, val language: String, val restricted: Boolean)

    /** A short-lived single-use window avoids re-reading earlier pages on
     * every scroll. Keep only the unconsumed cards and the next cursor. */
    private data class Window(
        val version: String, val meta: CollectionPage, val target: String,
        val rest: List<Clip>, val cursor: String?, val from: Int, val at: Long = System.nanoTime()
    )
    private val windows = LinkedHashMap<Query, Window>()

    suspend fun collection(
        url: String, from: Int, count: Int, language: String, restricted: Boolean
    ): CollectionPage? = load(url, from, count, language, restricted, ::publicFeedFetch)

    internal suspend fun load(
        url: String, from: Int, count: Int, language: String, restricted: Boolean, fetch: NativeFeedFetch
    ): CollectionPage? = withContext(Dispatchers.Default) {
        val route = NativeChannelRoute.resolve(url) ?: return@withContext null
        if (from < 1 || from > Int.MAX_VALUE - 250) return@withContext null
        val size = count.coerceIn(1, 250)
        val key = Query(route.page, language, restricted)
        val web = NativeChannelWeb(route.page, language, restricted, fetch)
        val cached = synchronized(windows) {
            windows.remove(key)?.takeIf { from > 1 && from == it.from &&
                System.nanoTime() - it.at in 0L..180_000_000_000L }
        }
        val action = NativeFeedAction.BROWSE
        val start = cached ?: run {
            val (version, data) = web.start() ?: return@withContext null
            val section = firstSection(route, data, restricted) ?: return@withContext null
            val cards = NativeChannelCards(route, section.meta, restricted)
            Window(version, section.meta, section.target,
                section.rows.ytRows(400).mapNotNull(cards::parse).toList(), action.cursor(section.rows), 1)
        }
        val skip = from - start.from
        val buffer = start.rest.toMutableList()
        var next = start.cursor
        val seen = hashSetOf<String>()
        val reader = NativeChannelCards(route, start.meta, restricted)
        while (buffer.size < skip + size && next != null) {
            ensureActive()
            if (start.target.isBlank() || !seen.add(next) || seen.size > 12) break
            val response = web.more(action, start.version, next) ?: return@withContext null
            val rows = response.feedRows(start.target) ?: return@withContext null
            val fresh = rows.ytRows(400).mapNotNull(reader::parse).toList()
            if (fresh.isEmpty()) {
                next = null
                break
            }
            buffer.addAll(fresh)
            next = action.cursor(rows)?.takeUnless { it in seen }
        }
        if (buffer.isEmpty() && from == 1) return@withContext null
        if (buffer.size <= skip && next != null) return@withContext null
        val clips = buffer.drop(skip).take(size)
        val meta = if (start.meta.cover.isBlank() && route.list.isNotEmpty())
            start.meta.copy(cover = buffer.firstOrNull()?.cover.orEmpty()) else start.meta
        if (clips.size == size) {
            val rest = buffer.drop(skip + size)
            val pending = Window(start.version, meta, start.target, rest, next, from + size)
            synchronized(windows) {
                windows[key] = pending
                if (windows.size > 6) windows.remove(windows.keys.first())
            }
        }
        meta.copy(clips = clips, received = clips.size)
    }
}
