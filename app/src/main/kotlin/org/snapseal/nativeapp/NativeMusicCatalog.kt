package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import kotlin.math.roundToInt

private fun JSONObject.excludedTrack() = optBoolean("private") || optBoolean("is_draft") ||
    optBoolean("is_capped") || optBoolean("unreleased_track") || optBoolean("encoding_pending") ||
    optBoolean("encoding_error") || text("streaming") in setOf("0", "false")

private fun MusicDocument.tralbum(): JSONObject? {
    val data = html.selectFirst("[data-tralbum]")?.attr("data-tralbum")?.trim() ?: return null
    return musicObject(data)
}

private fun JSONObject.bandPublication(collection: Boolean, matches: (String) -> Boolean): Boolean {
    val current = optJSONObject("current") ?: return true
    val declared = current.text("url")
    if (declared.isNotBlank() && !matches(declared) ||
        current.text("type") !in setOf("", if (collection) "album" else "track")) return false
    if (declared.isNotBlank() || collection) current.checkMusicAccess(MusicSite.BAND, collection)
    return true
}

/** Both the music resolver and the generic page reader must select the same row, even
 * if another track is the only one that currently has a playable file. */
internal fun JSONObject.bandTrack(matches: (String) -> Boolean): JSONObject? {
    if (!bandPublication(false, matches)) return null
    val active = optJSONObject("current")
    val current = active?.text("id").orEmpty()
    val tracks = optJSONArray("trackinfo") ?: return null
    if (tracks.length() !in 1..5000) return null
    val selected = tracks.items().singleOrNull { row ->
        val path = row.text("title_link")
        val id = row.text("track_id").ifEmpty { row.text("id") }
        val matched = if (path.isNotBlank()) matches(path) else current.isNotEmpty() && current == id
        matched && (current.isEmpty() || id.isEmpty() || id == current)
    } ?: return null
    active?.checkMusicAccess(MusicSite.BAND)
    selected.checkMusicAccess(MusicSite.BAND)
    if (selected.excludedTrack() || active?.excludedTrack() == true) return null
    return selected
}

private fun JSONObject.durationSeconds() =
    optDouble("duration", 0.0).takeIf { it.isFinite() && it in 0.0..604800.0 }?.roundToInt() ?: 0

private fun JSONObject.artist(default: String) = text("artist").musicText(120).ifBlank { default }

internal fun MusicDocument.bandRecording(): MusicRecording? {
    val album = tralbum() ?: return null
    val selected = album.bandTrack(link::matches) ?: return null
    val title = selected.text("title").musicText().ifBlank { return null }
    val url = link.site.asset(selected.optJSONObject("file")?.text("mp3-128").orEmpty()) ?: return null
    val path = URI(url).path
    val id = selected.text("track_id").ifEmpty { selected.text("id") }
    if (!path.contains("/mp3-128/") && !path.endsWith(".mp3", true)) return null
    if (id.isNotEmpty() && "/mp3-128/" in path && path.substringAfterLast('/') != id) return null
    return MusicRecording(link, title, selected.artist(album.artist(link.owner)),
        link.site.asset(meta("og:image")).orEmpty(), selected.durationSeconds(), url, "mp3",
        preview = selected.optBoolean("is_preview"), verifyMp3 = true,
        description = meta("og:description").musicText(3000), bitrate = 128)
}

internal fun MusicDocument.bandAlbum(): MusicAlbum? {
    val album = tralbum() ?: return null
    if (!album.bandPublication(true, link::matches)) return null
    val rows = album.optJSONArray("trackinfo") ?: return null
    if (rows.length() !in 1..5000) return null
    val current = album.optJSONObject("current") ?: return null
    if (current.excludedTrack()) return null
    val albumTitle = current.text("title").musicText().ifEmpty { return null }
    val author = album.artist(link.owner)
    val cover = link.site.asset(meta("og:image")).orEmpty()
    val items = List(rows.length()) { i ->
        val row = rows.optJSONObject(i)?.takeIf {
            !it.excludedTrack() && it.publicMusicRow(link.site)
        } ?: return@List null
        val track = link.resolve(row.text("title_link"))?.takeIf {
            it.site == link.site && it.owner == link.owner && !it.collection
        } ?: return@List null
        val title = row.text("title").musicText().ifBlank { return@List null }
        Clip(track.url, title, row.artist(author), cover, row.durationSeconds())
    }
    if (items.none { it != null }) return null
    return MusicAlbum(albumTitle, author, meta("og:description").musicText(3000), cover, items)
}

internal fun JSONObject.palcoKey() = text("dns").ifBlank { text("slug") }

private fun MusicDocument.palcoFile(song: JSONObject, artist: String, identified: Boolean = false): MusicRecording? {
    if (song.palcoKey().let { it != link.slug && !(identified && it.isBlank()) }) return null
    if (song.text("url").let { it.isNotBlank() && !link.matches(it) }) return null
    val owner = song.optJSONObject("artista") ?: song.optJSONObject("artist")
    val ownerKey = owner?.palcoKey().orEmpty()
    if (ownerKey.isNotBlank() && ownerKey != link.owner) return null
    owner?.checkMusicAccess(link.site, collection = true)
    val audio = link.palcoAudio(song) ?: return null
    val title = song.text("nome").ifBlank { song.text("name") }.musicText().ifBlank { return null }
    val name = owner?.text("nome").orEmpty().ifBlank { owner?.text("name").orEmpty() }
        .ifBlank { artist }.musicText(120).ifBlank { link.owner }
    return MusicRecording(link, title, name, publicAsset(meta("og:image")).orEmpty(), song.palcoSeconds(),
        audio.url, audio.extension, preview = audio.preview, verifyMp3 = audio.extension == "mp3",
        description = meta("og:description").musicText(3000))
}

/** Older artist pages list a canonical song link in each row. A neighbouring
 * row's play/download button never belongs to the selected recording.
 */
private fun MusicDocument.palcoRow(): MusicRecording? {
    val row = html.select("#js-cnt-musicas li").mapNotNull { item ->
        if (item.closest("[hidden],[aria-hidden=true],template") != null) return@mapNotNull null
        val page = item.select("a[href]").firstOrNull {
            it.closest("li") == item && link.matches(it.absUrl("href"))
        } ?: return@mapNotNull null
        item to page
    }.singleOrNull() ?: return null
    val (item, page) = row
    if (item.select("a[href]:not([download])").any {
            val target = musicPageLink(it.absUrl("href"))
            target != null && target.site == MusicSite.PALCO && !link.matches(target) &&
                !(target.collection && target.owner == link.owner)
        }) return null
    val assets = item.select("a[download][href],audio[src],audio source[src]").filter {
        it.closest("li") == item && it.closest("[hidden],[aria-hidden=true],template") == null
    }.mapNotNull { node ->
        link.site.asset(node.absUrl(if (node.hasAttr("href")) "href" else "src"))
    }.filter { URI(it).path.endsWith(".mp3", true) }.distinct()
    val url = assets.singleOrNull() ?: return null
    val title = page.text().ifBlank { page.attr("title") }.musicText().ifBlank { return null }
    val image = meta("og:image").ifBlank { html.selectFirst("img.art-foto[src]")?.absUrl("src").orEmpty() }
    return MusicRecording(link, title, meta("author").musicText(120).ifBlank { link.owner },
        publicAsset(image).orEmpty(), 0, url, "mp3", preview = "/preview/" in URI(url).path.lowercase(),
        verifyMp3 = true)
}

/** Reuse public player metadata only if there was no track selector. Do not
 * send another request for a denied page or pick the first of several audios.
 */
private fun MusicDocument.palcoPublicPlayer(): MusicRecording? {
    if (html.selectFirst("#js-cnt-musicas li") != null) return palcoRow()
    if (meta("og:url").isBlank() && html.selectFirst("link[rel=canonical]")?.attr("href").isNullOrBlank())
        return null
    val files = PageMedia.parse(html.outerHtml(), link.url).filter {
        URI(it.url).path.endsWith(".mp3", true)
    }
    val source = files.singleOrNull() ?: return null
    val url = link.site.asset(source.url) ?: return null
    // A lone audio element in a recommendation or advertisement is not the
    // page recording. Require page-level metadata or an explicit track id.
    val declared = listOf("og:audio", "og:audio:url", "og:audio:secure_url", "twitter:player:stream")
        .any { name -> link.site.asset(meta(name)) == url }
    if (!declared && html.select("audio[src], audio source[src]").none { element ->
            val player = element.closest("audio") ?: return@none false
            val slug = player.attr("data-dns").ifEmpty { player.attr("data-slug") }
            slug == link.slug && link.site.asset(element.absUrl("src")) == url
        }) return null
    val title = source.title.musicText().ifBlank { return null }
    val sample = "/preview/" in URI(url).path.lowercase() || title.contains("prévia", true) ||
        title.contains("preview", true)
    return MusicRecording(link, title, source.author.musicText(120).ifBlank { link.owner }, source.image,
        source.seconds, url, "mp3", preview = sample, verifyMp3 = true,
        description = meta("og:description").musicText(3000))
}

internal fun MusicDocument.palcoRecording(): MusicRecording? {
    var primary: MusicRecording? = null
    var hasSelector = false
    fun select(candidate: MusicRecording?): Boolean {
        if (candidate == null || primary?.let { it.asset != candidate.asset } == true) return false
        primary = candidate
        return true
    }
    for (script in html.select("script:not([src])")) {
        val text = script.data().trim()
        if (PalcoState.matches(text)) {
            val state = PalcoState.read(text, link) ?: return null
            val song = state.recording(link) ?: return null
            if (!select(palcoFile(song, state.author))) return null
            hasSelector = true
            continue
        }
        for (group in palcoQueues(text)) {
            val list = group.optJSONArray("musicas") ?: continue
            val artist = group.optJSONObject("artista") ?: group.optJSONObject("artist")
            val key = artist?.palcoKey().orEmpty()
            if (key.isNotBlank() && key != link.owner) continue
            val name = artist?.text("nome").orEmpty().ifBlank { artist?.text("name").orEmpty() }
                .ifBlank { group.text("nome") }
            for (i in 0 until minOf(list.length(), 2000)) {
                val song = list.optJSONObject(i) ?: continue
                if (song.palcoKey() != link.slug) continue
                val owner = song.optJSONObject("artista") ?: song.optJSONObject("artist")
                if (owner?.palcoKey()?.takeIf { it.isNotBlank() }?.let { it != link.owner } == true) continue
                if (song.text("url").let { it.isNotBlank() && !link.matches(it) }) continue
                hasSelector = true
                artist?.checkMusicAccess(link.site, collection = true)
                owner?.checkMusicAccess(link.site, collection = true)
                group.checkMusicAccess(link.site, collection = true)
                if (!select(palcoFile(song, name))) return null
            }
        }
        if (script.id() == "__NEXT_DATA__") {
            val page = musicObject(text)?.optJSONObject("props")?.optJSONObject("pageProps") ?: continue
            val song = page.optJSONObject("music") ?: page.optJSONObject("song") ?: continue
            hasSelector = true
            val artist = page.optJSONObject("artist")
            val key = artist?.palcoKey().orEmpty()
            if (key.isNotBlank() && key != link.owner) return null
            if (!select(palcoFile(song, artist?.text("name").orEmpty()))) return null
        }
        if (script.attr("type") == "application/ld+json") {
            for (data in palcoSubjects(text, "MusicRecording", "AudioObject")) {
                if (listOf("mp3", "hls", "contentUrl", "audio", "associatedMedia", "encoding").none(data::has)) continue
                hasSelector = true
                val artist = data.optJSONObject("byArtist")?.text("name").orEmpty()
                if (!select(palcoFile(data, artist, identified = true))) return null
            }
        }
    }
    return primary ?: if (!hasSelector) palcoPublicPlayer() else null
}
