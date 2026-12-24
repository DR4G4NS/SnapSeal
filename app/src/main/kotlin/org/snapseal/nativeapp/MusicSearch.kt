package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val SONG_FILTER = "EgWKAQIIAWoKEAoQAxAEEAkQBQ=="
private val videoKey = Regex("[A-Za-z0-9_-]{11}")
private val authorKey = Regex("UC[A-Za-z0-9_-]{22}")
private val songClock = Regex("""(?:\d{1,3}:)?\d{1,2}:[0-5]\d""")

internal data class SongPage(val songs: List<Clip>, val cursor: String?)

private fun JSONObject.columnRuns() = optJSONObject("musicResponsiveListItemFlexColumnRenderer")
    ?.optJSONObject("text")?.optJSONArray("runs").items()

private fun JSONObject.artistId(): String? =
    optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.text("browseId")
        ?.takeIf(authorKey::matches)

private fun musicThumb(url: String): Boolean {
    val host = browserHost(url)
    return host == "i.ytimg.com" || host.endsWith(".googleusercontent.com") ||
        host.endsWith(".ggpht.com") || host.endsWith(".ytimg.com")
}

internal fun songCoverFallback(clip: Clip): Clip {
    if (clip.cover.isNotEmpty() || !clip.url.startsWith("https://music.youtube.com/watch?v=")) return clip
    val id = clip.url.substringAfter("?v=").substringBefore('&').takeIf(videoKey::matches) ?: return clip
    return clip.copy(cover = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
}

private fun JSONObject.song(): Clip? {
    val id = optJSONObject("playlistItemData")?.text("videoId")?.takeIf(videoKey::matches) ?: return null
    val columns = optJSONArray("flexColumns").items()
    val title = columns.firstOrNull()?.columnRuns()?.joinToString("") { it.text("text") }
        ?.trim()?.take(512)?.takeIf(String::isNotEmpty) ?: return null
    val details = columns.getOrNull(1)?.columnRuns().orEmpty()
    val artists = details.filter { it.artistId() != null }.distinctBy { it.artistId() }
    val channel = artists.firstOrNull()?.artistId()?.let { "https://www.youtube.com/channel/$it" }.orEmpty()
    val author = artists.joinToString(", ") { it.text("text") }.ifBlank {
        details.firstOrNull()?.text("text")?.takeUnless { songClock.matches(it) }.orEmpty()
    }.take(256)
    val clock = details.asReversed().firstNotNullOfOrNull { it.text("text").takeIf(songClock::matches) }
    val seconds = clock?.split(':')?.fold(0) { sum, part -> sum * 60 + part.toInt() } ?: 0
    val art = optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
        ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails").items()
        .sortedByDescending { it.optInt("width") }
        .firstNotNullOfOrNull { publicAsset(it.text("url"))?.takeIf(::musicThumb) }
    return Clip("https://music.youtube.com/watch?v=$id", title, author,
        art ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg", seconds, channel)
}

/** Read only the displayed song shelf. Suggestions, ads and unrelated carousels are not tracks. */
internal fun parseSongPage(json: JSONObject): SongPage? {
    val continuation = json.optJSONObject("continuationContents")?.optJSONObject("musicShelfContinuation")
    val shelf = continuation ?: json.optJSONObject("contents")?.optJSONObject("tabbedSearchResultsRenderer")
        ?.optJSONArray("tabs").items().firstNotNullOfOrNull { tab ->
            tab.optJSONObject("tabRenderer")?.optJSONObject("content")?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents").items().firstNotNullOfOrNull { it.optJSONObject("musicShelfRenderer") }
        } ?: return null
    val cursor = shelf.optJSONArray("continuations")?.optJSONObject(0)?.optJSONObject("nextContinuationData")
        ?.text("continuation")?.takeIf { it.length in 1..8192 && it.none(Char::isISOControl) }
    val songs = shelf.optJSONArray("contents").items().take(100)
        .mapNotNull { it.optJSONObject("musicResponsiveListItemRenderer")?.song() }.distinctBy { it.url }
    return SongPage(songs, cursor)
}

internal class MusicSearch {
    private class Session(val version: String) {
        val songs = LinkedHashMap<String, Clip>()
        val requested = hashSetOf<String>()
        var cursor: String? = null
        fun append(page: SongPage) {
            val count = songs.size
            page.songs.forEach { songs.putIfAbsent(it.url, it) }
            cursor = page.cursor?.takeUnless { it in requested || songs.size == count }
        }
    }
    private val sessions = LinkedHashMap<Triple<String, String, Boolean>, Session>(4, .75f, true)
    private val lock = Mutex()

    /** Return null if this client cannot parse a first page, allowing the general extractor to try. */
    suspend fun load(query: String, index: Int, count: Int, language: String, restricted: Boolean): List<Clip>? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val page = QueryFilters(Category.MUSIC).url(query)
                val key = Triple(page, language, restricted)
                val source = PublicSearch.MUSIC
                val session = if (index == 0) {
                    sessions.remove(key)
                    val version = publicSearchVersion(source.fetch(page, language, restricted))
                    if (version.isBlank()) return@withLock null
                    Session(version)
                } else sessions[key] ?: return@withLock null
                val start = index * count
                if (start > session.songs.size) return@withLock emptyList()
                val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", session.version)
                    .put("hl", language)
                while (session.songs.size < start + count) {
                    ensureActive()
                    val request = JSONObject().put("context", JSONObject().put("client", client))
                    val cursor = session.cursor
                    if (session.songs.isEmpty()) request.put("query", query.trim().take(240)).put("params", SONG_FILTER)
                    else if (cursor != null) request.put("continuation", cursor) else break
                    val result = source.fetch(page, language, restricted, request)
                    val parsed = parseSongPage(JSONObject(result))
                    if (parsed == null || parsed.songs.isEmpty()) {
                        if (session.songs.isEmpty()) return@withLock null
                        session.cursor = null
                        break
                    }
                    if (cursor != null) session.requested.add(cursor)
                    session.append(parsed)
                    if (session.cursor == null) break
                }
                sessions[key] = session
                if (sessions.size > 4) sessions.remove(sessions.keys.first())
                session.songs.values.drop(start).take(count)
            }
        }
}
