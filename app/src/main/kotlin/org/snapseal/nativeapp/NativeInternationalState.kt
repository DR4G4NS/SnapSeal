package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.nodes.Document

internal data class RegionalCard(
    val title: String, val poster: String, val seconds: Int, val download: Boolean
)

internal data class RegionalState(val card: RegionalCard? = null)

private val scriptTypes = setOf("", "application/javascript", "text/javascript")
private val iqKey = Regex("""[A-Za-z0-9_][A-Za-z0-9_-]{0,180}-([a-z0-9]{8,18})""")
private val deniedAccess = setOf("true", "yes", "1", "required")
private val negativeAccess = setOf("false", "no", "0", "disabled")

internal fun JSONObject.checkRegionalAccess() {
    requireBroadcastAccess()
    if (listOf("isVipOnly", "vipOnly", "requiresVip", "isPay", "needPay", "needLogin",
            "needVip", "subscriptionRequired", "isBlocked", "passwordRequired", "verifyAge")
            .any { text(it).trim().lowercase() in deniedAccess } ||
        listOf("allowPlay", "playable", "downloadable")
            .any { text(it).trim().lowercase() in negativeAccess }) throw ProtectedMedia()
}

private fun JSONObject.child(vararg keys: String): JSONObject? {
    var child = this
    for (key in keys) child = child.optJSONObject(key) ?: return null
    return child
}

internal fun EmbedArticle.regionPoster(raw: String): String? {
    if (raw.startsWith("///")) return null
    val absolute = if (raw.startsWith("//")) URI(url).scheme + ":" + raw else raw
    val address = screenAsset(absolute) ?: return null
    val image = URI(address)
    val host = image.host.lowercase()
    val suffix = if (domain in setOf("iq.com", "iqiyi.com")) "iqiyipic.com" else "ykimg.com"
    if (host != suffix && !host.endsWith(".$suffix")) return null
    if (image.port !in setOf(-1, 443) || image.path.isNullOrBlank() || image.path == "/" ||
        image.fragment != null || image.rawPath.contains("%2f", true) || privateEmbedQuery(image) ||
        mediaUrl(address) != null) return null
    return address
}

/** Read a top-level object assignment only. Strings, comments, callback
 * bodies and transformed expressions cannot designate the publication.
 * A malformed declaration is different from a page with no such script. */
internal fun publisherObjects(text: String, expression: String): List<JSONObject>? {
    if (expression !in text) return emptyList()
    if (text.length > 1_800_000) throw NativeLimit()
    val objects = mutableListOf<JSONObject>()
    var start = true
    var depth = 0
    var cursor = 0
    fun spaces() {
        while (cursor < text.length && text[cursor].isWhitespace()) cursor++
    }
    while (cursor < text.length) {
        val ch = text[cursor]
        if (ch.isWhitespace() || ch == '\uFEFF') {
            cursor++
            continue
        }
        if (text.startsWith("//", cursor)) {
            val end = text.indexOfAny(charArrayOf('\r', '\n'), cursor + 2)
            cursor = if (end < 0) text.length else end + 1
            continue
        }
        if (text.startsWith("/*", cursor)) {
            val end = text.indexOf("*/", cursor + 2)
            if (end < 0) return null
            cursor = end + 2
            continue
        }
        if (start && depth == 0 && text.startsWith(expression, cursor)) {
            cursor += expression.length
            spaces()
            if (text.getOrNull(cursor) == '=') {
                cursor++
                spaces()
                if (text.getOrNull(cursor) != '{') return null
                val end = musicStructureEnd(text, cursor) ?: return null
                val obj = socialJson(text, cursor) as? JSONObject ?: return null
                objects.add(obj)
                if (objects.size > 4) throw NativeLimit()
                cursor = end
                spaces()
                if (cursor < text.length && text[cursor] != ';') return null
            }
            start = false
            continue
        }
        cursor++
        start = ch == ';'
        when (ch) {
            '\'', '"', '`' -> while (cursor < text.length) {
                val next = text[cursor++]
                if (next == '\\') cursor++ else if (next == ch) break
            }
            '[', '{', '(' -> if (++depth > 128) return null
            ']', '}', ')' -> if (--depth < 0) return null
        }
    }
    return objects
}

internal fun Document.publisherData(field: String): List<JSONObject>? {
    val rows = mutableListOf<JSONObject>()
    for (script in select("script:not([src])")) {
        if (script.attr("type").substringBefore(';').trim().lowercase() !in scriptTypes ||
            script.unrelatedVideo()) continue
        val raw = script.data()
        if (field !in raw) continue
        rows.addAll(publisherObjects(raw, field) ?: return null)
        if (rows.size > 4) throw NativeLimit()
    }
    return rows
}

/** Both editions and Tudou publish a current-video object. The node tree,
 * cached episode list and stream type names are not playable addresses. */
private fun EmbedArticle.youkuState(doc: Document): RegionalState? {
    val records = doc.publisherData("window.__INITIAL_DATA__") ?: return null
    if (records.isEmpty()) return RegionalState()
    var selected: RegionalCard? = null
    for (root in records) {
        val player = root.child("config", "playerConfig") ?: return null
        if (root.socialValue("videoId") != key || player.socialValue("vid") != key) return null
        root.checkRegionalAccess()
        player.checkRegionalAccess()
        val route = root.optJSONObject("config").socialValue("url")
        if (route.isNotBlank()) {
            val absolute = runCatching { URI(url).resolve(route).toString() }.getOrNull() ?: return null
            if (!accepts(absolute)) return null
        }
        val copies = listOfNotNull(root.child("data", "data", "data", "extra"),
            root.child("data", "model", "detail", "data", "data", "extra"))
        if (copies.isEmpty()) return null
        for (row in copies) {
            if (row.socialValue("videoId") != key) return null
            row.checkRegionalAccess()
            val name = socialText(row.socialValue("videoTitle")).take(200)
            val image = regionPoster(row.socialValue("videoImg")) ?: return null
            val duration = row.socialSeconds("duration")
            if (name.isBlank() || duration <= 0 || row.socialValue("videoPublishTime").isBlank()) return null
            val card = RegionalCard(name, image, duration, row.authorizesDownload())
            if (selected != null && selected != card) return null
            selected = card
        }
    }
    return RegionalState(selected)
}

/** Only the current episode is allowed to describe this page. In particular
 * similarPlayList and cachePlayList do not supply a title, URL or player. */
private fun EmbedArticle.iqState(doc: Document): RegionalState? {
    val scripts = doc.select("script#__NEXT_DATA__[type=application/json]:not([src])")
        .filterNot { it.unrelatedVideo() }
    if (scripts.isEmpty()) return RegionalState()
    val raw = scripts.singleOrNull()?.data()?.trim() ?: return null
    if (raw.length > 1_800_000) throw NativeLimit()
    if (musicStructureEnd(raw, 0) != raw.length) return null
    val next = socialJson(raw) as? JSONObject ?: return null
    val id = next.optJSONObject("query").socialValue("id")
    if (id != key && iqKey.matchEntire(id)?.groupValues?.get(1) != key) return null
    val play = next.child("props", "initialState", "play") ?: return null
    play.checkRegionalAccess()
    val info = play.optJSONObject("curVideoInfo") ?: return null
    val alternate = play.optJSONObject("videoInfo")
    for (row in listOfNotNull(info, alternate)) {
        if (row.socialValue("qipuIdStr") != key) return null
        val address = row.socialValue("locUrl")
        if (address.isNotEmpty()) {
            val target = runCatching { URI(url).resolve(address).toString() }.getOrNull() ?: return null
            if (!accepts(target)) return null
        }
        row.checkRegionalAccess()
        row.optJSONObject("vipInfo")?.checkRegionalAccess()
        if (row !== info && listOf("name", "vid", "tvId", "isoDuration").any {
                row.has(it) && info.has(it) && row.socialValue(it) != info.socialValue(it)
            }) return null
    }
    val name = socialText(info.socialValue("name")).take(200)
    // A missing or unusable image is not an identity conflict. Once both
    // episode IDs and access controls have been checked, the separate
    // VideoObject can still identify the official page with its own poster.
    val photo = regionPoster(info.socialValue("schemaVideoImage")) ?: return RegionalState()
    val seconds = info.socialSeconds("isoDuration")
    if (name.isBlank() || seconds <= 0 || info.socialValue("isoUploadDate").isBlank()) return null
    return RegionalState(RegionalCard(name, photo, seconds, info.authorizesDownload()))
}

internal fun EmbedArticle.regionalState(doc: Document): RegionalState? = when (domain) {
    "youku.tv", "youku.com", "tudou.com" -> youkuState(doc)
    "iq.com" -> if (iqWidget()) iqWidgetState(doc) else iqState(doc)
    else -> RegionalState()
}
