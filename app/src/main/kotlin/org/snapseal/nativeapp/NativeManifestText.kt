package org.snapseal.nativeapp

import java.io.IOException
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val MANIFEST_TEXT = "snap_manifest_text"
private const val HLS_TEXT = "hls-vtt"
internal const val DASH_TEXT = "dash-vtt"
internal const val DASH_WVTT = "dash-wvtt"
internal const val DASH_TTML = "dash-ttml"
internal const val DASH_STPP = "dash-stpp"
private val languageCode = Regex("[a-zA-Z0-9_-]{1,32}")
private val manifestTypes = listOf(HLS_TEXT, DASH_TEXT, DASH_WVTT, DASH_TTML, DASH_STPP)
private val textProfiles = setOf("im1t", "im2t", "im3t", "im4t", "etd1", "etd2")
private val privateTextHeaders = setOf("authorization", "proxy-authorization", "cookie", "range", "if-range")
private val unsupportedTextFields = setOf("cookies", "fragment_headers", "extra_param_to_segment_url",
    "extra_param_to_key_url", "hls_aes", "decrypt_info")
private val protectedTextFlags = listOf("encrypted", "is_encrypted", "drm")
private val clearTextFlags = setOf("", "false", "0", "none")

/** A public table can label both a WebVTT file and its HLS playlist as vtt.
 * Keep the transport hint in memory for the player's first subtitle read. */
internal fun JSONObject.tableSubtitle(
    code: String, url: String, automatic: Boolean, allowedHeaders: List<String>
): Subtitle? {
    val ext = text("ext")
    val playlist = when (text("protocol")) {
        "", "https" -> false
        "m3u8", "m3u8_native" -> if (ext == "vtt") true else return null
        else -> return null
    }
    if (unsupportedTextFields.any { !isNull(it) } || optBoolean("is_live") || text("live_status") == "is_live" ||
        protectedTextFlags.any { text(it).lowercase() !in clearTextFlags })
        return null
    if (ext != "vtt") {
        val uri = youtubeHttps(url) ?: return null
        val host = uri.host.lowercase()
        if (uri.rawPath != "/api/timedtext" || uri.rawFragment != null || host != "youtube.com" &&
            !host.endsWith(".youtube.com") && !host.endsWith(".googlevideo.com")) return null
    }
    val raw = optJSONObject("http_headers")
    if (raw == null && !isNull("http_headers")) return null
    val headers = mutableMapOf<String, String>()
    if (raw != null) {
        if (raw.length() > 32) return null
        for (key in raw.keys()) {
            if (key.lowercase() in privateTextHeaders) return null
            val name = allowedHeaders.firstOrNull { it.equals(key, true) } ?: continue
            val value = raw.opt(key) as? String ?: continue
            if (headers.put(name, value) != null) return null
        }
    }
    val label = text("name").ifBlank { Metadata.languageName(code) }
    val properties = if (ext == "vtt") hlsHeaders(url, headers) else emptyMap()
    return Subtitle(code, label, url, automatic, if (playlist) HLS_TEXT else ext, properties)
}

internal fun dashCaptionType(mime: String, codec: String): String? {
    val name = codec.trim().lowercase()
    return when (mime) {
        "text/vtt" -> DASH_TEXT
        "application/ttml+xml" -> if (name.isEmpty() || name == "ttml" || name in textProfiles) DASH_TTML else null
        "application/mp4", "text/mp4" -> when {
            name == "wvtt" -> DASH_WVTT
            name == "stpp" || name == "stpp.ttml" ||
                name.startsWith("stpp.ttml.") && name.removePrefix("stpp.ttml.") in textProfiles -> DASH_STPP
            else -> null
        }
        else -> null
    }
}

private fun JSONObject.subtitleParts(firstUrl: String, ext: String): List<SubtitlePart>? {
    if (!has("parts")) return emptyList()
    if (ext == HLS_TEXT || ext == DASH_TTML) return null
    val array = optJSONArray("parts") ?: return null
    if (array.length() !in 1..1_000) return null
    val seen = HashSet<String>()
    if (ext != DASH_TEXT) seen.add(firstUrl) // MP4 initialization is separate.
    var last = 0L
    return List(array.length()) { index ->
        val row = array.optJSONObject(index) ?: return null
        val address = publicAsset(row.text("url")) ?: return null
        val begin = row.optLong("startMs", -1)
        val end = row.optLong("endMs", -1)
        if (ext == DASH_TEXT && index == 0 && firstUrl != address || !seen.add(address) ||
            begin < last || end <= begin || end > 604_800_000L) return null
        last = end
        SubtitlePart(address, begin, end)
    }
}

/** Keep public subtitle references on their video variants. Opening the
 * formats sheet or changing quality never fetches a subtitle document. */
internal fun manifestText(
    raw: String, language: String, name: String, headers: Map<String, String>, playlist: Boolean
): JSONObject? {
    if (!language.matches(languageCode)) return null
    val url = publicAsset(raw) ?: return null
    val label = name.filterNot { it.isISOControl() }.trim().take(128)
    return JSONObject().put("url", url).put("language", language).put("name", label)
        .put("ext", if (playlist) HLS_TEXT else DASH_TEXT)
        .put("http_headers", JSONObject(hlsHeaders(url, headers)))
}

internal fun manifestSubtitles(videos: List<JSONObject>): List<Subtitle> {
    val groups = IdentityHashMap<JSONArray, List<Subtitle>>()
    val result = linkedMapOf<Subtitle, MutableSet<String>>()
    for (row in videos) {
        val tracks = row.optJSONArray(MANIFEST_TEXT) ?: continue
        val id = row.text("format_id").takeIf { it.isNotBlank() } ?: continue
        val items = groups.getOrPut(tracks) {
            if (tracks.length() > 64) throw NativeLimit()
            tracks.items().mapNotNull { item ->
                val language = item.text("language").takeIf { it.matches(languageCode) } ?: return@mapNotNull null
                val url = publicAsset(item.text("url")) ?: return@mapNotNull null
                val ext = item.text("ext").takeIf { it in manifestTypes } ?: return@mapNotNull null
                val given = item.optJSONObject("http_headers")
                val headers = given?.keys()?.asSequence()?.take(12)?.associateWith { given.text(it) }.orEmpty()
                val name = item.text("name").ifBlank { Metadata.languageName(language) }
                val parts = item.subtitleParts(url, ext) ?: return@mapNotNull null
                Subtitle(language, name, url, ext = ext, headers = hlsHeaders(url, headers), parts = parts,
                    hlsVariables = if (ext == HLS_TEXT) item.hlsVariables() else emptyMap())
            }.groupBy { it.language }.values.map { alternatives ->
                // Keep the original order of languages. Prefer WebVTT when
                // an MPD also offers a TTML rendition in the same language.
                alternatives.minBy { manifestTypes.indexOf(it.ext) }
            }
        }
        for (item in items) {
            result.getOrPut(item) { linkedSetOf() }.add(id)
            if (result.size > 256) throw NativeLimit()
        }
    }
    return result.map { (track, ids) -> track.copy(videos = ids) }
}

internal val Subtitle.isManifestTrack get() = ext in manifestTypes ||
    ext == "vtt" && (headers.isNotEmpty() || url.substringBefore('#').substringBefore('?').endsWith(".m3u8", true))

private suspend fun Subtitle.mp4Text(
    properties: Map<String, String>,
    binary: suspend (String, Int, Map<String, String>) -> ByteArray
): String = withContext(Dispatchers.Default) {
    suspend fun request(address: String, remaining: Int): ByteArray {
        coroutineContext.ensureActive()
        val target = hlsPublicUrl(address)
        val bytes = binary(target, remaining, hlsHeaders(target, properties))
        coroutineContext.ensureActive()
        return bytes
    }
    val decoder = NativeDashWvtt(request(url, DASH_TEXT_LIMIT), coroutineContext, stpp = ext == DASH_STPP)
    if (parts.isEmpty()) decoder.decode() else decoder.fragments(parts, ::request)
}

internal suspend fun Subtitle.manifestVtt(
    restricted: Boolean = false,
    binary: suspend (String, Int, Map<String, String>) -> ByteArray = NativeHls.client::subtitleBytes,
    rangeFetch: HlsTextRangeFetch = NativeHls.client::subtitleRange,
    indexFetch: HlsTextIndexFetch? = null,
    fetch: (suspend (String, Int, Map<String, String>) -> String)? = null
): String {
    // A fragment can be on a different host from the initialization.
    // Filter on each declared URL, including in the player and on retry.
    val properties = if (restricted) headers + ("YouTube-Restrict" to "Strict") else headers
    val target = hlsPublicUrl(url)
    val read = fetch ?: NativeHls.client::transferDocument
    val text = when (ext) {
        HLS_TEXT, "vtt" -> NativeHlsText.read(target, properties, parent = hlsVariables,
            preserveDirect = ext == "vtt", rangeFetch = rangeFetch,
            indexFetch = indexFetch ?: if (fetch == null) NativeHls.client::documentAt else null, fetch = read)
        DASH_TEXT -> if (parts.isEmpty()) read(target, DASH_TEXT_LIMIT, hlsHeaders(target, properties))
            else NativeHlsText.read(target, properties, parts, fetch = read)
        DASH_WVTT, DASH_STPP -> mp4Text(properties, binary)
        DASH_TTML -> withContext(Dispatchers.Default) {
            val xml = read(target, DASH_TTML_LIMIT, hlsHeaders(target, properties))
            NativeDashTtml(coroutineContext).apply { append(xml) }.render()
        }
        else -> throw IOException("Subtítulos no disponibles.")
    }.removePrefix("\uFEFF")
    val header = text.lineSequence().first().trim()
    if (header != "WEBVTT" && !header.startsWith("WEBVTT ") && !header.startsWith("WEBVTT\t") ||
        '\u0000' in text || text.length > DASH_TEXT_LIMIT) throw IOException("Subtítulos no disponibles.")
    return text
}
