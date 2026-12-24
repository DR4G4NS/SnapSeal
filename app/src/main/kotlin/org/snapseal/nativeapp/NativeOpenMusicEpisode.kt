package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Establish the episode before considering a file. A podcast series, the
 * next episode and recommendation cards cannot establish this identity. */
internal data class AnghamiEpisode(
    val item: JSONObject?, val title: String, val author: String, val allowFiles: Boolean
)

internal fun OpenMusicLink.episodeReference(value: String): Boolean {
    if (value.isBlank() || value.length > 2048 || value.startsWith("//") || value.startsWith('#')) return false
    val raw = if (value.startsWith('/')) "https://" + URI(url).host + value else value
    return identifies(NativeOpenMusic.link(raw))
}

internal fun JSONObject.episodeType(): String? = listOf("PodcastEpisode", "AudioObject", "VideoObject")
    .firstOrNull { schemaType(it) }

private fun JSONObject.reference(key: String): String {
    val value = optJSONObject(key)
    return if (value == null) socialValue(key) else value.socialValue("@id", "url")
}

/** Null means there is no independent episode reference, e.g. an AudioObject
 * nested immediately under the chosen episode. False is a contradiction. */
internal fun OpenMusicLink.matchesEpisode(item: JSONObject): Boolean? {
    var found = false
    for (key in listOf("url", "@id", "mainEntityOfPage")) {
        val field = item.reference(key)
        if (field.isEmpty() || field.startsWith('#')) continue
        if (field == item.text("contentUrl") && mediaUrl(field) != null) continue
        if (!episodeReference(field)) return false
        found = true
    }
    for (key in listOf("episodeId", "episode_id")) {
        if (!item.has(key) || item.isNull(key)) continue
        if (item.socialValue(key) != id) return false
        found = true
    }
    val identifier = item.optJSONObject("identifier")
    val number = identifier?.socialValue("value") ?: item.socialValue("identifier")
    if (number.isNotEmpty() && identifier?.socialValue("propertyID")?.lowercase() !in setOf("guid", "rss:guid")) {
        if (number.all(Char::isDigit)) {
            if (number != id) return false
            found = true
        } else if (number.startsWith("https://")) {
            if (!episodeReference(number)) return false
            found = true
        }
    }
    return true.takeIf { found }
}

internal fun Element.episodeArea(): Boolean = !hiddenMediaElement(this) &&
    closest("aside,nav,footer,template,blockquote,[inert],[data-ad],[data-related],[data-recommendations]," +
        ".related,.suggestions,.recommendations,.recommended,.up-next,.next-episode") == null

internal fun OpenMusicLink.episodeOwner(element: Element): Boolean {
    if (!element.episodeArea()) return false
    val owner = element.closest("[data-episode-id],[data-video-id],[data-song-id]") ?: return false
    return owner.attr("data-episode-id") == id && owner.parents().none { parent ->
        parent.hasAttr("data-episode-id") && parent.attr("data-episode-id") != id
    }
}

internal fun OpenMusicLink.episodeDownloadAction(action: JSONObject): Boolean {
    val status = action.socialValue("actionStatus").substringAfterLast('/')
    if (status.isNotEmpty() && status != "PotentialActionStatus") return false
    when (val subject = action.opt("object")) {
        is JSONObject -> {
            if (matchesEpisode(subject) != true) return false
            subject.guardPublication()
        }
        is String -> if (!episodeReference(subject)) return false
        null, JSONObject.NULL -> Unit
        else -> return false
    }
    val target = action.optJSONObject("target") ?: return action.opt("target") is String
    target.guardPublication()
    if (target.has("@type") && !target.schemaType("EntryPoint")) return false
    if (target.has("url") && target.has("urlTemplate") && target.text("url") != target.text("urlTemplate"))
        return false
    return !anghamiSampleMarker.containsMatchIn(target.socialValue("name")) && !target.anghamiSample()
}

private class EpisodeRecords(private val origin: OpenMusicLink) {
    private var remaining = 180
    private val exact = mutableListOf<JSONObject>()
    var conflict = false
        private set

    fun collect(node: Any?, page: JSONObject? = null, depth: Int = 0) {
        if (--remaining < 0 || depth > 7) throw NativeLimit()
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i), page, depth + 1)
            is JSONObject -> {
                if (node.episodeType() != null) {
                    val matches = origin.matchesEpisode(node)
                    val parent = page?.let { origin.matchesEpisode(it) }
                    if (matches == false || parent == false) {
                        conflict = true
                        return
                    }
                    if (matches != true && parent != true) return
                    page?.guardPublication()
                    node.guardPublication()
                    node.optJSONObject("partOfSeries")?.guardPublication()
                    exact.add(node)
                    return
                }
                if (node.has("@graph")) collect(node.opt("@graph"), page, depth + 1)
                if (node.has("mainEntity") && (!node.has("@type") || node.schemaType("WebPage")))
                    collect(node.opt("mainEntity"), node, depth + 1)
            }
        }
    }

    fun selected(): JSONObject? {
        val items = exact.distinctBy { it.toString() }
        if (items.size > 1) conflict = true
        return items.singleOrNull()
    }
}

private fun Document.heading(): Pair<String, String> {
    val title = title().substringBefore('|').musicLabel()
    val heading = select("h1").filter(Element::episodeArea).singleOrNull() ?: return "" to ""
    val label = heading.text().musicLabel()
    if (label.isEmpty()) return "" to ""
    val prefix = label.removeSuffix("...").removeSuffix("…").trim()
    val name = if (prefix.length >= 8 && title.startsWith(prefix, true) &&
        (prefix != label || title.equals(label, true))) title else label
    // Only a credited artist following the heading and before the next
    // section may fill this field. Ignore every author in "Up next".
    val credit = linkedSetOf<String>()
    var started = false
    for (el in select("h1,h2,h3,a[href]")) {
        if (el === heading) {
            started = true
            continue
        }
        if (!started || !el.episodeArea()) continue
        if (el.normalName() != "a") break
        val link = NativeOpenMusic.link(el.absUrl("href")) ?: continue
        if (link.service != OpenMusicService.ANGHAMI || link.kind != "artist") continue
        el.text().musicLabel().takeIf(String::isNotBlank)?.let(credit::add)
    }
    return name to credit.singleOrNull().orEmpty()
}

internal fun OpenMusicLink.episode(doc: Document, canonical: Boolean): AnghamiEpisode? {
    if (service != OpenMusicService.ANGHAMI || kind != "episode") return null
    val records = EpisodeRecords(this)
    val scripts = doc.select("script[type=application/ld+json]:not([src])").filter(Element::episodeArea)
    if (scripts.size > 12) throw NativeLimit()
    for (script in scripts) {
        val raw = script.data().trim()
        if (raw.length !in 2..400_000 || musicStructureEnd(raw, 0) != raw.length) continue
        records.collect(socialJson(raw))
    }
    val record = records.selected()
    val scopes = doc.select("[data-episode-id]").filter(Element::episodeArea)
    val owner = scopes.filter { episodeOwner(it) }
    if (!canonical && record == null && owner.isEmpty()) return null
    for (node in owner) {
        if (node.restrictedBroadcast() || node.parents().any { it.restrictedBroadcast() } ||
            node.closest("[data-subscription-required=true],[data-premium=true]") != null) throw ProtectedMedia()
    }
    val other = record == null && (records.conflict || scopes.isNotEmpty() && owner.isEmpty())
    val (heading, credit) = if (other) "" to "" else doc.heading()
    val exclusive = doc.select("[data-exclusive=true],.exclusive,span,small").any {
        it.episodeArea() && (it.attr("data-exclusive") == "true" || it.ownText().trim().equals("Exclusive", true))
    }
    val artist = artistLabel(record?.opt("publisher")).ifBlank {
        artistLabel(record?.optJSONObject("partOfSeries")?.opt("author"))
    }.ifBlank { credit }
    return AnghamiEpisode(record, heading, artist, !exclusive && !other &&
        (record != null || owner.isNotEmpty()) && !records.conflict)
}
