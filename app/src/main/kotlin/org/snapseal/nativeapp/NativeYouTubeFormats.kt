package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject

private val protectedFields = listOf("has_drm", "hasDrm", "isDrm", "drm", "drmInfo", "drmFamily",
    "drmFamilies", "licenseInfos", "licenseInfo", "drmTrackType")

/** A compression or dynamic range flag on an audio track is unrelated to DRM. */
internal fun JSONObject.ytProtected() = protectedFields.any { key ->
    when (val value = opt(key)) {
        null, JSONObject.NULL -> false
        is JSONArray -> value.length() > 0
        is JSONObject -> true
        else -> value.toString().lowercase() !in listOf("", "none", "false", "0")
    }
}

private fun streamUrl(value: String): String? {
    val uri = youtubeHttps(value) ?: return null
    if (uri.rawFragment != null || uri.rawPath.length < 2) return null
    val host = uri.host.lowercase()
    val media = host == "googlevideo.com" || host.endsWith(".googlevideo.com")
    val onSite = (host == "youtube.com" || host.endsWith(".youtube.com")) &&
        (uri.rawPath == "/videoplayback" || uri.rawPath.startsWith("/api/manifest/"))
    return value.takeIf { media || onSite }
}

private val codecs = Regex("""(?i)(?:^|;)\s*codecs\s*=\s*["']?([^;"']+)""")
private val codecToken = Regex("""[A-Za-z0-9_.-]{1,72}""")
private val audioTypes = setOf("mp4a", "aac", "opus", "vorbis", "mp3", "ac-3", "ec-3", "flac")
private val trackId = Regex("""[A-Za-z0-9_.-]{1,48}""")
private val language = Regex("""[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]{2,8}){0,3}""")
private val quality = Regex("""([1-9][0-9]{1,4})p(?:[0-9]{1,3})?(?: (?:HDR|SDR|Premium))?""")

/** The selector uses the published resolution class, e.g. 360p for a
 * 360×640 Short. Some encodes are padded or cropped, so even the shorter
 * dimension is only a fallback when the player supplies no usable label. */
internal fun JSONObject.youtubeQuality(label: String = text("qualityLabel")): Int? {
    val width = text("width").toIntOrNull()?.takeIf { it in 1..32_768 }
    val height = text("height").toIntOrNull()?.takeIf { it in 1..32_768 }
    if (label.length in 3..24) {
        val reported = quality.matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
        val limit = if (height != null && width != null) maxOf(height, width) else 32_768
        if (reported != null && reported in 1..limit) return reported
    }
    return height?.let { minOf(it, width ?: it) }
}

/** Retain the physical dimensions in the source row for DASH validation.
 * For portrait rows from the optional adapter, use the same resolution
 * class as the web player even when the format note includes other tags. */
internal fun JSONObject.youtubeFormatHeight(): Int {
    val actual = optInt("height")
    if (has("qualityLabel")) return youtubeQuality() ?: actual
    if (optInt("width") !in 1 until actual) return actual
    return youtubeQuality(text("format_note").take(64).substringBefore(',').trim()) ?: actual
}

private data class PublicFormat(
    val itag: Int, val track: String, val primary: Boolean, val row: JSONObject
) {
    /** The selected audio row must still describe the same encoding after
     * switching languages. Tracks of another bitrate remain separate choices. */
    fun dubbedVersionOf(base: PublicFormat): Boolean =
        itag == base.itag && row.text("vcodec") == "none" && base.row.text("vcodec") == "none" &&
            row.text("language").isNotEmpty() && row.text("language") != base.row.text("language") &&
            row.text("ext") == base.row.text("ext") && row.text("acodec") == base.row.text("acodec") &&
            row.optInt("abr") > 0 && row.optInt("abr") == base.row.optInt("abr") &&
            row.optInt("audio_channels") == base.row.optInt("audio_channels") &&
            row.optInt("asr") == base.row.optInt("asr")
}

internal data class YouTubeEncoding(val ext: String, val video: String, val audio: String)

internal fun JSONObject.youtubeEncoding(progressive: Boolean): YouTubeEncoding? {
    val field = text("mimeType").take(512)
    val mime = field.substringBefore(';').trim().lowercase()
    val ext = when (mime) {
        "video/mp4" -> "mp4"
        "video/webm", "audio/webm" -> "webm"
        "audio/mp4" -> "m4a"
        "audio/ogg" -> "ogg"
        "audio/aac" -> "aac"
        "audio/mpeg" -> "mp3"
        "video/3gpp" -> "3gp"
        else -> return null
    }
    val ids = codecs.find(field)?.groupValues?.get(1).orEmpty().split(',').map { it.trim() }
        .filter { codecToken.matches(it) }
    val audioOnly = mime.startsWith("audio/")
    val audioCodec = ids.firstOrNull { it.substringBefore('.').lowercase() in audioTypes }
    val video = if (audioOnly) "none" else ids.firstOrNull { it != audioCodec } ?: "unknown"
    val audio = audioCodec ?: if (audioOnly || text("audioQuality").isNotBlank() ||
        optInt("audioChannels") > 0 || progressive && ids.isEmpty()) "unknown" else "none"
    return YouTubeEncoding(ext, video, audio)
}

/** A public descriptor can identify a player even when it offers no direct
 * file. Never turn a transport endpoint, tracking URL or card into a source. */
internal fun JSONObject.youtubeHasTracks(): Boolean {
    for (key in listOf("formats", "adaptiveFormats")) {
        val items = optJSONArray(key) ?: continue
        if (items.length() > 320) continue
        for (row in items.ytRows(320)) {
            if ((row.text("itag").toIntOrNull() ?: 0) !in 1..999_999 || row.ytProtected()) continue
            val type = row.youtubeEncoding(key == "formats") ?: continue
            if (type.video == "none" || row.youtubeQuality() != null) return true
        }
    }
    return false
}

/** Only the top-level direct URL is accepted. Indirect descriptors are never
 * expanded, and the URL supplied by the page is returned byte-for-byte. */
private fun directFormat(row: JSONObject, progressive: Boolean, duration: Long): PublicFormat? {
    if (row.has("signatureCipher") || row.has("cipher")) return null
    val url = streamUrl(row.text("url")) ?: return null
    val itag = row.text("itag").toIntOrNull()?.takeIf { it in 1..999_999 } ?: return null
    val (ext, video, audio) = row.youtubeEncoding(progressive) ?: return null
    val audioOnly = video == "none"
    val item = JSONObject().put("url", url).put("protocol", "https").put("ext", ext)
        .put("vcodec", video).put("acodec", audio)
    fun number(source: String, key: String, max: Int) {
        row.optInt(source).takeIf { it in 1..max }?.let { item.put(key, it) }
    }
    if (!audioOnly) {
        number("width", "width", 32_768)
        number("height", "height", 32_768)
        row.youtubeQuality()?.let { item.put("qualityLabel", "${it}p") }
        number("fps", "fps", 480)
    }
    if (audio != "none") {
        number("audioChannels", "audio_channels", 32)
        number("audioSampleRate", "asr", 384_000)
    }
    val rate = row.youtubeRate()
    if (rate != null) {
        item.put("tbr", rate / 1000.0)
        if (audioOnly) item.put("abr", (rate + 500) / 1000)
    }
    val size = row.youtubeNumber("contentLength", YT_MAX_BYTES)
    if (size != null) item.put("filesize", size)
    else if (rate != null) {
        val estimate = row.youtubeMillis(duration) * rate / 8_000
        if (estimate > 0) item.put("filesize_approx", estimate)
    }
    val track = row.optJSONObject("audioTrack")
    val id = track?.text("id")?.takeIf(trackId::matches).orEmpty()
    val code = track?.text("languageCode")?.takeIf(language::matches)
        ?: id.substringBefore('.').takeIf(language::matches)
    if (code != null) item.put("language", code)
    val primary = track?.optBoolean("audioIsDefault") == true
    if (primary && audioOnly) item.put("youtube_default_audio", true)
    return PublicFormat(itag, id.ifBlank { code.orEmpty() }, primary, item)
}

internal fun youtubeFormats(output: JSONObject, streams: JSONObject?) {
    val rows = JSONArray()
    output.put("formats", rows)
    if (streams == null) return
    val live = output.optBoolean("is_live")
    val direct = mutableListOf<PublicFormat>()
    var blocked = false
    var clear = false
    for (key in listOf("formats", "adaptiveFormats")) {
        for (source in streams.optJSONArray(key).ytRows(320)) {
            if (source.ytProtected()) {
                blocked = true
                continue
            }
            clear = true
            if (!live && source.has("url"))
                directFormat(source, key == "formats", output.optLong("duration"))?.let { direct.add(it) }
        }
    }
    if (blocked && !clear) {
        output.put("has_drm", true)
        return
    }
    // Audio dubs can share one itag. Prefer the declared default and use
    // the public track identifier to distinguish other versions.
    for ((itag, group) in direct.groupBy { it.itag }) {
        val tracks = group.sortedWith(compareByDescending<PublicFormat> { it.primary }.thenBy { it.track })
            .distinctBy { it.track }
        for ((index, track) in tracks.withIndex()) {
            val id = if (index == 0) itag.toString() else if (track.track.isNotBlank()) "$itag-${track.track}" else continue
            if (index != 0 && track.dubbedVersionOf(tracks.first()))
                track.row.put("youtube_alternate_of", itag.toString())
            rows.put(track.row.put("format_id", id))
        }
    }
    val hls = streamUrl(streams.text("hlsManifestUrl"))
    hls?.let { manifest ->
        rows.put(JSONObject().put("format_id", "hls").put("protocol", "m3u8_native")
            .put("url", manifest).put("ext", "mp4").put("vcodec", "unknown").put("acodec", "unknown"))
    }
    // A table with only sound or only picture is incomplete. An explicit VOD
    // MPD can offer a whole programme without guessing any additional URL.
    // The dispatcher validates it and isolates its tracks from direct files.
    if (!live && hls == null && (direct.all { it.row.text("vcodec") == "none" } ||
            direct.all { it.row.text("acodec") == "none" })) {
        val manifest = streamUrl(streams.text("dashManifestUrl")) ?: return
        val path = youtubeHttps(manifest)?.rawPath ?: return
        if (path == "/api/manifest/dash" || path.startsWith("/api/manifest/dash/") || path.endsWith(".mpd", true)) {
            rows.put(JSONObject().put("format_id", "dash").put("protocol", "dash")
                .put("url", manifest).put("ext", "mp4").put("vcodec", "unknown").put("acodec", "unknown"))
        }
    }
}
