package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** A page can describe other videos as well. Match the selected publication before using its data. */
private val videoObjectTypes = setOf("VideoObject", "https://schema.org/VideoObject", "http://schema.org/VideoObject")
private val fields = setOf("contentUrl", "encodingFormat", "width", "height", "name", "duration",
    "url", "mainEntityOfPage", "identifier", "isAccessibleForFree")
private val wordSeparator = Regex("""\s+""")

internal fun JSONObject.matureVideoType(): Boolean {
    val declared = opt("@type")
    if (declared is JSONArray) {
        return (0 until minOf(12, declared.length())).any { declared.optString(it) in videoObjectTypes }
    }
    return declared is String && declared in videoObjectTypes
}

private fun Element.scalar(): String = when (normalName()) {
    "link", "a" -> attr("href")
    "video", "source" -> attr("src")
    "time" -> attr("datetime")
    "data" -> attr("value")
    else -> attr("content").ifBlank { ownText() }
}.trim()

private fun Element.videoScope() = hasAttr("itemscope") && hasAttr("itemtype") &&
    attr("itemtype").split(wordSeparator).any(videoObjectTypes::contains)

/** Restrict microdata to a single scope. Never resolve itemref, posters, frames or markup outside it. */
private fun Element.videoRecord(): JSONObject? {
    if (hasAttr("itemref")) return null
    val record = JSONObject().put("@type", "VideoObject")
    if (hasAttr("itemid")) record.put("@id", attr("itemid"))
    val declared = select("[itemprop]")
    if (declared.size > 80) return null
    var conflict = false
    for (tag in declared) {
        if (tag === this || tag.closest("[itemscope]") !== this || !tag.matureContent()) continue
        val value = tag.scalar()
        if (value.isBlank() || value.length > 8192) continue
        for (key in tag.attr("itemprop").split(wordSeparator)) {
            if (key !in fields) continue
            if (key == "isAccessibleForFree" && value.lowercase() in setOf("false", "no", "0"))
                throw ProtectedMedia()
            if (record.has(key) && record.optString(key) != value) conflict = true
            record.put(key, value)
        }
    }
    return record.takeUnless { conflict }
}

internal fun matureMicrodata(doc: Document): List<JSONObject> {
    val scopes = doc.select("[itemscope][itemtype]").asSequence().filter {
        it.videoScope() && it.matureContent()
    }.take(25).toList()
    if (scopes.size > 24) return emptyList()
    return scopes.mapNotNull { it.videoRecord()?.takeIf { row -> row.has("contentUrl") } }
}

/** An HTML player cannot reintroduce a source that was rejected as belonging
 * to another VideoObject. Each album child may have its own local video ID. */
internal fun MaturePost.playerIdentity(tag: Element): Boolean? {
    val album = site == "Erome" && page.path.startsWith("/a/")
    var current: Element? = tag
    var confirmed = false
    while (current != null) {
        val claimed = current.attr(if (album) "data-album-id" else "data-video-id").trim()
        if (claimed.isNotBlank() && claimed != id &&
            !(site == "XHamster" && id.endsWith("-$claimed"))) return false
        if (claimed.isNotBlank()) confirmed = true
        if (current.videoScope()) {
            val record = current.videoRecord() ?: return false
            when (entityMatch(record)) {
                false -> return false
                true -> confirmed = true
                null -> Unit
            }
        }
        current = current.parent()
    }
    return true.takeIf { confirmed }
}

/** Reject a conflicting permalink or identifier. A URL for the media itself is not a permalink. */
internal fun MaturePost.entityMatch(row: JSONObject): Boolean? {
    var confirmed = false
    for (key in listOf("identifier", "videoId", "video_id")) {
        val value = row.optJSONObject(key)?.socialValue("value") ?: row.socialValue(key)
        if (value.isBlank()) continue
        if (value != id) return false
        confirmed = true
    }
    for (key in listOf("url", "mainEntityOfPage", "@id")) {
        val value = row.optJSONObject(key)?.socialValue("@id", "url") ?: row.socialValue(key)
        if (value.isBlank() || value.startsWith('#') || value == row.socialValue("contentUrl")) continue
        val reference = runCatching { URI(value.substringBefore('#')) }.getOrNull() ?: return false
        if (key == "@id" && !reference.isAbsolute && !value.startsWith('/')) continue
        val target = page.resolve(reference)
        if (!accepts(target.toString())) return false
        confirmed = true
    }
    return if (confirmed) true else null
}

internal fun MaturePost.chooseEntity(candidates: List<JSONObject>): JSONObject? {
    val verified = mutableListOf<JSONObject>()
    val unmarked = mutableListOf<JSONObject>()
    for (item in candidates) {
        checkMatureRecord(item)
        when (entityMatch(item)) {
            true -> verified += item
            null -> unmarked += item
            false -> continue
        }
    }
    if (verified.isNotEmpty()) return verified.singleOrNull()
    return unmarked.singleOrNull()
}
