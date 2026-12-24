package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private val queueCall = Regex("""_palcoq\s*\.\s*push\s*\(\s*\[""")

/** Read the literal array passed to the legacy player. Never execute a script or
 * treat another artist's queue or a navigation sidebar as the selected list. */
internal fun palcoQueues(text: String): Sequence<JSONObject> = sequence {
    var after = 0
    for (call in queueCall.findAll(text).take(16)) {
        val start = call.range.last
        if (start < after) continue
        val end = musicStructureEnd(text, start) ?: continue
        after = end
        val queue = try { JSONArray(text.substring(start, end)) } catch (_: JSONException) { continue }
        for (i in 0 until minOf(queue.length(), 30)) {
            val group = queue.optJSONObject(i) ?: continue
            if (group.optJSONArray("musicas") != null) yield(group)
        }
    }
}

private const val blockedPalcoRow = "[hidden],[aria-hidden=true],template,aside,nav,footer," +
    "[data-login-required=true],[data-paywall=true],[data-age-gate=true],[data-download-disabled=true]," +
    "[data-allow-download=false],[data-drm],audio[controlslist*=nodownload],input[type=password]," +
    "[itemprop=isAccessibleForFree][content=false]"

private fun MusicLink.trackPage(raw: String): MusicLink? = resolve(raw)?.takeIf {
    it.site == MusicSite.PALCO && !it.collection && it.owner == owner
}

private fun MusicDocument.queueTrack(row: JSONObject, artist: String, cover: String): Clip? {
    if (!row.publicMusicRow(link.site)) return null
    val owner = row.optJSONObject("artista") ?: row.optJSONObject("artist")
    if (owner != null && (!owner.publicMusicRow(link.site) ||
            owner.palcoKey().let { it.isNotEmpty() && it != link.owner })) return null
    val slug = row.palcoKey()
    val declared = row.text("url")
    // The public /artist/song/ permalink is identified by these two slugs. Never
    // generate a CDN URL, substitute a numeric ID or issue a lookup per track.
    val target = when {
        declared.isNotEmpty() -> link.trackPage(declared)
        slug.isNotBlank() && slug.all { it.isLetterOrDigit() || it == '-' || it == '_' } ->
            link.trackPage("/" + link.owner + "/" + slug + "/")
        else -> null
    } ?: return null
    if (slug.isNotEmpty() && target.slug != slug) return null
    val title = row.text("nome").ifBlank { row.text("name") }.musicText().ifBlank { return null }
    val duration = row.optInt("duracao").takeIf { it > 0 } ?: row.optInt("duration")
    return Clip(target.url, title, artist, cover, duration.takeIf { it in 1..86_400 } ?: 0)
}

private fun MusicDocument.visiblePalcoTracks(artist: String, cover: String): List<Clip?>? {
    val lists = html.select("#js-cnt-musicas").filter { it.closest(blockedPalcoRow) == null }
    val list = lists.singleOrNull() ?: return null
    val owner = list.attr("data-dns").ifBlank { list.attr("data-slug") }
    if (owner.isNotBlank() && owner != link.owner) return null
    if (owner.isBlank() && meta("og:url").isBlank() && html.selectFirst("link[rel=canonical][href]") == null)
        return null
    val rows = list.select("li").filter { it.parent()?.closest("li") == null }
    if (rows.size !in 1..2000) return null
    return rows.map { row ->
        if (row.closest(blockedPalcoRow) != null || row.selectFirst(blockedPalcoRow) != null) return@map null
        val links = row.select("a[href]:not([download])").mapNotNull {
            val target = link.resolve(it.absUrl("href")) ?: return@mapNotNull null
            if (target.collection || target.site != MusicSite.PALCO) return@mapNotNull null
            target to it.text().ifBlank { it.attr("title") }.musicText()
        }
        val track = links.firstOrNull()?.first ?: return@map null
        if (track.owner != link.owner || links.any { !track.matches(it.first) }) return@map null
        val title = links.firstOrNull { it.second.isNotBlank() }?.second ?: return@map null
        Clip(track.url, title, artist, cover)
    }
}

/** Keep null slots for hidden or missing rows so paging never renumbers the source. */
internal fun MusicDocument.palcoAlbum(): MusicAlbum? {
    if (link.site != MusicSite.PALCO || !link.collection) return null
    val cover = link.site.asset(meta("og:image")).orEmpty()
    val description = meta("og:description").musicText(3000)
    val name = meta("author").musicText(120).ifBlank { link.owner }
    var selected: MusicAlbum? = null
    for (script in html.select("script:not([src])")) {
        val text = script.data().trim()
        if (PalcoState.matches(text)) {
            val state = PalcoState.read(text, link) ?: return null
            val author = state.author.ifBlank { name }
            val rows = state.tracks()?.map { entry ->
                entry?.takeIf { link.palcoAudio(it) != null }?.let { queueTrack(it, author, cover) }
            } ?: return null
            val album = MusicAlbum(author, author, description, cover, rows)
            if (selected != null && selected != album) return null
            selected = album
            continue
        }
        for (group in palcoQueues(text)) {
            val artist = group.optJSONObject("artista") ?: group.optJSONObject("artist") ?: continue
            if (artist.palcoKey() != link.owner) continue
            artist.checkMusicAccess(link.site, collection = true)
            group.checkMusicAccess(link.site, collection = true)
            val list = group.optJSONArray("musicas") ?: continue
            if (list.length() !in 1..2000) return null
            val author = artist.text("nome").ifBlank { artist.text("name") }.musicText(120).ifBlank { name }
            val rows = List(list.length()) { i -> list.optJSONObject(i)?.let { queueTrack(it, author, cover) } }
            val album = MusicAlbum(author, author, description, cover, rows)
            if (selected != null && selected != album) return null
            selected = album
        }
    }
    val album = selected ?: MusicAlbum(meta("og:title").musicText().ifBlank { name }, name, description, cover,
        visiblePalcoTracks(name, cover) ?: return null)
    return album.takeIf { it.items.any { track -> track != null } }
}
