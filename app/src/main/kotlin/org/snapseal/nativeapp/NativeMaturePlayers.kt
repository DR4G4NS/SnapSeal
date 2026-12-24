package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document

private val definitionPlayers = setOf("Pornhub", "Redtube", "Thumbzilla", "Tube8", "YouPorn")
private val jsonAssignment = Regex("""^(?:(?:var|const|let)\s+|window\.)?([a-zA-Z_][a-zA-Z_0-9]{0,64})\s*=\s*""")
private val sourceHeight = Regex("""(?i)^[0-9]{2,4}p?(?:[0-9]{2})?$""")

/** A complete JSON value only. Never evaluate an expression, interpolate values, or follow a
 * config link. Bound the nesting before invoking Android's JSON decoder. */
internal fun matureLiteral(raw: String): Any? {
    val text = raw.trim()
    if (text.length !in 2..512_000 || text.first() !in "[{" || text.last() !in "]}") return null
    var quoted = false
    var escaped = false
    var depth = 0
    for ((i, c) in text.withIndex()) {
        if (quoted) {
            if (escaped) escaped = false
            else if (c == '\\') escaped = true
            else if (c == '"') quoted = false
        } else when (c) {
            '"' -> quoted = true
            '[', '{' -> if (++depth > 40) return null
            ']', '}' -> if (--depth < 0 || depth == 0 && i != text.lastIndex) return null
            else -> if (!c.isWhitespace() && c !in "0123456789:,.-+eEtruefalsnul") return null
        }
    }
    if (depth != 0 || quoted) return null
    return try { JSONTokener(text).nextValue() } catch (_: Exception) { null }
}

private fun variable(site: String, name: String): Boolean = when (site) {
    in definitionPlayers -> name in setOf("playerVars", "playervars", "mediaDefinitions", "mediaDefinition",
        "videoInfo", "flashvars") || name.startsWith("flashvars_")
    "SpankBang" -> name == "stream_data"
    "XHamster" -> name in setOf("initials", "xplayerSettings")
    "EPorner" -> name == "sources"
    else -> false
}

private fun scriptRecord(site: String, raw: String, json: Boolean): JSONObject? {
    if (raw.length !in 2..512_128) return null
    if (json) return matureLiteral(raw) as? JSONObject
    val start = jsonAssignment.find(raw) ?: return null
    val name = start.groupValues[1]
    if (!variable(site, name)) return null
    val body = raw.substring(start.range.last + 1).trim().removeSuffix(";")
    val value = matureLiteral(body) ?: return null
    return when (name) {
        "mediaDefinitions", "mediaDefinition", "stream_data", "xplayerSettings", "sources" ->
            JSONObject().put(name, value)
        else -> value as? JSONObject
    }
}

private fun records(doc: Document, post: MaturePost): Sequence<JSONObject> = sequence {
    for (tag in doc.select("script:not([src])").take(160)) {
        if (!tag.matureContent() || post.playerIdentity(tag) == false) continue
        val type = tag.attr("type").substringBefore(';').trim().lowercase()
        if (type !in setOf("", "application/json", "application/javascript", "text/javascript")) continue
        val record = scriptRecord(post.site, tag.data().trim(), type == "application/json")
        if (record != null) yield(record)
    }
    for (tag in doc.select("video[data-video],#player[data-options],[data-player-config]").take(12)) {
        if (!tag.matureContent() || post.playerIdentity(tag) == false) continue
        for (field in listOf("data-video", "data-options", "data-player-config")) {
            val obj = matureLiteral(tag.attr(field)) as? JSONObject ?: continue
            yield(obj)
        }
    }
}

/** Numeric internal IDs do not identify a publication selected by an opaque
 * view key. Compare identifiers of the same kind and keep explicit matches. */
private fun MaturePost.configurationIdentity(obj: JSONObject): Boolean? {
    val keys = if (site == "Pornhub") listOf("viewkey", "viewKey", "videoId", "video_id")
        else listOf("videoId", "video_id")
    var confirmed = false
    for (key in keys) {
        val value = obj.text(key)
        if (value.isBlank()) continue
        if (site == "Pornhub" && key.startsWith("video") && value.all(Char::isDigit) &&
            !id.all(Char::isDigit)) continue
        if (value != id && !(site == "XHamster" && id.endsWith("-$value"))) return false
        confirmed = true
    }
    return true.takeIf { confirmed }
}

private class PublicPlayer(private val tracks: MatureTracks, private val post: MaturePost) {
    private var remaining = 200

    fun sources(value: Any?, label: String = "", type: String = "", depth: Int = 0) {
        if (depth > 5 || --remaining < 0) return
        when (value) {
            is String -> tracks.add(value, label, type)
            is JSONArray -> for (i in 0 until minOf(32, value.length())) {
                sources(value.opt(i), label, type, depth + 1)
            }
            is JSONObject -> {
                checkMatureRecord(value)
                if (post.configurationIdentity(value) == false) return
                val url = value.socialValue("videoUrl", "src", "url", "file")
                val size = value.socialValue("height", "quality", "label", "res").ifBlank { label }
                val mime = value.socialValue("format", "type", "mime").ifBlank { type }
                if (url.isNotEmpty()) {
                    tracks.add(url, size, mime, value.socialInt("width"))
                    return
                }
                for (key in value.keys().asSequence().take(36).sorted()) {
                    when {
                        sourceHeight.matches(key) -> sources(value.opt(key), key, type, depth + 1)
                        key in setOf("mp4", "hls", "m3u8", "webm") -> sources(value.opt(key), size, key, depth + 1)
                        key in setOf("h264", "standard", "main") -> sources(value.opt(key), size, type, depth + 1)
                    }
                }
            }
        }
    }
}

private fun MatureTracks.configuration(post: MaturePost, root: JSONObject): Boolean {
    checkMatureRecord(root)
    val identity = post.configurationIdentity(root)
    if (identity == false) return false
    var matched = identity == true
    val player = PublicPlayer(this, post)
    when (post.site) {
        in definitionPlayers -> {
            val obj = root.optJSONObject("playerVars") ?: root.optJSONObject("playervars")
                ?: root.optJSONObject("flashvars") ?: root
            checkMatureRecord(obj)
            val nested = post.configurationIdentity(obj)
            if (nested == false) return false
            matched = matched || nested == true
            val definitions = obj.opt("mediaDefinitions") ?: obj.opt("mediaDefinition")
            if (definitions !is JSONArray && definitions !is JSONObject) return false
            player.sources(definitions)
            duration = obj.socialSeconds("video_duration")
        }
        "SpankBang" -> player.sources(root.optJSONObject("stream_data"))
        "XHamster" -> {
            val settings = root.optJSONObject("xplayerSettings") ?: return false
            checkMatureRecord(settings)
            val nested = post.configurationIdentity(settings)
            if (nested == false) return false
            matched = matched || nested == true
            val entity = root.optJSONObject("videoEntity")
            if (entity != null) {
                checkMatureRecord(entity)
                val claim = post.configurationIdentity(entity)
                if (claim == false) return false
                matched = matched || claim == true
                duration = entity.socialSeconds("duration")
            }
            player.sources(settings.opt("sources"))
        }
        "EPorner" -> player.sources(root.opt("sources"))
        "XVideos", "XNXX" -> {
            val item = root.optJSONObject("video") ?: root
            checkMatureRecord(item)
            val id = item.socialValue("id", "video_id")
            if (id.isNotEmpty() && id != post.id || post.configurationIdentity(item) == false) return false
            matched = matched || id.isNotEmpty()
            add(item.socialValue("mp4_url"), mime = "mp4")
            add(item.socialValue("hls_url"), mime = "hls")
        }
    }
    return matched
}

/** A list of separate players is ambiguous. Do not choose an unrelated or recommended clip. */
internal fun MatureTracks.declaredPlayer(doc: Document, post: MaturePost) {
    val matches = mutableListOf<MatureTracks>()
    val others = mutableListOf<MatureTracks>()
    for ((index, root) in records(doc, post).take(25).withIndex()) {
        if (index == 24) return
        val tracks = MatureTracks(post)
        val matched = tracks.configuration(post, root)
        if (!tracks.empty) (if (matched) matches else others).add(tracks)
    }
    matches.ifEmpty { others }.singleOrNull()?.let(::merge)
}
