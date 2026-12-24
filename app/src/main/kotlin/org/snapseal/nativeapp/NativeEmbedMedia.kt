package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val audioFiles = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac")
private val videos = setOf("mp4", "m4v", "webm", "mov", "mkv", "ogv", "m3u8", "mpd")
private val kinds = mapOf("video/mp4" to "mp4", "video/webm" to "webm", "audio/mpeg" to "mp3",
    "audio/mp4" to "m4a", "application/x-mpegurl" to "m3u8", "application/vnd.apple.mpegurl" to "m3u8",
    "application/dash+xml" to "mpd")
private val publisherIds = listOf("data-video-id", "data-vid", "data-videoid")
private val servicePaths = setOf(".", "..", "api", "graphql", "oauth", "accounts", "private")

/** An inner matching ID cannot override a different outer publication. */
internal fun EmbedArticle.publisherOwns(item: Element, requireId: Boolean = false): Boolean {
    if (item.unrelatedVideo()) return false
    var identified = false
    var scope: Element? = item
    while (scope != null) {
        for (name in publisherIds) if (scope.hasAttr(name)) {
            if (scope.attr(name) != key) return false
            identified = true
        }
        scope = scope.parent()
    }
    return !requireId || identified
}

/** Download controls require a named owner. A plain link in a description,
 * a script instruction or a button without download permission is not a file. */
internal fun EmbedArticle.publisherDownloads(owner: Element): List<DeclaredFile> {
    val controls = owner.select("a[download][href],a[data-download-url],button[data-download-url]")
    if (controls.size > 32) throw NativeLimit()
    if (controls.isEmpty()) return emptyList()
    val access = PageAccess(URI(url))
    return controls.mapNotNull { item ->
        if (!publisherOwns(item, requireId = true) || !access.belongs(item) ||
            item.closest("form,[data-live=true],[data-live=1]") != null) return@mapNotNull null
        item.checkPressControls()
        val link = item.normalName() == "a" && item.hasAttr("download") && item.attr("href").isNotBlank()
        if (item.hasAttr("onclick") || item.hasAttr("formaction") || item.hasAttr("form") ||
            !link && !item.authorizesDownload()) return@mapNotNull null
        val values = listOf("href", "data-download-url").map { item.attr(it).trim() }
            .filter { it.isNotEmpty() && it != "#" }.distinct()
        val location = values.singleOrNull() ?: return@mapNotNull null
        val mime = if (item.normalName() == "a") item.attr("type") else item.attr("data-type")
        DeclaredFile(location, mime, height = item.sourceHeight())
    }
}

internal fun EmbedArticle.asset(raw: String): String? {
    if (raw.isBlank() || raw.length > 8192 || raw.contains('\\')) return null
    val absolute = runCatching { URI(url).resolve(raw.trim()).toString() }.getOrNull() ?: return null
    val safe = screenAsset(absolute) ?: return null
    val resource = URI(safe)
    if (domain == "animeyt.tv" && (resource.host.equals("api.animeyt.tv", true) ||
            resource.host.endsWith(".api.animeyt.tv", true))) return null
    if (resource.port !in listOf(-1, 443) || resource.rawFragment != null || privateEmbedQuery(resource) ||
        resource.path.isNullOrBlank() || NativeMature.name(resource.host) != null || safe == url) return null
    return safe
}

/** The declared protocol and path must agree even if a metadata record
 * supplies a MIME type. Regional pages use only their own HTTPS hosts. */
internal fun EmbedArticle.publisherFormat(file: DeclaredFile, ownHost: Boolean): JSONObject? {
    // Inspect the path before URI.resolve can remove a parent segment.
    if (file.url.length > 8192) return null
    val path = runCatching { URI(file.url.trim()).path }.getOrNull() ?: return null
    if (path.split('/').any { it.lowercase() in servicePaths }) return null
    val address = asset(file.url) ?: return null
    val uri = URI(address)
    if (!publicVideoPath(uri)) return null
    val host = uri.host.lowercase()
    if (host.split('.').any { it in servicePaths }) return null
    if (ownHost && host != domain && !host.endsWith(".$domain")) return null
    val extension = uri.path.substringAfterLast('.', "").lowercase()
    val mime = file.type.substringBefore(';').trim().lowercase()
    val protocol = when (extension) {
        "m3u8" -> {
            if (mime !in setOf("", "application/x-mpegurl", "application/vnd.apple.mpegurl")) return null
            "m3u8_native"
        }
        "mpd" -> {
            if (mime !in setOf("", "application/dash+xml")) return null
            "dash"
        }
        "mp4", "m4v", "webm" -> {
            if (mime !in setOf("", "video/$extension", "application/octet-stream") &&
                !(extension == "m4v" && mime == "video/mp4")) return null
            "https"
        }
        else -> return null
    }
    val publication = if (domain == "vidio.com") "vidio" else "regional"
    val format = JSONObject().put("url", address).put("protocol", protocol)
        .put("format_id", "$publication-" + manifestId(key, address))
        .put("ext", if (protocol == "https") extension else "mp4")
    if (file.height in 1..16_384) format.put("height", file.height)
    if (file.width in 1..16_384) format.put("width", file.width)
    if (file.size in 1..100_000_000_000L && protocol == "https") format.put("filesize", file.size)
    return format
}

internal fun Element.sourceHeight(): Int {
    for (key in listOf("res", "data-quality", "label", "data-height", "data-res", "size", "height")) {
        if (key == "height" && normalName() != "source") continue
        val height = attr(key).trim().lowercase().removeSuffix("p").toIntOrNull()
        if (height != null && height in 90..8640) return height
    }
    return 0
}

private fun Element?.sharedSeconds(): Int {
    if (this == null || closest("form") != null) return 0
    val numeric = attr("value").trim()
    val value = numeric.ifBlank { text().trim() }
    if (value.length !in 1..12 || value.any { it !in '0'..'9' && it != ':' }) return 0
    // Hidden numeric fields on the file page express milliseconds. Rendered
    // text uses a clock or whole seconds. Never assign the full length to a sample.
    if (numeric.isNotBlank() && ':' !in numeric)
        return numeric.toLongOrNull()?.takeIf { it in 1_000L..604_800_999L }?.div(1000)?.toInt() ?: 0
    val parts = value.split(':')
    if (parts.size !in 1..3) return 0
    var result = 0L
    for ((index, field) in parts.withIndex()) {
        val n = field.toIntOrNull() ?: return 0
        if (n > 604800 || index > 0 && n > 59) return 0
        result = result * 60 + n
    }
    return result.takeIf { it in 1..604800 }?.toInt() ?: 0
}

private fun EmbedArticle.sharedAsset(raw: String, suffixes: Set<String>): String? {
    val link = asset(raw) ?: return null
    val uri = URI(link)
    val host = uri.host.lowercase()
    if (host != "4shared.com" && !host.endsWith(".4shared.com")) return null
    return link.takeIf { uri.path.substringAfterLast('.', "").lowercase() in suffixes }
}

/** Bind 4shared's sample to the exact advertised audio URL, even when it is also a visible source. */
private fun EmbedArticle.sharedPreview(doc: Document): String? {
    if (domain != "4shared.com") return null
    val tag = doc.selectFirst(".jsD1PreviewUrl") ?: return null
    if (tag.closest("form") != null || tag.attr("type").equals("password", true)) return null
    return sharedAsset(tag.attr("value").ifBlank { tag.text() }, audioFiles)
}

private fun Document.sharedName(): String {
    val track = selectFirst("#d1_trackNameLabel")?.text().orEmpty()
    if (track.isNotBlank()) return track
    val label = selectFirst(".fileName")?.text()?.trim().orEmpty()
    return if (label.endsWith(".avi", true)) label.dropLast(4).trim() else label
}

private fun EmbedArticle.prepareMedia(doc: Document, preview: String?) {
    if (domain == "4shared.com" && doc.selectFirst("#html5Player video,#html5Player audio") != null) {
        doc.select("video,audio").filter { it.closest("#html5Player") == null }.forEach { it.remove() }
    }
    for (tag in doc.select("video,audio,video source,audio source").take(32)) {
        if (tag.attr("src").isNotBlank()) continue
        val url = listOf("data-src", "data-video-src", "data-source").firstNotNullOfOrNull {
            asset(tag.attr(it))
        } ?: continue
        tag.attr("src", url)
    }
    if (doc.selectFirst("video[src],audio[src],video source[src],audio source[src]") != null) return
    if (domain == "4shared.com") {
        if (preview != null) doc.body().appendElement("audio").attr("src", preview)
    } else if (domain in manualArticleHosts) {
        val access = PageAccess(URI(url))
        val links = doc.select("a[download][href],.download_btn a[href],a[data-dwn]").take(24)
            .filter(access::manualControl)
            .mapNotNull { asset(it.attr("href").ifBlank { it.attr("data-dwn") }) }
            .filter { mediaUrl(it) != null }.distinct()
        val target = links.singleOrNull() ?: return
        doc.body().appendElement(if (audioUrl(target)) "audio" else "video").attr("src", target)
    }
}

/** Reuse PageMedia on the already checked document, never on another connection. Group alternate
 * sources within one element and preserve the order of distinct, explicitly visible players. */
internal fun EmbedArticle.declaredMedia(doc: Document, title: String): JSONObject? {
    val preview = sharedPreview(doc)
    prepareMedia(doc, preview)
    val nodes = doc.select("video,audio")
    val tags = doc.select("video[src],audio[src],video source[src],audio source[src]")
    val items = PageMedia.parse(doc.outerHtml(), url)
    val groups = linkedMapOf<Int, JSONObject>()
    val shared = domain == "4shared.com"
    val named = if (shared) doc.sharedName() else ""
    val length = if (shared) doc.selectFirst(".jsD1Duration").sharedSeconds() else 0
    val cover = if (shared) doc.selectFirst("#d1_smallCoverImg[data-default-bg]")?.let {
        sharedAsset(it.attr("data-default-bg"), setOf("jpeg", "jpg", "webp", "png", "avif"))
    } else null
    val direct = items.filter { it.key.startsWith("element-") }.ifEmpty { items }
    if (direct.firstOrNull()?.wix?.isNotEmpty() == true) {
        val players = direct.filter { it.wix.isNotEmpty() }
        if (players.size == 1) return players.single().wixMetadata(url)
        val entries = players.mapIndexed { index, source -> index + 1 to source.wixMetadata(url) }.toMap()
        return embedAlbum(url, title, players.size, entries)
    }
    for (item in direct) {
        if (item.wix.isNotEmpty()) continue
        val link = asset(item.url) ?: continue
        val tag = item.key.removePrefix("element-").toIntOrNull()?.let { tags.getOrNull(it) }
        val type = tag?.attr("type").orEmpty().substringBefore(';').trim().lowercase()
        val suffix = URI(link).path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val ext = suffix.ifEmpty { kinds[type] ?: "" }
        if (ext !in videos && ext !in audioFiles || type in kinds && kinds[type] != ext && ext != "m4v") continue
        val node = tag?.closest("video,audio")
        val index = if (node != null) nodes.indexOf(node) + 1 else 1
        val protocol = when (ext) {
            "mpd" -> "dash"
            "m3u8" -> "m3u8_native"
            else -> "https"
        }
        val height = tag?.sourceHeight() ?: item.height
        val sample = preview == link
        val existing = groups[index]
        if (existing != null && existing.optBoolean("snap_preview") != sample) continue
        val formats = groups.getOrPut(index) {
            val label = socialText(named.ifBlank { item.title }.ifBlank { title }).ifBlank { domain }
            JSONObject().put("title", if (sample) "Vista previa · $label" else label)
                .put("webpage_url", url)
                .put("duration", if (sample) 0 else length.takeIf { it > 0 } ?: item.seconds)
                .put("uploader", socialText(item.author)).put("thumbnail", cover ?: asset(item.image).orEmpty())
                .put("extractor", "NativeEmbed").put("formats", JSONArray())
                .apply { if (sample) put("snap_preview", true) }
        }.getJSONArray("formats")
        val row = JSONObject().put("url", link).put("protocol", protocol)
            .put("ext", if (protocol == "https") ext else "mp4")
            .put("format_id", "embed-" + item.key)
        if (height > 0) row.put("height", height)
        if (ext in audioFiles) row.put("vcodec", "none")
        formats.put(row)
    }
    if (groups.size <= 1) return groups.values.singleOrNull()
    return embedAlbum(url, title, nodes.size, groups)
}

internal fun embedAlbum(page: String, title: String, count: Int, entries: Map<Int, JSONObject>): JSONObject? {
    if (count !in 1..100 || entries.isEmpty()) return null
    val rows = JSONArray()
    for ((index, data) in entries) rows.put(data.put("playlist_index", index).put("webpage_url", page))
    return JSONObject().put("title", title).put("_type", "multi_video")
        .put("webpage_url", page).put("extractor", "NativeEmbed")
        .put("playlist_count", count).put("entries", rows)
}
