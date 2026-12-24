package org.snapseal.nativeapp

import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import org.json.JSONObject

private const val HLS_DEFINITIONS = "snap_hls_definitions"
private val variableName = Regex("[a-zA-Z0-9_-]{1,64}")
private val publicOption = Regex("[a-zA-Z0-9_.-]{1,128}")
private val optionNames = setOf("lang", "locale", "version", "v", "video", "audio", "quality", "codec",
    "format", "container", "channel", "region", "resolution", "rendition", "track")
private const val MARKER = "{\$"

private fun validateVariable(name: String, value: String) {
    hlsRequire(variableName.matches(name) && value.length <= 4096 &&
        MARKER !in value && value.none { it == '"' || it == '\\' || it.isISOControl() })
}

/** One scope per document. A leaf must explicitly import each variable it
 * uses from the selected master. No cookies, environment or global lookup. */
internal class HlsVariables(private val location: URI, private val parent: Map<String, String>) {
    private val values = linkedMapOf<String, String>()
    private var stored = 0
    private var expanded = 0
    private var imported = false

    fun define(fields: Map<String, String>) {
        val name: String
        val value: String
        when {
            fields.size == 2 && "NAME" in fields && "VALUE" in fields -> {
                name = fields.getValue("NAME")
                value = fields.getValue("VALUE")
            }
            fields.size == 1 && "IMPORT" in fields -> {
                name = fields.getValue("IMPORT")
                value = parent[name] ?: invalidHls()
                imported = true
            }
            fields.size == 1 && "QUERYPARAM" in fields -> {
                // Only plain rendition options are eligible. Never copy an
                // arbitrary query (e.g. a credential) to another resource.
                name = fields.getValue("QUERYPARAM")
                hlsRequire(name in optionNames)
                val raw = location.rawQuery?.split('&')?.singleOrNull { it.startsWith("$name=") }
                    ?.substringAfter('=') ?: invalidHls()
                value = try { URLDecoder.decode(raw, "UTF-8") } catch (_: IllegalArgumentException) { invalidHls() }
                hlsRequire(publicOption.matches(value) && value != "." && value != "..")
            }
            else -> invalidHls()
        }
        validateVariable(name, value)
        stored += name.length + value.length
        if (values.size >= 64 || stored > 16_384) throw NativeLimit()
        hlsRequire(values.put(name, value) == null)
    }

    /** Replace the original references once, with a bound before each append. */
    fun substitute(value: String): String {
        var marker = value.indexOf(MARKER)
        if (marker < 0) return value
        var start = 0
        val output = StringBuilder(value.length)
        while (marker >= 0) {
            val end = value.indexOf('}', marker + 2)
            hlsRequire(end in (marker + 3)..(marker + 66))
            val replacement = values[value.substring(marker + 2, end)] ?: invalidHls()
            expanded += replacement.length
            if (expanded > 12 * 1024 * 1024 || output.length + marker - start + replacement.length > 16_384)
                throw NativeLimit()
            output.append(value, start, marker).append(replacement)
            start = end + 1
            marker = value.indexOf(MARKER, start)
        }
        if (output.length + value.length - start > 16_384) throw NativeLimit()
        return output.append(value, start, value.length).toString()
    }

    fun export(master: Boolean): Map<String, String> {
        if (!master) return emptyMap()
        hlsRequire(!imported)
        return values.toMap()
    }
}

/** Private intermediate format metadata, kept separate from HTTP headers,
 * selection IDs, history and jobs. Only an HLS child can consume these values. */
internal fun JSONObject.withHlsVariables(values: Map<String, String>): JSONObject = apply {
    if (values.isNotEmpty()) put(HLS_DEFINITIONS, JSONObject(values))
}

internal fun JSONObject.hlsVariables(): Map<String, String> {
    val rows = optJSONObject(HLS_DEFINITIONS) ?: return emptyMap()
    if (rows.length() > 64) throw NativeLimit()
    var stored = 0
    return rows.keys().asSequence().associateWith { name ->
        val value = rows.opt(name) as? String ?: invalidHls()
        validateVariable(name, value)
        stored += name.length + value.length
        if (stored > 16_384) throw NativeLimit()
        value
    }
}

/** Media3 normally opens our chosen child directly. Rebuild a one-variant
 * parent in memory only when the parser needs a scope for EXT-X-DEFINE:IMPORT.
 * All child requests retain the ordinary HTTPS data source and its headers. */
internal fun Source.playbackAddress(): String {
    if (hlsVariables.isEmpty() || !protocol.startsWith("m3u8")) return url
    val child = hlsPublicUrl(url)
    val text = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:8\n")
        for ((name, value) in hlsVariables) {
            validateVariable(name, value)
            append("#EXT-X-DEFINE:NAME=\"$name\",VALUE=\"$value\"\n")
        }
        append("#EXT-X-STREAM-INF:BANDWIDTH=1\n").append(child).append('\n')
    }
    return "data:application/vnd.apple.mpegurl;base64," + Base64.getEncoder().encodeToString(text.toByteArray())
}
