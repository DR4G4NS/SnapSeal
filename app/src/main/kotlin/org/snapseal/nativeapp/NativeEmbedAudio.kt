package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

// The reference catalog names these sites. A working route still requires the
// selected article itself to declare its downloadable MP3 variants in HTML.
internal val mp3Articles = setOf("djpunjab.com", "atozmp3.co", "freshmaza.info", "wapking.com")

private val rateLabel = Regex("""(?i)(?:(?<![a-z0-9])|(?<=%20))([1-9][0-9]{1,2})(?:\s|%20)*k(?:bps|bit/s|b/s)(?![a-z0-9])""")
private val rateValue = Regex("""(?i)([1-9][0-9]{1,2})(?:\s*kbps)?""")
private val rateFields = setOf("bitrate", "abr", "kbps", "quality")
private val sampleLabel = Regex("""(?i)(?:^|[/\s_.-])(?:preview|sample|teaser)(?:[/\s_.-]|$)""")
private fun Element.labels() = listOf(text(), attr("title"), attr("aria-label")).joinToString(" ").take(600)

/** A null result leaves single unlabelled public links to the normal document
 * reader. Once explicit quality controls have been found, fail closed on ambiguity. */
internal fun mp3Links(doc: Document, access: PageAccess): List<ManualLink>? {
    val controls = doc.select("a[href*=.mp3],a[data-dwn*=.mp3]")
        .filter(access::manualControl)
    val links = mutableListOf<ManualLink>()
    for (tag in controls.take(33)) {
        val raw = tag.attr("href").ifBlank { tag.attr("data-dwn") }.trim()
        if (raw.length !in 1..2048) continue
        val uri = runCatching { URI(raw) }.getOrNull() ?: continue
        if (!uri.path.orEmpty().endsWith(".mp3", true)) continue
        if (!tag.hasAttr("data-bitrate") && !rateLabel.containsMatchIn(tag.labels()) &&
            !rateLabel.containsMatchIn(uri.rawPath) &&
            uri.rawQuery.orEmpty().split('&').none { it.substringBefore('=').lowercase() in rateFields }) continue
        links += ManualLink(tag, raw)
    }
    if (links.isEmpty()) return null
    return if (controls.size > 32 || links.size > 16 || links.size != controls.size) emptyList() else links
}

internal data class ArticleAudio(val family: String, val url: String, val kbps: Int, val preview: Boolean) {
    fun format() = JSONObject().put("url", url).put("format_id", "embed-mp3-$kbps")
        .put("ext", "mp3").put("protocol", "https").put("vcodec", "none").put("abr", kbps)
}

/** Replace bitrate fields only. Artist IDs, filenames, unrelated numbers and
 * all other query parameters remain part of the track's stable identity. */
internal fun Element.articleAudio(url: String): ArticleAudio? {
    val uri = URI(url)
    val rates = mutableSetOf<Int>()
    val labels = labels()
    rateLabel.findAll(labels).forEach { rates += it.groupValues[1].toInt() }
    if (hasAttr("data-bitrate")) {
        rates += rateValue.matchEntire(attr("data-bitrate").trim())?.groupValues?.get(1)?.toInt() ?: return null
    }
    val path = rateLabel.replace(uri.rawPath) {
        rates += it.groupValues[1].toInt()
        "{kbps}"
    }
    val query = uri.rawQuery.orEmpty().split('&').map { field ->
        val key = field.substringBefore('=')
        if (key.lowercase() !in rateFields) return@map field
        val value = rateValue.matchEntire(field.substringAfter('=', "")) ?: return null
        rates += value.groupValues[1].toInt()
        "$key={kbps}"
    }.sorted().joinToString("&")
    val rate = rates.singleOrNull()?.takeIf { it in 8..320 } ?: return null
    val sample = sampleLabel.containsMatchIn(labels) || sampleLabel.containsMatchIn(uri.path)
    return ArticleAudio(uri.host.lowercase() + path + "?" + query, url, rate, sample)
}
