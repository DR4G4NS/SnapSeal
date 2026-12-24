package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val cimaPath = Regex("""/(?:Episode|Video)/[^/]{1,250}\.html/?""", RegexOption.IGNORE_CASE)
internal val joyPath = Regex("""/(?:movie/[a-z0-9_-]{1,250}|episode/[a-z0-9_-]{1,250}(?:/[0-9]{1,8})?)/?""",
    RegexOption.IGNORE_CASE)
private val qualityLabel = Regex("""(?i)(?<![0-9])([1-9][0-9]{1,3})\s*p(?![a-z0-9])""")
private val variantToken = Regex("""(?i)(?<![a-z0-9])([1-9][0-9]{1,3})p(?![a-z0-9])""")
private val minuteLabel = Regex("""(?i)\bduration\s*:?\s*([1-9][0-9]{0,2})(?:\s*(?:min(?:ute)?s?|m)\b|\s*$)""")
private val mediaKinds = setOf("mp4", "m4v", "webm", "mov", "mkv", "m3u8", "mpd")
private val posterKinds = setOf("jpg", "jpeg", "png", "webp", "avif")
private val excludedPaths = Regex("""(?i)(?:^|/)(?:redirect|redirector|go|login|auth|captcha|verify|api|private|ad|ads)(?:[./]|$)""")
private val jumpQuery = Regex("""(?i)(?:^|[&;])(?:url|u|to|redirect(?:_uri)?|return|next|dest(?:ination)?|target|callback)=""")
private val selection = ".active,[aria-selected=true],[aria-current=page],[data-selected=true]"
private const val MANUAL_PLAYER = "snap_manual_player"
private val manualKey = Regex("""native-manual-[0-9a-f]{16}""")
internal fun JSONObject.manualEmbedId(): String? = text(MANUAL_PLAYER).takeIf(manualKey::matches)

internal fun JSONObject.identifyManualPlayer(id: String) {
    put(MANUAL_PLAYER, id)
    val entries = optJSONArray("entries") ?: return
    for (index in 0 until entries.length()) {
        val entry = entries.optJSONObject(index) ?: continue
        val position = entry.optInt("playlist_index").takeIf { it > 0 } ?: (index + 1)
        val sub = entry.text("id").ifBlank { position.toString() }
        entry.put("playlist_index", position).put(MANUAL_PLAYER, "native-manual-" + manifestId(id, sub))
    }
}

/** The queue stores an opaque article+player identity. Reordering qualities or removing
 * another rendition must not change the destination of a saved selection. */
private fun EmbedArticle.identity(vararg fields: String) = "native-manual-" + manifestId(domain, key, *fields)

private data class ArticleFile(val url: String, val ext: String, val height: Int) {
    fun format(): JSONObject {
        val protocol = when (ext) {
            "mpd" -> "dash"
            "m3u8" -> "m3u8_native"
            else -> "https"
        }
        return JSONObject().put("format_id", "embed-manual-$height-$ext").put("url", url)
            .put("protocol", protocol).put("ext", if (protocol == "https") ext else "mp4")
            .apply { if (height > 0) put("height", height) }
    }

    /** Normalise only explicit resolution fields. Preserve the embedding article, host,
     * path, media type and other query parameters, including a movie or episode ID. */
    fun family(): String {
        val uri = URI(url)
        val path = uri.rawPath.replace(variantToken) {
            if (height > 0 && it.groupValues[1] == height.toString()) "{height}" else it.value
        }
        val query = uri.rawQuery.orEmpty().split('&').map { field ->
            val name = field.substringBefore('=')
            val value = field.substringAfter('=', "").lowercase().removeSuffix("p")
            if (name.lowercase() in setOf("quality", "height", "res") && height > 0 &&
                value == height.toString()) "$name={height}" else field
        }.sorted().joinToString("&")
        return uri.host.lowercase() + path + "?" + query
    }
}

private fun Element.mediaHeight(url: String): Int? {
    val uri = URI(url)
    val values = mutableSetOf<Int>()
    for (name in listOf("data-quality", "data-height", "height")) {
        attr(name).trim().lowercase().removeSuffix("p").toIntOrNull()?.let { values += it }
    }
    for (label in listOf(text(), attr("title"), attr("aria-label"), uri.path)) {
        qualityLabel.findAll(label.take(500)).forEach { values += it.groupValues[1].toInt() }
    }
    for (field in uri.query.orEmpty().split('&')) {
        if (field.substringBefore('=').lowercase() in setOf("quality", "height", "res")) {
            field.substringAfter('=', "").lowercase().removeSuffix("p").toIntOrNull()?.let { values += it }
        }
    }
    if (values.isEmpty()) return 0
    return values.singleOrNull()?.takeIf { it in 90..8640 }
}

/** Read only the visible article. Neither opaque mirror IDs nor link shorteners
 * are requests to discover another page. */
internal class NativeEmbedManual(
    private val page: EmbedArticle, private val doc: Document, private val fallback: String,
    private val episode: EpisodeSite?
) {
    private val uri = URI(page.url)
    private val path = uri.path.orEmpty()
    private val cima = page.domain == "live.cima4u.tv" && cimaPath.matches(path)
    private val joy = page.domain == "joymovies.com" && joyPath.matches(path)
    private val filmywap = page.filmywapTitle()
    private val access = PageAccess(uri)
    private val selector = when {
        cima -> ".watchSectionServers .container a[data-link]"
        joy -> ".download_btn a[href]"
        filmywap != null -> "#main > .rows > .listed > a[href]"
        else -> null
    }
    private val hosts = when {
        cima -> setOf("cima4u.tv")
        joy -> setOf("joymovies.com", "bp.blogspot.com")
        episode == EpisodeSite.ANIME_FLV -> setOf("animeflv.net", "animeflv.one")
        else -> setOf(page.domain)
    }
    private val episodeLinks by lazy(LazyThreadSafetyMode.NONE) { episode?.sources(doc, access) }
    private val songLinks by lazy(LazyThreadSafetyMode.NONE) {
        if (page.domain in mp3Articles) mp3Links(doc, access) else null
    }

    fun matches(): Boolean {
        if (episode == null && selector == null && page.domain !in mp3Articles) return false
        if (songLinks != null) return true
        if (doc.selectFirst("video[src],audio[src],video source[src],audio source[src],video[data-src],audio[data-src]," +
                "source[data-src],video[data-video-src],video[data-source],audio[data-source]") != null) return false
        return if (selector == null) episodeLinks != null else doc.selectFirst(selector) != null
    }

    private fun asset(raw: String): String? {
        val relative = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (relative.path.orEmpty().split('/').any { it == "." || it == ".." }) return null
        val value = page.asset(raw) ?: return null
        val address = URI(value)
        if (address.rawPath.contains("%2f", true) || address.rawPath.contains("%5c", true) ||
            excludedPaths.containsMatchIn(address.path) || jumpQuery.containsMatchIn(address.query.orEmpty())) return null
        return value
    }

    private fun file(raw: String, extensions: Set<String>): String? {
        val address = asset(raw) ?: return null
        val source = URI(address)
        val host = source.host.lowercase()
        if (hosts.none { host == it || host.endsWith(".$it") } ||
            source.path.substringAfterLast('.', "").lowercase() !in extensions) return null
        return address
    }

    private fun fileAt(button: Element, raw: String): ArticleFile? {
        val value = file(raw, mediaKinds) ?: return null
        return ArticleFile(value, URI(value).path.substringAfterLast('.').lowercase(),
            button.mediaHeight(value) ?: return null)
    }

    private fun poster(): String {
        val image = doc.selectFirst(".movieSection .poster img")
        return listOf(doc.selectFirst("meta[property=og:image][content]")?.attr("content"),
            image?.attr("data-src"), image?.attr("src")).filterNotNull()
            .firstNotNullOfOrNull { file(it, posterKinds) }.orEmpty()
    }

    private fun title(): String {
        val heading = if (cima) doc.select(".movieSection #mpbreadcrumbs a").lastOrNull()
            else doc.selectFirst(".mvic-info h1,.mvic-info h2,main h1")
        val label = socialText(doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty()
            .ifBlank { heading?.text().orEmpty() }.ifBlank { fallback })
        if (label.isNotBlank()) return label.take(200)
        if (!joy) return page.domain
        val parts = path.trim('/').split('/')
        val name = parts[1].substringBefore("-full-").replace('-', ' ').replace('_', ' ')
        val episode = parts.getOrNull(2)?.let { " · #$it" }.orEmpty()
        return socialText(name + episode).take(200).ifBlank { page.domain }
    }

    private fun direct(files: List<ArticleFile>): EmbeddedPage {
        val heading = title()
        val info = doc.selectFirst(".mvic-info")?.text().orEmpty().take(1200)
        val minutes = if (joy) minuteLabel.find(info)?.groupValues?.get(1)?.toInt() else null
        val data = JSONObject().put("title", heading).put("webpage_url", page.url)
            .put("thumbnail", poster()).put("uploader", "").put("extractor", "NativeEmbed")
            .put("duration", (minutes ?: 0) * 60).put("formats", JSONArray(files.map { it.format() }))
        data.identifyManualPlayer(page.identity("file", files.first().family()))
        return EmbeddedPage(page, heading, emptyList(), data)
    }

    private fun marked(button: Element): Boolean {
        val marker = button.closest(selection) ?: return false
        return marker.closest(".watchSectionServers .container") != null && !marker.hasClass("container")
    }

    private fun server(buttons: List<Element>): EmbeddedPage? {
        val chosen = buttons.filter(::marked)
        val candidates = chosen.ifEmpty {
            // An explicit OK row is useful only when it contains its own public OK player URL.
            buttons.filter { it.text().trim().lowercase() in setOf("ok", "ok.ru") &&
                asset(it.attr("data-link"))?.let(::socialPost)?.site == SocialSite.OK }.ifEmpty { buttons }
        }
        return destinations(candidates.map { ManualLink(it, it.attr("data-link").trim()) })
    }

    private fun delegated(target: EmbedTarget) = EmbeddedPage(page, title(), listOf(target), null, poster(),
        page.identity(target.service.name, target.key))

    private fun destinations(candidates: List<ManualLink>): EmbeddedPage? {
        if (candidates.size !in 1..16) return null
        val players = mutableListOf<EmbedTarget>()
        val files = mutableListOf<ArticleFile>()
        for ((node, ref) in candidates) {
            val address = asset(ref) ?: return null
            val player = embedTarget(address)
            if (player != null) players += player else files += fileAt(node, ref) ?: return null
        }
        // Mirrors describe the same item. Multiple distinct active destinations are ambiguous.
        if (players.isNotEmpty() && files.isNotEmpty()) return null
        if (players.isEmpty()) {
            val unique = files.distinct()
            if (cima && unique.size != 1) return null
            return alternatives(unique)
        }
        val target = players.distinctBy { it.service to it.key }.singleOrNull() ?: return null
        return delegated(target)
    }

    private fun song(links: List<ManualLink>): EmbeddedPage? {
        val songs = links.map { (tag, raw) ->
            val url = file(raw, setOf("mp3")) ?: return null
            tag.articleAudio(url) ?: return null
        }.distinct()
        val row = songs.firstOrNull() ?: return null
        if (songs.any { it.family != row.family || it.preview != row.preview } ||
            songs.distinctBy { it.kbps }.size != songs.size || songs.distinctBy { it.url }.size != songs.size)
            return null
        val heading = title()
        val label = if (row.preview) "Vista previa · $heading" else heading
        val data = JSONObject().put("title", label).put("webpage_url", page.url).put("thumbnail", poster())
            .put("extractor", "NativeEmbed").put("snap_preview", row.preview)
            .put("formats", JSONArray(songs.sortedByDescending { it.kbps }.map { it.format() }))
        data.identifyManualPlayer(page.identity("mp3", row.family, row.preview.toString()))
        return EmbeddedPage(page, label, emptyList(), data)
    }

    fun read(): EmbeddedPage? {
        access.check(doc)
        songLinks?.let { return song(it) }
        if (selector == null) return destinations(episodeLinks.orEmpty())
        val buttons = doc.select(selector).filter(access::manualControl)
        if (buttons.size !in 1..16) return null
        if (cima) return server(buttons)
        if (filmywap != null) {
            val target = buttons.mapNotNull { node ->
                asset(node.attr("href"))?.let { joyDestination(it, filmywap) }
            }.distinctBy { it.key }.singleOrNull() ?: return null
            return delegated(target)
        }
        return alternatives(buttons.mapNotNull { fileAt(it, it.attr("href")) }.distinct())
    }

    private fun alternatives(files: List<ArticleFile>): EmbeddedPage? {
        if (files.isEmpty()) return null
        if (files.size > 1 && (files.any { it.height == 0 || it.ext in setOf("mpd", "m3u8") } ||
                files.distinctBy { it.height }.size != files.size || files.distinctBy { it.url }.size != files.size ||
                files.distinctBy { it.family() }.size != 1)) return null
        return direct(files)
    }
}
