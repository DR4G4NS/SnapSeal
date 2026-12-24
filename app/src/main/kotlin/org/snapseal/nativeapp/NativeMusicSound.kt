package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val soundId = Regex("""[1-9][0-9]{0,18}""")
private val presetRate = Regex("""(?:^|[_-])([1-9][0-9]{1,3})k$""")
private val scriptKinds = setOf("", "application/javascript", "text/javascript", "module")
private val soundWall = Regex(
    """(?i)^(?:access denied|security check|captcha|just a moment|verification required|sign in to continue|log in to continue|this track is private|content unavailable)(?:$|[ .·|:…-])"""
)

internal fun Document.checkSoundPage() {
    if (soundWall.containsMatchIn(title().trim()) ||
        select("h1").any { it.ownMusicElement() && soundWall.containsMatchIn(it.text().trim()) })
        throw ProtectedMedia()
}

private fun JSONObject.checkSoundAccess(collection: Boolean = false) {
    checkMusicAccess(MusicSite.SOUND, collection)
    requireBroadcastAccess()
}

private fun JSONObject.allowedOnSound() = try {
    checkSoundAccess()
    true
} catch (_: ProtectedMedia) { false }

private fun JSONObject.visibleOnSound() = optBoolean("public", true) &&
    text("sharing").lowercase() in setOf("", "public") && text("state").lowercase() in setOf("", "finished") &&
    text("policy").uppercase() in setOf("", "ALLOW", "SNIP") && !optBoolean("has_drm") && !optBoolean("is_private")

private fun JSONObject.soundCover(): String =
    MusicSite.SOUND.asset(text("artwork_url")) ?:
        MusicSite.SOUND.asset(optJSONObject("user")?.text("avatar_url").orEmpty()).orEmpty()

private fun JSONObject.soundSeconds() = (optLong("duration") / 1000).takeIf { it in 1..604800 }?.toInt() ?: 0
private fun JSONObject.soundAuthor() = optJSONObject("user")?.text("username").orEmpty().musicText(120)

internal fun MusicLink.soundPermalink(raw: String): Boolean {
    if (raw.isBlank() || raw.startsWith("//")) return false
    if (!raw.startsWith('/')) {
        val addr = publicAsset(raw) ?: return false
        if (URI(addr).host.equals("w.soundcloud.com", true)) return false
    }
    return matches(raw)
}

/** A display name is not a permalink. Check the stable fields supplied by
 * the chosen record without manufacturing an artist or track URL. */
private fun MusicLink.ownsSound(item: JSONObject): Boolean {
    val expected = if (collection) "playlist" else "track"
    if (item.text("kind") !in setOf("", expected) || item.text("permalink") !in setOf("", slug)) return false
    if (item.has("id") && !item.isNull("id") && !soundId.matches(item.socialValue("id"))) return false
    val user = item.optJSONObject("user") ?: return true
    if (user.text("permalink") !in setOf("", owner)) return false
    if (item.socialValue("user_id").isNotEmpty() && user.socialValue("id").isNotEmpty() &&
        item.socialValue("user_id") != user.socialValue("id")) return false
    val artist = user.socialValue("permalink_url").takeIf(String::isNotBlank) ?: return true
    val address = rememberedUrl(publicAsset(artist) ?: return false) ?: return false
    val uri = URI(address)
    return uri.host.lowercase() in setOf("soundcloud.com", "m.soundcloud.com", "www.soundcloud.com") &&
        uri.port in setOf(-1, 443) && uri.path.trimEnd('/') == "/$owner" &&
        !soundIndirect.containsMatchIn(uri.query.orEmpty())
}

private data class SoundRecords(val selected: JSONObject?, val tracks: List<JSONObject>)

/** Only direct records can own the page. Separate track records can fill
 * playlist IDs only when the playlist itself already declares those IDs. */
private fun MusicDocument.soundRecords(): SoundRecords? {
    var selected: JSONObject? = null
    var conflict = false
    val siblings = mutableListOf<JSONObject>()
    val type = if (link.collection) "playlist" else "sound"
    var arrays = 0
    for (script in html.select("script:not([src])")) {
        if (script.attr("type").substringBefore(';').trim().lowercase() !in scriptKinds ||
            !script.ownMusicElement()) continue
        val entries = soundArrays(script.data())
        if (entries == null) {
            conflict = true
            continue
        }
        arrays += entries.size
        if (arrays > 16) throw NativeLimit()
        for (list in entries) for (index in 0 until list.length()) {
            val row = list.optJSONObject(index) ?: continue
            val data = row.optJSONObject("data") ?: continue
            if (link.collection && row.text("hydratable") == "sound") siblings.add(data)
            if (row.text("hydratable") != type || !link.soundPermalink(data.socialValue("permalink_url"))) continue
            data.checkSoundAccess(link.collection)
            if (!link.ownsSound(data) || selected != null && !sameMusicDeclaration(selected, data)) conflict = true
            else selected = data
        }
    }
    return if (conflict) null else SoundRecords(selected, siblings)
}

/** Missing references on an immediate child are inherited. A conflicting
 * URL, even inside a matching page, cannot be used to authorize a file. */
private fun MusicLink.schemaOwner(row: JSONObject): Boolean? {
    var known = false
    val widget = row.socialValue("embedUrl")
    if (widget.isNotEmpty() && !matches(widget)) return false
    for (key in listOf("url", "@id", "mainEntityOfPage")) {
        val raw = row.optJSONObject(key)?.socialValue("@id", "url") ?: row.socialValue(key)
        if (raw.isBlank() || raw.startsWith('#')) continue
        if (raw == row.text("contentUrl") && mediaUrl(raw) != null) continue
        if (!soundPermalink(raw.substringBefore('#'))) return false
        known = true
    }
    return true.takeIf { known }
}

private data class SoundSchema(val item: JSONObject?)

private fun MusicDocument.soundSchema(): SoundSchema? {
    var selected: JSONObject? = null
    var conflict = false
    var left = 192
    fun parse(node: Any?, parent: JSONObject?, depth: Int) {
        if (--left < 0 || depth > 7) throw NativeLimit()
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) parse(node.opt(i), parent, depth + 1)
            is JSONObject -> {
                val type = if (link.collection) node.schemaType("MusicPlaylist") || node.schemaType("MusicAlbum")
                    else node.schemaType("MusicRecording") || node.schemaType("AudioObject")
                if (type) {
                    val own = link.schemaOwner(node)
                    val page = parent?.let { link.schemaOwner(it) }
                    if (own == false || page == false || own != true && page != true) return
                    parent?.checkSoundAccess(link.collection)
                    node.checkSoundAccess(link.collection)
                    if (selected != null && !sameMusicDeclaration(selected, node)) conflict = true
                    else selected = node
                    return
                }
                if (node.has("@graph")) parse(node.opt("@graph"), parent, depth + 1)
                if (node.has("mainEntity") && (!node.has("@type") || node.schemaType("WebPage")))
                    parse(node.opt("mainEntity"), node, depth + 1)
            }
        }
    }
    val scripts = html.select("script[type=application/ld+json]:not([src])").filter(Element::ownMusicElement)
    if (scripts.size > 16) throw NativeLimit()
    for (script in scripts) {
        val text = script.data().trim()
        if (text.length !in 2..512_000 || musicStructureEnd(text, 0) != text.length) continue
        parse(socialJson(text), null, 0)
    }
    return if (conflict) null else SoundSchema(selected)
}

private data class SoundFile(val url: String, val ext: String, val preview: Boolean, val bitrate: Int, val rank: Int)

private val sampleFields = listOf("snipped", "isPreview", "isSample", "is_preview", "preview")
private fun JSONObject.soundSample() = text("policy").equals("SNIP", true) ||
    sampleFields.any { key -> optBoolean(key) || text(key) == "1" }

/** Rank complete files ahead of extracts, then prefer the public download
 * action and progressive audio. No provider API URL is a media resource. */
private class SoundFiles(private val link: MusicLink, private val shortened: Boolean) {
    private val available = linkedMapOf<String, SoundFile>()
    private val denied = mutableSetOf<String>()
    private val inconsistentRates = mutableSetOf<String>()
    private var repeatedDenial = false
    private var player = false
    private var conflict = false

    fun choices(offerPlayer: Boolean, multiple: Boolean): List<SoundFile> {
        if (available.isEmpty() && repeatedDenial) throw ProtectedMedia()
        if (conflict) return emptyList()
        if (available.isEmpty() && offerPlayer && player) throw PublicPlayers(listOf(link.url))
        if (available.isEmpty()) return emptyList()
        val order = compareBy<SoundFile> { it.preview }.thenBy { it.rank }.thenByDescending { it.bitrate }
        if (!multiple) return listOf(available.values.minWith(order))
        val ordered = available.values.sortedWith(order)
        val first = ordered.first()
        if (first.preview || first.ext == "m3u8") return listOf(first)
        // A secondary playlist would trigger a second manifest inspection.
        // Only add direct files distinguishable in the existing selector.
        val chosen = mutableListOf(first)
        val counts = ordered.asSequence().filterNot { it.preview }.groupingBy { it.ext to it.bitrate }.eachCount()
        for (file in ordered.drop(1)) {
            if (file.preview || file.ext == "m3u8" || file.url in inconsistentRates) continue
            if (chosen.any { it.ext == file.ext &&
                    (it.bitrate == file.bitrate || it.bitrate == 0 || file.bitrate == 0) }) continue
            if (counts[file.ext to file.bitrate] != 1) continue
            chosen += file
            if (chosen.size == 3) break
        }
        return chosen
    }

    fun add(raw: String, mime: String = "", protocol: String = "", snippet: Boolean = false,
            rate: Int = 0, download: Boolean = false) {
        if (raw.isEmpty()) return
        val asset = link.site.asset(raw) ?: return
        if (asset in denied) {
            repeatedDenial = true
            return
        }
        val uri = URI(asset)
        val path = uri.path.lowercase()
        if (path.isBlank() || soundIndirect.containsMatchIn(uri.query.orEmpty()) ||
            path.split('/').any { it in setOf("api", "redirect", "license", "drm", "private") }) return
        val type = mime.substringBefore(';').trim().lowercase()
        val ext = audioExtension(path, type) ?: return
        if ('.' in path.substringAfterLast('/') && audioExtension(path, "") == null) return
        if (protocol.isNotEmpty() && (ext == "m3u8") != (protocol == "hls")) return
        if (type.isNotBlank() && type != "audio/$ext" && audioExtension("", type) != ext &&
            !(ext == "m3u8" && protocol == "hls" && type.startsWith("audio/")) &&
            !(ext == "opus" && type == "audio/ogg")) return
        val sample = snippet || shortened || "/preview/" in path || "/playlist/0/30/" in path
        val rank = when {
            download -> 0
            ext == "m3u8" -> 2
            else -> 1
        }
        // A second mention of the same file can reveal a shorter duration.
        // The order of fields must never promote a sample to a full song.
        val previous = available[asset]
        if (previous != null && previous.ext != ext) {
            conflict = true
            return
        }
        val oldRate = previous?.bitrate ?: 0
        if (oldRate > 0 && rate > 0 && oldRate != rate || ext == "mp3" && rate > 320) inconsistentRates += asset
        val bitrate = if (asset in inconsistentRates) 0 else maxOf(rate, oldRate)
        available[asset] = SoundFile(asset, ext, sample || previous?.preview == true,
            bitrate, minOf(rank, previous?.rank ?: rank))
    }

    fun hydration(sound: JSONObject) {
        player = sound.optBoolean("streamable")
        add(sound.socialValue("download_url"), download = true)
        add(sound.socialValue("stream_url"))
        val media = sound.optJSONObject("media") ?: return
        media.checkSoundAccess()
        val items = media.optJSONArray("transcodings") ?: return
        if (items.length() > 64) throw NativeLimit()
        var protectedCount = 0
        val full = maxOf(sound.optLong("full_duration"), sound.optLong("duration"))
        val mediaSample = media.soundSample()
        for (idx in 0 until items.length()) {
            val item = items.optJSONObject(idx) ?: continue
            val format = item.optJSONObject("format")
            val protocol = format?.text("protocol").orEmpty()
            if (!item.allowedOnSound() || format?.allowedOnSound() == false ||
                protocol == "encrypted-hls") {
                // The same URL can also occur in stream_url or another
                // variant. A refusal applies to every copy of that file.
                link.site.asset(item.socialValue("url"))?.let { asset ->
                    denied.add(asset)
                    if (available.remove(asset) != null) repeatedDenial = true
                }
                protectedCount++
                continue
            }
            if (format == null || protocol !in setOf("progressive", "hls")) continue
            val runtime = item.optLong("duration")
            val snippet = mediaSample || item.soundSample() || format.soundSample() ||
                runtime > 0 && full - runtime > 2000
            val rate = presetRate.find(item.text("preset"))?.groupValues?.get(1)?.toIntOrNull()
                ?.takeIf { it in 8..1536 } ?: 0
            add(item.socialValue("url"), format.text("mime_type"), protocol, snippet, rate)
        }
        if (protectedCount > 0 && protectedCount == items.length() && available.isEmpty()) throw ProtectedMedia()
    }

    fun schema(item: JSONObject, inherited: Boolean = false, duration: Int = 0, parentPreview: Boolean = false) {
        item.checkSoundAccess()
        val allowed = inherited || item.authorizesDownload() || item.optBoolean("downloadable")
        val seconds = item.socialSeconds("duration")
        val snippet = parentPreview || item.soundSample() ||
            duration > 0 && seconds > 0 && duration - seconds > 2
        val path = item.socialValue("contentUrl")
        val playerUrl = item.socialValue("embedUrl")
        if (link.matches(playerUrl) && URI(playerUrl).host.equals("w.soundcloud.com", true)) player = true
        if (allowed && path.isNotEmpty()) add(path, item.socialValue("encodingFormat"), snippet = snippet)
        for (action in item.downloadActions(link.slug, link::soundPermalink)) {
            if (path.isBlank() || action.url == path) add(action.url, action.type, snippet = snippet, download = true)
        }
        if (!item.schemaType("MusicRecording")) return
        for (field in listOf("audio", "encoding", "associatedMedia")) {
            val rows = item.optJSONArray(field)
            if (rows != null && rows.length() > 16) throw NativeLimit()
            for (child in rows?.items() ?: listOfNotNull(item.optJSONObject(field))) {
                if (!child.schemaType("AudioObject") || child.schemaType("MusicRecording") ||
                    link.schemaOwner(child) == false) continue
                schema(child, allowed, duration, snippet)
            }
        }
    }
}

internal fun MusicDocument.soundRecording(offerPlayer: Boolean = false): MusicRecording? =
    soundTable(offerPlayer)?.primary

internal fun MusicDocument.soundTable(offerPlayer: Boolean): SoundTable? {
    val records = soundRecords() ?: return null
    val sound = records.selected
    val schema = (soundSchema() ?: return null).item
    if (sound == null && schema == null || sound != null && !sound.visibleOnSound()) return null
    val title = sound.socialValue("title").ifBlank { schema.socialValue("name") }.musicText().ifBlank { return null }
    val seconds = sound?.soundSeconds()?.takeIf { it > 0 } ?: schema.socialSeconds("duration")
    val full = sound?.optLong("full_duration") ?: 0
    val supplied = sound?.optLong("duration") ?: 0
    val shortened = sound?.soundSample() == true || supplied > 0 && full - supplied > 2000
    val files = SoundFiles(link, shortened)
    if (sound != null) files.hydration(sound)
    if (schema != null) files.schema(schema, duration = seconds)
    val id = sound.socialValue("id").takeIf(soundId::matches).orEmpty()
    val multiple = id.isNotEmpty() && sound != null && (sound.optBoolean("downloadable") || sound.authorizesDownload())
    val rows = files.choices(offerPlayer, multiple)
    if (rows.isEmpty()) return null
    val author = sound?.soundAuthor().orEmpty().ifBlank { artistLabel(schema?.opt("byArtist")) }.ifBlank { link.owner }
    val image = sound?.soundCover().orEmpty().ifBlank { link.site.asset(schema.socialValue("image")).orEmpty() }
    val description = sound.socialValue("description").ifBlank { schema.socialValue("description") }.musicText(3000)
    return SoundTable(id, rows.map { row ->
        MusicRecording(link, title, author, image, seconds, row.url, row.ext, row.preview, row.ext == "mp3",
            description = description, views = sound?.optLong("playback_count") ?: 0, bitrate = row.bitrate)
    })
}

/** Keep each edition tied to the exact public track, file and preview state.
 * A short MP3 discovered by the header reader cannot join a complete edition. */
internal class SoundTable(private val id: String, private val files: List<MusicRecording>) {
    val primary = files.first()

    private fun document(song: MusicRecording, probe: MusicMp3?): JSONObject {
        val result = song.json(probe)
        if (id.isNotEmpty() && song.extension != "m3u8") {
            val key = manifestId(id, song.link.url, song.asset, song.extension, song.bitrate.toString(),
                result.optBoolean("snap_preview").toString())
            result.getJSONArray("formats").getJSONObject(0).put("format_id", "music-sc-file-$key")
        }
        return result
    }

    suspend fun resolve(inspect: suspend (MusicRecording) -> MusicMp3?): JSONObject? {
        val probe = if (primary.verifyMp3) inspect(primary) ?: return null else null
        val result = document(primary, probe)
        val duration = result.optInt("duration")
        if (files.size == 1 || duration <= 0 || result.optBoolean("snap_preview")) return result
        val formats = result.getJSONArray("formats")
        withTimeoutOrNull(2_000L) {
            for (song in files.drop(1)) {
                currentCoroutineContext().ensureActive()
                // A vanished secondary edition must not invalidate an already
                // verified primary. A denial or transport failure still exits.
                val checked = if (song.verifyMp3) NativeMusic.available { inspect(song) } ?: break else null
                if (checked != null && (checked.seconds <= 0 || checked.bytes <= 0 ||
                        kotlin.math.abs(checked.seconds - duration) > maxOf(2, duration / 50))) continue
                val edition = document(song, checked)
                if (!edition.optBoolean("snap_preview")) formats.put(edition.getJSONArray("formats").getJSONObject(0))
            }
        }
        currentCoroutineContext().ensureActive()
        return result
    }
}

/** A null entry records a conflict or refusal for one ID. Resolve each
 * declaration once even if a set repeats the same recording many times. */
private fun List<JSONObject>.soundSiblings(): Map<String, JSONObject?> {
    val found = mutableMapOf<String, JSONObject?>()
    for (song in this) {
        val id = song.socialValue("id").takeIf(soundId::matches) ?: continue
        val existing = found[id]
        if (existing == null && id in found) continue
        found[id] = song.takeIf { it.visibleOnSound() && it.allowedOnSound() &&
            (existing == null || sameMusicDeclaration(existing, it)) }
    }
    return found
}

private fun MusicDocument.playlistTrack(row: JSONObject, siblings: Map<String, JSONObject?>): Clip? {
    if (!row.visibleOnSound() || !row.allowedOnSound()) return null
    val id = row.socialValue("id")
    val supplied = siblings[id]
    if (supplied == null && id in siblings) return null
    val url = row.socialValue("permalink_url").ifEmpty { supplied.socialValue("permalink_url") }
    val target = link.resolve(url)?.takeIf { it.site == MusicSite.SOUND && !it.collection && !it.short }
        ?: return null
    if (!target.soundPermalink(url) || !target.ownsSound(row) || supplied != null &&
        (!target.soundPermalink(supplied.socialValue("permalink_url")) || !target.ownsSound(supplied))) return null
    val name = row.socialValue("title").ifEmpty { supplied.socialValue("title") }.musicText().ifBlank { return null }
    if (supplied != null && supplied.socialValue("title").musicText().let { it.isNotBlank() && it != name }) return null
    val author = row.soundAuthor().ifEmpty { supplied?.soundAuthor().orEmpty() }.ifEmpty { target.owner }
    val cover = row.soundCover().ifEmpty { supplied?.soundCover().orEmpty() }
    val seconds = row.soundSeconds().takeIf { it > 0 } ?: supplied?.soundSeconds() ?: 0
    return Clip(target.url, name, author, cover, seconds, views = row.optLong("playback_count"))
}

/** A structured set is usable only when the set itself has an exact
 * permalink. Never derive tracks from free-standing recommendations. */
private fun MusicDocument.schemaPlaylist(album: JSONObject): MusicAlbum? {
    val title = album.socialValue("name").musicText().ifBlank { return null }
    val data = album.opt("track") ?: album.opt("itemListElement") ?: return null
    val group = (data as? JSONObject)?.takeIf { it.schemaType("ItemList") }
    group?.checkSoundAccess(collection = true)
    if (group != null && link.schemaOwner(group) == false) return null
    val rows = group?.optJSONArray("itemListElement") ?: (data as? JSONArray)
        ?: if (data is JSONObject && group == null) JSONArray().put(data) else return null
    if (rows.length() !in 1..5000) return null
    val total = group?.optInt("numberOfItems")?.takeIf { it > 0 }
        ?: album.optInt("numTracks").takeIf { it > 0 } ?: rows.length()
    if (total !in rows.length()..5000) return null
    val positions = mutableSetOf<Int>()
    val tracks = MutableList<Clip?>(total) { null }
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        val position = if (row.has("position")) row.optInt("position") else index + 1
        if (position !in 1..total || !positions.add(position)) return null
        val item = if (row.schemaType("ListItem")) row.optJSONObject("item") ?: continue else row
        if (!item.schemaType("MusicRecording") || !row.allowedOnSound() || !item.allowedOnSound()) continue
        val raw = item.socialValue("url", "@id")
        val song = link.resolve(raw)?.takeIf { it.site == MusicSite.SOUND && !it.collection && !it.short } ?: continue
        if (song.schemaOwner(item) != true || row !== item && song.schemaOwner(row) == false) continue
        val name = item.socialValue("name").musicText().takeIf(String::isNotEmpty) ?: continue
        tracks[position - 1] = Clip(song.url, name, artistLabel(item.opt("byArtist")).ifBlank { song.owner },
            link.site.asset(item.socialValue("image")).orEmpty(), item.socialSeconds("duration"))
    }
    if (tracks.none { it != null }) return null
    return MusicAlbum(title, artistLabel(album.opt("byArtist")).ifBlank { link.owner },
        album.socialValue("description").musicText(3000), link.site.asset(album.socialValue("image")).orEmpty(), tracks)
}

internal fun MusicDocument.soundPlaylist(): MusicAlbum? {
    val records = soundRecords() ?: return null
    val structured = soundSchema() ?: return null
    val playlist = records.selected ?: return structured.item?.let { schemaPlaylist(it) }
    if (!playlist.visibleOnSound()) return null
    val title = playlist.text("title").musicText().ifBlank { return null }
    val tracks = playlist.optJSONArray("tracks") ?: return null
    if (tracks.length() !in 1..5000) return null
    val siblings = records.tracks.soundSiblings()
    val items = List(tracks.length()) { i ->
        tracks.optJSONObject(i)?.let { playlistTrack(it, siblings) }
    }
    if (items.none { it != null }) return null
    return MusicAlbum(title, playlist.soundAuthor().ifBlank { link.owner },
        playlist.text("description").musicText(3000), playlist.soundCover(), items)
}

/** The server's no-script search list is ordered and limited. Other lists
 * on the page contain navigation links or recommendations, not search hits.
 */
internal fun publicSoundResults(page: Document, index: Int, size: Int): List<Clip>? {
    val nav = page.selectFirst("noscript ul a[href=/search/sounds]") ?: return null
    val navigation = nav.closest("ul") ?: return null
    val results = navigation.nextElementSibling()
    if (results == null) {
        // A zero-hit document omits the results list but keeps all four
        // public destinations. Unknown or partial markup is not a result.
        val links = navigation.select("a[href]").map { it.attr("href") }
        return if (links == listOf("/search", "/search/sounds", "/search/sets", "/search/people"))
            emptyList() else null
    }
    if (results.normalName() != "ul") return null
    val seen = mutableSetOf<String>()
    val rows = mutableListOf<Clip>()
    for (item in results.children().take(250)) {
        if (item.normalName() != "li") continue
        val heading = item.children().firstOrNull { it.normalName() == "h2" } ?: continue
        val anchor = heading.children().singleOrNull { it.normalName() == "a" } ?: continue
        val url = anchor.attr("href")
        val source = if (url.startsWith('/') && !url.startsWith("//")) "https://soundcloud.com$url" else url
        val link = musicPageLink(source)?.takeIf { it.site == MusicSite.SOUND && !it.collection && !it.short }
            ?: continue
        val title = anchor.text().musicText().takeIf { it.isNotEmpty() } ?: continue
        if (seen.add(link.url)) rows.add(Clip(link.url, title, link.owner))
    }
    return rows.drop(index * size).take(size)
}
