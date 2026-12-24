package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.nodes.Element

private const val unrelatedMusicArea = "aside,nav,footer,template,noscript,[inert],[data-recommendations],[data-ad]," +
    ".related,.recommendations,.suggestions,.comments"
internal fun Element.ownMusicElement() = !hiddenMediaElement(this) && closest(unrelatedMusicArea) == null

/** End of one balanced JSON value. Strings, including escaped quotes, never
 * terminate an object. Bounds apply before handing a value to a JSON parser.
 */
internal fun musicStructureEnd(text: String, start: Int): Int? {
    if (text.getOrNull(start) !in listOf('{', '[')) return null
    val stack = CharArray(64)
    var depth = 0
    var inside = false
    var escaped = false
    for (i in start until text.length) {
        val ch = text[i]
        if (inside) {
            if (escaped) escaped = false
            else if (ch == '\\') escaped = true
            else if (ch == '"') inside = false
        } else when (ch) {
            '"' -> inside = true
            '{', '[' -> {
                if (depth >= stack.size) return null
                stack[depth++] = if (ch == '{') '}' else ']'
            }
            '}', ']' -> {
                if (depth == 0 || stack[--depth] != ch) return null
                if (depth == 0) return i + 1
            }
        }
    }
    return null
}

internal fun musicObject(text: String, start: Int = 0): JSONObject? {
    val end = musicStructureEnd(text, start) ?: return null
    return try { JSONObject(text.substring(start, end)) } catch (_: JSONException) { null }
}

/** Locate only top-level literal SoundCloud assignments. Strings, comments
 * and function bodies can contain realistic-looking copies of a track. */
private val hydrationAssignment =
    Regex("""(?:(?:var|let|const)\s+|window\.)?__sc_hydration\s*=\s*\[""")

internal fun soundArrays(text: String): List<JSONArray>? {
    if ("__sc_hydration" !in text) return emptyList()
    val result = mutableListOf<JSONArray>()
    var cursor = 0
    var depth = 0
    var statement = true
    while (cursor < text.length) {
        val ch = text[cursor]
        if (ch.isWhitespace() || ch == '\uFEFF') {
            cursor++
            continue
        }
        if (text.startsWith("//", cursor)) {
            cursor = text.indexOfAny(charArrayOf('\r', '\n'), cursor + 2).takeIf { it >= 0 } ?: text.length
            continue
        }
        if (text.startsWith("/*", cursor)) {
            val end = text.indexOf("*/", cursor + 2)
            if (end < 0) return null
            cursor = end + 2
            continue
        }
        if (statement && depth == 0) {
            val start = hydrationAssignment.matchAt(text, cursor)?.range?.last
            if (start != null) {
                val end = musicStructureEnd(text, start) ?: return null
                cursor = end
                while (cursor < text.length && text[cursor].isWhitespace()) cursor++
                if (cursor < text.length && text[cursor] != ';') return null
                val rows = try { JSONArray(text.substring(start, end)) } catch (_: JSONException) { return null }
                if (rows.length() > 128 || result.size >= 16) return null
                result.add(rows)
                continue
            }
        }
        statement = ch == ';'
        cursor++
        when (ch) {
            '\'', '"', '`' -> while (cursor < text.length) {
                when (text[cursor++]) {
                    '\\' -> cursor++
                    ch -> break
                }
            }
            '[', '{', '(' -> if (++depth > 128) return null
            ']', '}', ')' -> if (--depth < 0) return null
        }
    }
    return result
}

/** A field reorder is harmless. A different source or permission is not. */
internal fun sameMusicDeclaration(first: Any?, second: Any?): Boolean = when {
    first is JSONObject && second is JSONObject -> first.length() == second.length() &&
        first.keys().asSequence().all { second.has(it) && sameMusicDeclaration(first.opt(it), second.opt(it)) }
    first is JSONArray && second is JSONArray -> first.length() == second.length() &&
        (0 until first.length()).all { sameMusicDeclaration(first.opt(it), second.opt(it)) }
    else -> first == second
}

internal fun audioExtension(path: String, mime: String): String? {
    val suffix = path.substringAfterLast('.', "").lowercase()
    if (suffix in setOf("mp3", "m4a", "aac", "flac", "opus", "ogg", "wav", "m3u8")) return suffix
    return when (mime.substringBefore(';').trim().lowercase()) {
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/mp4", "audio/x-m4a" -> "m4a"
        "audio/ogg" -> "ogg"
        "audio/flac" -> "flac"
        "audio/mpegurl", "application/x-mpegurl", "application/vnd.apple.mpegurl" -> "m3u8"
        else -> null
    }
}

private val cloudcastStart = Regex("""(?:^|[,{])\s*"?cloudcast"?\s*:\s*(?:[$]R\[\d{1,8}]\s*=\s*)?\{""")
private val fieldName = Regex("""\s*"?([a-zA-Z0-9_]{1,100})"?\s*:\s*(?:[$]R\[\d{1,8}]\s*=\s*)?""")

/** Mixcloud's public HTML contains data literals with numeric reference
 * assignments. Inspect top-level primitive fields only. Never run scripts,
 * follow references or read the streamInfo contents.
 */
private fun cloudFields(text: String, start: Int, nested: Boolean = false): JSONObject? {
    val end = musicStructureEnd(text, start)?.minus(1) ?: return null
    if (end - start > 512_000) return null
    val result = JSONObject()
    var pos = start + 1
    while (pos < end) {
        val field = fieldName.matchAt(text, pos) ?: return null
        val key = field.groupValues[1]
        if (result.has(key)) return null
        pos = field.range.last + 1
        if (pos >= end) return null
        when (text[pos]) {
            '{', '[' -> {
                if (!nested && key == "owner" && text[pos] == '{')
                    result.put(key, cloudFields(text, pos, true) ?: return null)
                pos = musicStructureEnd(text, pos) ?: return null
            }
            '"' -> {
                val begin = pos++
                while (pos < end && text[pos] != '"') pos += if (text[pos] == '\\') 2 else 1
                if (pos >= end) return null
                val literal = text.substring(begin, ++pos)
                val value = try { JSONObject("{\"value\":$literal}").getString("value") }
                    catch (_: JSONException) { return null }
                result.put(key, value)
            }
            else -> {
                val begin = pos
                while (pos < end && text[pos] != ',') pos++
                val raw = text.substring(begin, pos).trim()
                when (raw) {
                    "!0", "true" -> result.put(key, true)
                    "!1", "false" -> result.put(key, false)
                    "null" -> result.put(key, JSONObject.NULL)
                    else -> raw.toLongOrNull()?.let { result.put(key, it) }
                }
            }
        }
        while (pos < end && text[pos].isWhitespace()) pos++
        if (pos < end && text[pos++] != ',') return null
    }
    return result
}

/** Only top-level literals and the named owner. Skip the contents of
 * nested streaming objects, which can hold protected fields. */
private fun mixcloudLiterals(text: String): Sequence<JSONObject> {
    if ("cloudcast" !in text) return emptySequence()
    return cloudcastStart.findAll(text).take(32).mapNotNull { cloudFields(text, it.range.last) }
}

internal fun MusicDocument.mixRecording(): MusicRecording? {
    // A compact program card can be rendered first. Declarations for the
    // same item may complete it later, but cannot undo an access denial.
    var selected: MusicRecording? = null
    var identity: String? = null
    var conflict = false
    for (script in html.select("script:not([src])")) {
        for (item in mixcloudLiterals(script.data())) {
            val artist = item.optJSONObject("owner") ?: continue
            if (item.text("slug") != link.slug || artist.text("username") != link.owner) continue
            item.checkMusicAccess(link.site)
            val id = item.text("id").takeIf { it.isNotBlank() }
            if (identity != null && id != null && id != identity) conflict = true
            if (identity == null) identity = id
            if (!item.optBoolean("isPublic") || !item.optBoolean("isPlayable")) continue
            val preview = link.site.asset(item.text("previewUrl")) ?: continue
            val target = java.net.URI(preview)
            if (target.host != "audio-previews.mixcloud.com" || !target.path.endsWith(".mp3", true)) continue
            val title = item.text("name").musicText().takeIf(String::isNotBlank) ?: continue
            val author = artist.text("displayName").musicText(120).ifBlank { link.owner }
            if (selected != null && (selected.asset != preview || selected.title != title)) conflict = true
            if (selected == null) selected = MusicRecording(link, title, author,
                link.site.asset(meta("og:image")).orEmpty(), item.optInt("audioLength"), preview, "mp3",
                preview = true, verifyMp3 = true, description = meta("og:description").musicText(3000),
                views = item.optLong("plays"))
        }
    }
    return selected.takeUnless { conflict }
}
