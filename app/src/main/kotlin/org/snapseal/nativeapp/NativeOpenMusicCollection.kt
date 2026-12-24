package org.snapseal.nativeapp

import java.net.URI
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

/** A row points to an official publication. It never contains a media URL or a player. */
internal data class OpenMusicTrack(
    val origin: OpenMusicLink,
    val position: Int,
    val title: String = "",
    val artist: String = "",
    val seconds: Int = 0
)

private const val maxTracks = 500
private const val ldSelector = "script[type=application/ld+json]"

private fun musicRows(value: Any?, cap: Int): List<Any> = when (value) {
    is JSONArray -> (0 until minOf(cap, value.length())).map { value.opt(it) ?: JSONObject.NULL }
    null -> emptyList()
    else -> listOf(value)
}

private fun JSONObject.musicType(vararg names: String) = musicRows(opt("@type"), 8).any {
    it is String && it.substringAfterLast('/') in names
}

internal fun musicAccess(record: JSONObject) {
    socialGuard(record)
    for (key in record.keys()) {
        val flag = record.opt(key)
        if (flag !is Boolean && flag !is String && flag !is Number) continue
        val value = flag.toString().trim().lowercase()
        when (key.lowercase()) {
            "subscriptionrequired", "requiressubscription", "downloaddisabled", "ageverificationrequired" ->
                if (value in setOf("true", "1", "yes")) throw ProtectedMedia()
            "downloadable", "isplayable" ->
                if (value in setOf("false", "0", "no")) throw ProtectedMedia()
        }
    }
}

internal fun OpenMusicLink.declaredLink(value: String): OpenMusicLink? {
    val source = value.trim()
    if (source.isBlank() || source.length > 2048 || source.startsWith("//")) return null
    val address = if (source.startsWith('/')) "https://" + URI(url).host + source else source
    return NativeOpenMusic.link(address)?.takeIf { it.service == service && !it.short }
}

private fun JSONObject.references() = listOfNotNull(opt("url") as? String, opt("@id") as? String)
    .filterNot { it.startsWith('#') }

private fun OpenMusicLink.rowLink(value: String): OpenMusicLink? {
    val target = declaredLink(value) ?: return null
    if ("/embed/" in target.url || '#' in value) return null
    if (kind == "album" && service == OpenMusicService.TIDAL) {
        val path = URI(target.url).path
        if ("/album/" in path && path.substringAfter("/album/").substringBefore('/') != id) return null
    }
    return target.takeIf { it.single || kind == "playlist" && it.kind in setOf("video", "episode") }
}

/** Different country prefixes, hosts and path variants can still address the same track. */
private class HiddenTracks(private val origin: OpenMusicLink) {
    private val ids = mutableSetOf<Pair<String, String>>()
    private fun deny(value: String) {
        origin.rowLink(value)?.let { ids += it.kind to it.id }
    }

    fun omit(node: JSONObject) {
        node.references().forEach(::deny)
        when (val child = node.opt("item")) {
            is String -> deny(child)
            is JSONObject -> child.references().forEach(::deny)
        }
    }

    fun excludes(track: OpenMusicTrack) = (track.origin.kind to track.origin.id) in ids
}

private fun OpenMusicLink.parseTrack(node: Any, index: Int): OpenMusicTrack? {
    val row = node as? JSONObject
    if (row != null) musicAccess(row)
    val entry = row?.opt("item") ?: node
    val item = entry as? JSONObject
    if (item != null && item !== row) musicAccess(item)
    if (item != null && item.has("@type") &&
        !item.musicType("MusicRecording", "AudioObject", "ListItem", "PodcastEpisode", "VideoObject")) return null
    val urls = buildList {
        if (entry is String) add(entry)
        if (item != null) addAll(item.references())
        if (row !== item) (row?.opt("url") as? String)?.let(::add)
    }
    val track = urls.firstOrNull()?.let(::rowLink) ?: return null
    if (urls.drop(1).any { !track.identifies(rowLink(it)) }) return null
    val pos = row?.opt("position") ?: item?.opt("position")
    val position = if (pos == null) index + 1 else pos.toString().toIntOrNull()?.takeIf { it in 1..100_000 } ?: return null
    val raw = item?.optString("duration").orEmpty()
    val seconds = (raw.toLongOrNull() ?: raw.takeIf { it.length in 2..32 }?.let {
        runCatching { Duration.parse(it).seconds }.getOrNull()
    })?.takeIf { it in 1..86_400 }?.toInt() ?: 0
    val title = (item?.opt("name") as? String ?: row?.opt("name") as? String).orEmpty().musicLabel()
    val artist = artistLabel(item?.opt("byArtist") ?: item?.opt("author"))
    return OpenMusicTrack(track, position, title, artist, seconds)
}

private fun OpenMusicLink.tracksOf(owner: JSONObject, hidden: HiddenTracks): List<OpenMusicTrack>? {
    val data = owner.opt("track") ?: owner.opt("tracks") ?: owner.opt("itemListElement") ?: return null
    val container = (data as? JSONObject)?.takeIf { it.has("itemListElement") }
    if (container != null) {
        musicAccess(container)
        if (container.references().any { !identifies(declaredLink(it)) }) return emptyList()
    }
    val rows = musicRows(container?.opt("itemListElement") ?: data, maxTracks)
    val tracks = rows.mapIndexedNotNull { index, row ->
        try { parseTrack(row, index) } catch (_: ProtectedMedia) {
            if (row is JSONObject) hidden.omit(row)
            null
        }
    }
    // Repeats at different positions are intentional in playlists. Never guess between two
    // different publications claiming the same position or compact gaps left by hidden tracks.
    return tracks.groupBy { it.position }.toSortedMap().values.mapNotNull { same ->
        same.first().takeIf { first -> same.all { first.origin.identifies(it.origin) } }
    }
}

private fun OpenMusicLink.graphTracks(doc: Document): List<OpenMusicTrack> =
    doc.head().select("meta[property=music:song][content],meta[name=music:song][content]")
        .take(maxTracks).mapIndexedNotNull { index, tag ->
            rowLink(tag.attr("content"))?.takeIf { it.single }?.let { OpenMusicTrack(it, index + 1) }
        }

/** Only use the identified collection's own track list or its Open Graph music:song declarations.
 * Do not scrape recommendation links, expand a short link or consult another page here. */
internal fun openMusicCollection(
    origin: OpenMusicLink, doc: Document, html: String, meta: (String) -> String
): OpenMusicPage? {
    val scripts = doc.select(ldSelector)
    if (musicDenied.containsMatchIn(html)) {
        // A private row can be omitted individually. A page-wide restriction closes the card.
        if (scripts.size > 12 || musicDenied.containsMatchIn(doc.clone().apply {
                select(ldSelector).remove()
            }.outerHtml())) throw ProtectedMedia()
    }
    val owners = mutableListOf<JSONObject>()
    val hidden = HiddenTracks(origin)
    val expected = if (origin.kind == "album") "MusicAlbum" else "MusicPlaylist"
    for (script in scripts.take(12)) {
        val raw = script.data().trim()
        val root = socialJson(raw)
        if (root == null && musicDenied.containsMatchIn(raw)) throw ProtectedMedia()
        val nodes = musicRows(root, 80) + musicRows((root as? JSONObject)?.opt("@graph"), 80)
        for (node in nodes.filterIsInstance<JSONObject>()) {
            val parentRefs = node.references()
            if (parentRefs.any { !origin.identifies(origin.declaredLink(it)) }) {
                // A graph can declare access separately from a row referenced by @id.
                try { musicAccess(node) } catch (_: ProtectedMedia) { hidden.omit(node) }
                continue
            }
            musicAccess(node)
            val item = node.optJSONObject("mainEntity") ?: node
            if (!item.musicType(expected, "ItemList")) continue
            val refs = item.references()
            val identity = refs.ifEmpty { parentRefs }
            if (identity.isEmpty() || identity.any { !origin.identifies(origin.declaredLink(it)) }) continue
            // A generic list anchored to a section (e.g. #recommendations) is not a
            // declaration of the album itself, even when the document URL matches.
            if (!item.musicType(expected) && identity.all { '#' in it }) continue
            if (item !== node) musicAccess(item)
            owners += item
        }
    }
    val lists = owners.mapNotNull { origin.tracksOf(it, hidden) }.distinct()
    val tracks = if (lists.isEmpty()) origin.graphTracks(doc) else lists.singleOrNull().orEmpty()
    val owner = owners.filter { it.musicType(expected) }.singleOrNull()
    val title = (owner?.opt("name") as? String).orEmpty().ifBlank { meta("og:title") }
        .ifBlank { meta("twitter:title") }.musicLabel()
    if (title.isBlank()) return null
    val artist = artistLabel(owner?.opt("byArtist") ?: owner?.opt("author"))
    val widget = doc.select("meta[name=twitter:player][content],meta[property=twitter:player][content]")
        .mapNotNull { NativeOpenMusic.officialPlayer(origin, it.attr("content")) }.distinct().singleOrNull()
    return OpenMusicPage(origin, title, artist, 0, player = widget, tracks = tracks.filterNot(hidden::excludes))
}
