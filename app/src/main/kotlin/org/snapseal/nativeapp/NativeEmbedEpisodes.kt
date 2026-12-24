package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val jkaEpisode = Regex("""/[a-z0-9_-]{1,200}/[0-9]{1,8}/?""", RegexOption.IGNORE_CASE)
private val flvEpisode = Regex("""/ver/(?:[0-9]{1,12}/[a-z0-9_-]{1,200}|[a-z0-9_-]{1,200}(?:\.html|[0-9]))/?""",
    RegexOption.IGNORE_CASE)
private val ytEpisode = Regex("""/ver/[a-z0-9_-]{1,200}/?""", RegexOption.IGNORE_CASE)
private val jkaFirst = Regex("""^(?:(?:var|let|const)\s+video\s*=\s*\[\s*]\s*;\s*)?video\s*\[\s*0\s*]\s*=\s*""")
private val flvVideos = Regex("""^(?:var|let|const)\s+videos\s*=\s*""")
private val fileArticle = Regex("""/[a-z0-9]{1,50}/([a-z0-9-]{3,200})\.html/?""")
private val directTitle = Regex("""(.+?)(?:-full-[a-z]+-download(?:-[a-z0-9-]+)?)?""")
private val scriptKinds = setOf("", "application/javascript", "text/javascript")
private val selected = ".active,[aria-selected=true],[aria-current=page],[data-selected=true]"
private val mirrorButton = Regex("""javascript:dr\.mirrorPlay\(\s*([0-9]{1,4})\s*\)\s*;?""")
private val mirrorChoice = Regex(
    """if\s*\(\s*mirror\s*={2,3}\s*([0-9]{1,4})\s*\)\s*\{\s*dr\.mirrorPlayer\(\s*(["'])""" +
        """([^"'\\<>{}\s]{1,2048})\2\s*\)\s*;?\s*\}\s*"""
)

internal data class ManualLink(val button: Element, val raw: String)
internal enum class EpisodeSite { ANIME_FLV, JK_ANIME, ANIME_YT }

internal fun EmbedArticle.episodeSite(): EpisodeSite? {
    val path = URI(url).path
    return when (domain) {
        "animeflv.net", "animeflv.one" -> EpisodeSite.ANIME_FLV.takeIf { flvEpisode.matches(path) }
        "jkanime.net" -> EpisodeSite.JK_ANIME.takeIf { jkaEpisode.matches(path) }
        "animeyt.tv" -> EpisodeSite.ANIME_YT.takeIf { ytEpisode.matches(path) }
        else -> null
    }
}

internal fun PageAccess.manualControl(tag: Element) =
    tag.closest("form,template,.ml-item,[disabled],[aria-disabled=true]") == null && belongs(tag)

/** A complete quoted string, never a concatenation or a call. Only quote and slash
 * escapes are needed to represent the HTML of a public player. */
private fun firstFrame(value: String): String? {
    val quote = value.firstOrNull() ?: return null
    if (value.length !in 3..8192 || quote !in "'\"" || value.last() != quote) return null
    val html = StringBuilder()
    var escaped = false
    for (i in 1 until value.lastIndex) {
        val c = value[i]
        when {
            escaped -> {
                if (c != quote && c != '/' && c != '\\') return null
                html.append(c)
                escaped = false
            }
            c == '\\' -> escaped = true
            c == quote -> return null
            else -> html.append(c)
        }
    }
    if (escaped) return null
    val body = Jsoup.parseBodyFragment(html.toString()).body()
    val frame = body.children().singleOrNull() ?: return null
    if (frame.normalName() != "iframe" || body.ownText().isNotBlank() || frame.hasAttr("srcdoc") ||
        frame.attributes().any { it.key.startsWith("on", ignoreCase = true) } || hiddenMediaElement(frame)) return null
    return frame.attr("src").trim().takeIf { it.isNotBlank() }
}

/** Require one JSON value with no trailing expressions. */
private fun declaration(value: String): Any? {
    if (value.length !in 2..64_000 || value.first() !in "[{") return null
    var quoted = false
    var escaped = false
    var depth = 0
    for ((i, c) in value.withIndex()) {
        if (quoted) {
            if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
        } else when (c) {
            '"' -> quoted = true
            '[', '{' -> if (++depth > 16) return null
            ']', '}' -> if (--depth == 0 && i != value.lastIndex) return null
            '/', '\'', '(', ')', ';', '$', '\u0060' -> return null
        }
    }
    return if (!quoted && depth == 0) socialJson(value) else null
}

private fun Element.listedSources(): List<ManualLink> {
    val raw = attr("data-dwn").trim()
    if (!raw.startsWith("[")) return listOf(ManualLink(this, raw))
    val array = declaration(raw) as? JSONArray ?: return emptyList()
    if (array.length() !in 1..16) return emptyList()
    return (0 until array.length()).map { index ->
        ManualLink(this, array.opt(index) as? String ?: return emptyList())
    }
}

private fun Element.subtitledSources(value: String): List<ManualLink> {
    val data = declaration(value) as? JSONObject ?: return emptyList()
    socialGuard(data)
    val collection = data.optJSONArray("SUB") ?: return emptyList()
    if (collection.length() !in 1..16) return emptyList()
    val providers = collection.items()
    if (providers.size != collection.length()) return emptyList()
    for (provider in providers) socialGuard(provider)
    val active = providers.filter { it.optBoolean("selected") || it.optBoolean("active") }
    return active.ifEmpty { providers }.map { ManualLink(this, it.text("code")) }
}

/** A numeric control may reference a table of literal player addresses in the
 * same page. Accept complete tables only, never executable expressions or requests. */
private fun mirrorChoices(doc: Document, access: PageAccess): Map<String, String> {
    val result = mutableMapOf<String, String>()
    for (script in doc.select("script:not([src])")) {
        if (!access.manualControl(script) ||
            script.attr("type").substringBefore(';').trim().lowercase() !in scriptKinds) continue
        val body = script.data().trim()
        if ("dr.mirrorPlayer" !in body) continue
        if (body.length > 65_536) return emptyMap()
        var index = 0
        while (index < body.length) {
            if (index > 0 && body.startsWith("else", index)) {
                index += 4
                if (body.getOrNull(index)?.isWhitespace() != true) return emptyMap()
                while (index < body.length && body[index].isWhitespace()) index++
            }
            val row = mirrorChoice.matchAt(body, index) ?: return emptyMap()
            val id = row.groupValues[1]
            if (id in result || result.size == 16) return emptyMap()
            result[id] = row.groupValues[3]
            index = row.range.last + 1
        }
    }
    return result
}

/** Null means there was no episode declaration, so normal HTML readers may run.
 * An empty list means the page named a destination that could not be verified. */
internal fun EpisodeSite.sources(doc: Document, access: PageAccess): List<ManualLink>? {
    val control = when (this) {
        EpisodeSite.ANIME_FLV -> "[data-dwn]"
        EpisodeSite.ANIME_YT -> ".ver-anime__mirror[data-link],.ver-anime__mirror[href]"
        EpisodeSite.JK_ANIME -> null
    }
    if (control != null) {
        val nodes = doc.select(control)
        if (nodes.isNotEmpty()) {
            if (nodes.size > 32) return emptyList()
            val offered = nodes.filter(access::manualControl)
            val chosen = offered.filter { it.closest(selected) != null }.ifEmpty { offered }
            val candidates = mutableListOf<ManualLink>()
            val choices by lazy(LazyThreadSafetyMode.NONE) { mirrorChoices(doc, access) }
            for (tag in chosen) {
                val items = if (this == EpisodeSite.ANIME_FLV) tag.listedSources() else {
                    val value = tag.attr("data-link").ifBlank { tag.attr("href") }.trim()
                    val id = mirrorButton.matchEntire(value)?.groupValues?.get(1)
                    val raw = if (id == null) value else choices[id] ?: return emptyList()
                    listOf(ManualLink(tag, raw))
                }
                if (items.isEmpty() || candidates.size + items.size > 16) return emptyList()
                candidates += items
            }
            return candidates
        }
    }
    if (this == EpisodeSite.ANIME_YT) return null
    val prefix = if (this == EpisodeSite.JK_ANIME) jkaFirst else flvVideos
    var found: List<ManualLink>? = null
    for (script in doc.select("script:not([src])").take(40)) {
        if (!access.manualControl(script) || script.attr("type").substringBefore(';').trim().lowercase() !in scriptKinds) continue
        val text = script.data().trim()
        if (text.length !in 10..65_536) continue
        val start = prefix.find(text) ?: continue
        if (found != null) return emptyList()
        val value = text.substring(start.range.last + 1).removeSuffix(";").trim()
        found = if (this == EpisodeSite.JK_ANIME) {
            listOf(ManualLink(script, firstFrame(value) ?: return emptyList()))
        } else script.subtitledSources(value)
    }
    return found
}

internal fun EmbedArticle.filmywapTitle() = if (domain == "filmywap.com")
    fileArticle.matchEntire(URI(url).path)?.groupValues?.get(1) else null

/** A Filmywap article can explicitly name the equivalent JoyMovies document.
 * A page with another slug or different episode is unrelated. */
internal fun joyDestination(address: String, slug: String): EmbedTarget? {
    val article = embedArticle(address) ?: return null
    val uri = URI(address)
    if (article.domain != "joymovies.com" || uri.host.lowercase() !in setOf("joymovies.com", "www.joymovies.com") ||
        uri.rawQuery != null || uri.rawFragment != null || !joyPath.matches(uri.path)) return null
    val parts = uri.path.trim('/').split('/')
    val id = directTitle.matchEntire(parts[1])?.groupValues?.get(1) ?: return null
    val expected = parts.getOrNull(2)?.let { "$id-$it" } ?: id
    if (expected != slug) return null
    return EmbedTarget(EmbedService.JOY, article.key, article.url)
}
