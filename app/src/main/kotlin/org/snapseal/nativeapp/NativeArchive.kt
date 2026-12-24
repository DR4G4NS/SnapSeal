package org.snapseal.nativeapp

import java.net.URI
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

private val archiveRoute = Regex("""native-archive-[0-9a-f]{16}""")

/** Reopen a queued entry by stable asset identity, never by its current ordinal.
 * A new inspection keeps the provider's current order. Only this one transfer is
 * described with its saved position so NativePlan can still verify the choice. */
internal fun JSONObject.archiveSelection(route: String, index: Int): JSONObject? {
    if (!route.startsWith("native-archive-")) return this
    if (!archiveRoute.matches(route) || index !in 0..100_000) return null
    val candidates = optJSONArray("entries").items().ifEmpty { listOf(this) }
    val selected = candidates.singleOrNull {
        it.text("extractor") == "NativeArchive" && it.text("id") == route && it.manualEmbedId() == null
    } ?: return null
    val copy = JSONObject()
    selected.keys().forEach { key -> if (key != "playlist_index") copy.put(key, selected.opt(key)) }
    if (index == 0) return copy
    copy.put("playlist_index", index)
    return JSONObject().put("title", text("title")).put("playlist_count", candidates.size)
        .put("entries", JSONArray().put(copy))
}

/** Public files under an archive.org identifier. The original filename joins
 * a derivative to its own source. No position is used as a file identifier. */
internal object NativeArchive {
    private val idPattern = Regex("""[A-Za-z0-9_-][A-Za-z0-9_.-]{1,179}""")
    private val audio = setOf("mp3", "m4a", "m4b", "aac", "opus", "flac", "wav", "ogg")
    private val supported = audio + setOf("mp4", "webm", "ogv", "m4v", "mov", "mkv")
    private val restricted = listOf("access-restricted-item", "access-restricted", "is_dark",
        "is_private", "stream_only", "no_download", "has_drm")
    private val affirmative = setOf("1", "true", "yes")
    // Archive uses this exact item-level field for copyright attribution.
    // A player or file license URL still has its normal restricted meaning.
    private val publicDeed = Regex(
        """https?://creativecommons\.org/(?:licenses/publicdomain|publicdomain/(?:mark|zero)/1\.0|""" +
            """publicdomain/certification/1\.0/us|licenses/by(?:-nc)?(?:-nd|-sa)?/(?:1\.0|2\.0|2\.5|3\.0|4\.0))/?"""
    )

    private fun JSONObject.itemAccessFields(): JSONObject {
        val notice = opt("licenseurl") as? String ?: return this
        if (notice.length > 100 || !publicDeed.matches(notice)) return this
        val checked = JSONObject()
        keys().forEach { name -> if (name != "licenseurl") checked.put(name, opt(name)) }
        return checked
    }

    private fun flag(value: Any?): Boolean = when (value) {
        is JSONArray -> (0 until value.length()).any { value.optString(it).trim().lowercase() in affirmative }
        else -> value.toString().trim().lowercase() in affirmative
    }
    private fun requiresLogin(value: Any?) = when (value) {
        is JSONArray -> (0 until value.length()).any { value.optString(it).trim().equals("loggedin", true) }
        else -> value.toString().trim().equals("loggedin", true)
    }
    private fun allowed(path: String) = path.length in 1..512 && !path.contains('\\') &&
        path.none { it.isISOControl() } && path.split('/').none { it == "." || it == ".." || it.isBlank() }

    private val duration = Regex("""\d{1,6}(?::\d{1,2}){0,2}(?:\.\d{1,9})?""")
    private fun seconds(value: String): Int {
        if (!duration.matches(value.trim())) return 0
        val fields = value.trim().split(':')
        var total = 0L
        for ((index, field) in fields.withIndex()) {
            val digits = if (index == fields.lastIndex) field.substringBefore('.') else field
            val part = digits.toLongOrNull() ?: return 0
            if (part !in 0..604800 || index > 0 && part > 59) return 0
            total = total * 60 + part
        }
        return total.takeIf { it in 1..604800 }?.toInt() ?: 0
    }

    private val mp3Format = Regex("""(?i)([1-9][0-9]{0,2})\s*kbps\s+mp3""")

    /** The catalogue may publish a VBR original and a second, smaller
     * MP3. A declared rate distinguishes the second choice in the selector.
     * The measured average only sorts VBR files, never labels them CBR. */
    private fun JSONObject.mp3Quality(record: JSONObject, duration: Int) {
        put("acodec", "mp3")
        if (record.text("source") == "original" && record.text("original").isBlank()) {
            put("archive_original", true)
        }
        val field = record.text("bitrate").trim()
        val number = field.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it in 8..320 }
        val label = mp3Format.matchEntire(record.text("format").trim())?.groupValues?.get(1)?.toIntOrNull()
        val rate = when {
            field.isBlank() -> label?.takeIf { it in 8..320 }
            label == null || label == number -> number
            else -> null
        }
        if (rate != null) put("abr", rate) else {
            val elapsed = seconds(record.text("length")).takeIf { it > 0 } ?: duration
            if (elapsed > 0) (optLong("filesize") / (125.0 * elapsed)).takeIf { it in 1.0..512.0 }
                ?.let { put("tbr", it) }
        }
    }

    private fun address(id: String, name: String): String {
        val path = name.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return "https://archive.org/download/$id/$path"
    }

    internal fun fileName(url: String, selector: String, expectedId: String? = null): String? {
        if (!url.startsWith("https://archive.org/download/")) return null
        val path = runCatching { URI(url).path.removePrefix("/download/") }.getOrNull() ?: return null
        val id = path.substringBefore('/')
        val name = path.substringAfter('/', "")
        if (expectedId != null && id != expectedId || !idPattern.matches(id) || !allowed(name)) return null
        return name.takeIf { address(id, it) == url && "archive-" + manifestId(it) == selector }
    }

    private fun file(id: String, record: JSONObject, duration: Int): JSONObject {
        val name = record.text("name")
        val suffix = name.substringAfterLast('.').lowercase()
        val row = JSONObject().put("format_id", "archive-" + manifestId(name))
            .put("url", address(id, name)).put("protocol", "https")
            .put("ext", suffix).put("filesize", record.optLong("size").coerceAtLeast(0L))
        if (suffix in audio) row.put("vcodec", "none")
        if (suffix == "mp3") row.mp3Quality(record, duration)
        if (suffix == "ogg" && record.text("format").equals("Ogg Vorbis", true)) row.put("acodec", "vorbis")
        if (suffix == "mp4" && record.text("format").equals("h.264", true)) row.put("vcodec", "h264")
        for (field in listOf("height", "width")) record.optInt(field).takeIf { it in 1..16_384 }
            ?.let { row.put(field, it) }
        return row
    }

    fun read(id: String, data: JSONObject): JSONObject? {
        val metadata = data.optJSONObject("metadata") ?: return null
        if (!idPattern.matches(id) || metadata.text("identifier") != id) return null
        for (item in listOf(data, metadata.itemAccessFields())) {
            socialGuard(item)
            if (restricted.any { flag(item.opt(it)) } || requiresLogin(item.opt("collection"))) throw ProtectedMedia()
        }
        val records = data.optJSONArray("files") ?: return null
        if (records.length() > 25_000) throw NativeLimit()
        val blocked = mutableSetOf<String>()
        val derivatives = mutableMapOf<String, MutableList<String>>()
        val eligible = linkedMapOf<String, JSONObject>()
        for (i in 0 until records.length()) {
            val item = records.optJSONObject(i) ?: continue
            val name = item.text("name")
            if (!allowed(name)) continue
            val original = item.text("original").ifBlank { name }
            if (original != name && allowed(original)) derivatives.getOrPut(original) { mutableListOf() }.add(name)
            val forbidden = try {
                socialGuard(item)
                flag(item.opt("virus")) || restricted.any { flag(item.opt(it)) } ||
                    requiresLogin(item.opt("collection"))
            } catch (_: ProtectedMedia) { true }
            if (forbidden) {
                blocked += name
                continue
            }
            val suffix = name.substringAfterLast('.', "").lowercase()
            if (suffix !in supported) continue
            if (suffix == "m4b" && (!metadata.text("mediatype").equals("audio", true) ||
                    !item.text("format").equals("Audiobook", true))) continue
            if (!allowed(original)) continue
            // A filename tied to different originals provides no usable identity.
            val previous = eligible[name]
            if (previous != null && previous.text("original").ifBlank { name } != original) blocked += name
            else if (previous == null) eligible[name] = item
        }
        // A private master cannot authorize a derivative of a derivative.
        // Keep the immediate original as the stable identity for valid jobs.
        val pending = java.util.ArrayDeque(blocked)
        while (pending.isNotEmpty()) {
            for (name in derivatives[pending.removeFirst()].orEmpty()) if (blocked.add(name)) pending.add(name)
        }
        val groups = linkedMapOf<String, MutableList<JSONObject>>()
        for ((name, item) in eligible) {
            val original = item.text("original").ifBlank { name }
            if (name in blocked || original in blocked) continue
            if (original !in groups && groups.size >= 250) continue
            val rows = groups.getOrPut(original) { mutableListOf() }
            if (rows.size < 24) rows += item
        }
        if (groups.isEmpty()) {
            if (blocked.any { it.substringAfterLast('.', "").lowercase() in supported } ||
                eligible.values.any { it.text("original") in blocked }) throw ProtectedMedia()
            return null
        }
        val entries = JSONArray()
        val author = metadata.optJSONArray("creator")?.optString(0).orEmpty().ifBlank { metadata.text("creator") }
        for ((original, rows) in groups) {
            val source = rows.firstOrNull { it.text("name") == original } ?: rows.first()
            val length = seconds(source.text("length")).takeIf { it > 0 }
                ?: rows.firstNotNullOfOrNull { seconds(it.text("length")).takeIf { n -> n > 0 } }
                ?: if (groups.size == 1) seconds(metadata.text("length")).takeIf { it > 0 }
                    ?: seconds(metadata.text("runtime")) else 0
            val title = metadata.text("title").takeIf { groups.size == 1 }.orEmpty()
                .ifBlank { source.text("title") }.ifBlank { original.substringAfterLast('/').substringBeforeLast('.') }
            val row = JSONObject().put("id", "native-archive-" + manifestId(id, original))
                .put("extractor", "NativeArchive").put("title", socialText(title))
                .put("thumbnail", "https://archive.org/services/img/$id").put("uploader", socialText(author))
                .put("duration", length).put("formats", JSONArray(rows.map { file(id, it, length) }))
            if (groups.size > 1) row.put("playlist_index", entries.length() + 1)
            entries.put(row)
        }
        return if (entries.length() == 1) entries.getJSONObject(0) else JSONObject()
            .put("title", socialText(metadata.text("title"))).put("playlist_count", entries.length()).put("entries", entries)
    }
}
