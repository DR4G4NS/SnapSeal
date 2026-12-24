package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** Public Dailymotion publications only. Never derive a video ID from a profile
 * name or use a caller-provided metadata endpoint. */
internal object NativeDaily {
    private val hosts = setOf("dailymotion.com", "www.dailymotion.com", "m.dailymotion.com")
    private val resourceHosts = setOf("dailymotion.com", "dmcdn.net", "dailymotioncdn.com")
    private val reserved = setOf("search", "channel", "playlist", "videos", "login", "embed", "user", "profile")
    private val idPattern = Regex("[A-Za-z0-9]{3,18}")
    private val watch = Regex("""/(?:(?:embed|[a-z]{2}(?:-[a-zA-Z]{2})?)/)?video/([A-Za-z0-9]{3,18})(?:_[^/]*)?/?""")
    private val geo = Regex("""/player(?:/[A-Za-z0-9_-]{1,64})?\.html/?""")
    private val quality = Regex("""([1-9][0-9]{1,3})[pP]?""")
    private val language = Regex("""[a-zA-Z0-9_-]{1,32}""")
    private val accessError = Regex("""(?i)(?:private|forbidden|password|restricted|blocked|geo.?block|sensitive|premium|access.denied|login|authenticat|age.?limit|drm|consent|captcha|paywall)""")
    private val excludedPath = Regex("""(?i)(?:^|/)(?:private|login|auth|account|redirect|consent|embed|settings|drm|challenge|ads?)(?:[./]|$)""")
    private val forbiddenQuery = Regex("""(?i)(?:^|[&;])(?:access_?token|api_?key|secret|session(?:id)?|access_?key|redirect|password|pwd|private|auth|credentials|cookie)=""")
    private val disabled = listOf("protected_delivery", "is_password_protected", "private", "is_premium",
        "is_geoblocked", "has_paywall", "requires_subscription", "download_disabled")
    private val affirmative = setOf("1", "true", "yes", "enabled", "required")

    fun target(uri: URI): EmbedTarget? {
        val host = uri.host.lowercase()
        if (host !in hosts && host != "geo.dailymotion.com" && host != "dai.ly") return null
        if (uri.port !in listOf(-1, 443) || uri.userInfo != null || uri.scheme != "https" ||
            privateEmbedQuery(uri) || forbiddenQuery.containsMatchIn(uri.query.orEmpty())) return null
        val params = uri.query.orEmpty().split('&', ';').filter {
            it.substringBefore('=').lowercase() in setOf("video", "video_id", "id", "v")
        }
        if (params.size > 1) return null
        val query = params.singleOrNull()?.substringAfter('=', "")
        val id = when (host) {
            "geo.dailymotion.com" -> {
                if (!geo.matches(uri.rawPath) || params.singleOrNull()?.startsWith("video=") != true) return null
                query
            }
            "dai.ly" -> uri.rawPath.removePrefix("/").removeSuffix("/")
            else -> watch.matchEntire(uri.rawPath)?.groupValues?.get(1)
        } ?: return null
        if (!idPattern.matches(id) || id.lowercase() in reserved || query != null && query != id) return null
        return EmbedTarget(EmbedService.DAILY, id, "https://www.dailymotion.com/video/$id")
    }

    suspend fun read(
        url: String, fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text
    ): JSONObject? {
        val video = target(embedUri(url) ?: return null) ?: return null
        val path = "/player/metadata/video/${video.key}"
        val raw = fetch("https://www.dailymotion.com$path", 4_000_000, mapOf("Accept" to "application/json")) {
            val next = embedUri(it)
            next != null && next.host.lowercase() in hosts && next.rawPath == path
        }
        return metadata(video.key, JSONObject(raw))
    }

    private fun guard(row: JSONObject) {
        socialGuard(row)
        if (disabled.any { row.text(it).lowercase() in affirmative } ||
            row.text("visibility").lowercase() in setOf("private", "paid", "password")) throw ProtectedMedia()
    }

    private fun resource(value: String): String? {
        val url = publicAsset(value) ?: return null
        val uri = URI(url)
        val host = uri.host.lowercase()
        if (uri.port !in listOf(-1, 443) || uri.rawFragment != null || uri.path.isNullOrBlank() ||
            resourceHosts.none { host == it || host.endsWith(".$it") } ||
            excludedPath.containsMatchIn(uri.path) || forbiddenQuery.containsMatchIn(uri.query.orEmpty()) ||
            uri.path.split('/').any { it == ".." || it == "." }) return null
        return url.takeIf { linkIn(it) == it }
    }

    private fun artwork(data: JSONObject): String {
        for (key in listOf("thumbnails", "posters")) {
            val pictures = data.optJSONObject(key) ?: continue
            listOf("480", "360", "720").firstNotNullOfOrNull { resource(pictures.text(it)) }?.let { return it }
            pictures.keys().asSequence().take(24).firstNotNullOfOrNull { resource(pictures.text(it)) }?.let { return it }
        }
        return ""
    }

    private fun captions(data: JSONObject): JSONObject {
        val tracks = data.optJSONObject("subtitles")?.optJSONObject("data") ?: return JSONObject()
        val list = JSONObject()
        for (key in tracks.keys().asSequence().take(64)) {
            if (!language.matches(key)) continue
            val track = tracks.optJSONObject(key) ?: continue
            guard(track)
            val links = track.optJSONArray("urls") ?: continue
            val url = (0 until minOf(16, links.length())).firstNotNullOfOrNull { i ->
                resource(links.optString(i))?.takeIf { URI(it).path.endsWith(".vtt", true) }
            } ?: continue
            list.put(key, JSONArray().put(JSONObject().put("url", url).put("ext", "vtt")
                .put("name", socialText(track.text("label")).take(128))))
        }
        return list
    }

    private fun format(key: String, item: JSONObject, live: Boolean): JSONObject? {
        guard(item)
        val url = resource(item.text("url")) ?: return null
        val type = item.text("type").substringBefore(';').trim().lowercase()
        val suffix = URI(url).path.substringAfterLast('.', "").lowercase()
        val protocol = when (type) {
            "application/x-mpegurl", "application/vnd.apple.mpegurl", "application/mpegurl",
            "audio/mpegurl", "audio/x-mpegurl" -> "m3u8_native"
            "application/dash+xml" -> "dash"
            else -> "https"
        }
        if (live && protocol != "m3u8_native") return null
        val sound = type in setOf("audio/mp4", "audio/aac", "audio/mpeg", "audio/ogg") ||
            key == "stream_audio_url" || key == "audio"
        val ext = when {
            protocol != "https" -> "mp4"
            type == "video/mp4" && !sound -> "mp4"
            type == "video/webm" && !sound -> "webm"
            type == "audio/mp4" -> "m4a"
            type == "audio/aac" -> "aac"
            type == "audio/mpeg" -> "mp3"
            type == "audio/ogg" -> "ogg"
            sound && type.isBlank() && suffix in setOf("mp3", "m4a", "aac", "ogg") -> suffix
            else -> return null
        }
        if (sound && protocol != "https") return null
        val height = quality.matchEntire(key)?.groupValues?.get(1)?.toInt()?.takeIf { it in 90..8640 }
        val measured = item.optInt("height").takeIf { it in 90..8640 }
        if (!sound && height != null && measured != null && height != measured) return null
        val level = if (sound) 0 else height ?: measured ?: 0
        val lang = item.socialValue("language", "lang").takeIf(language::matches).orEmpty()
        val id = "daily-$level-$ext-$protocol" + if (lang.isEmpty()) "" else "-$lang"
        val result = JSONObject().put("format_id", id).put("url", url).put("protocol", protocol)
            .put("height", level).put("ext", ext)
        if (sound) result.put("vcodec", "none")
        if (item.has("has_audio") && !item.optBoolean("has_audio", true)) {
            if (sound) return null
            result.put("acodec", "none")
        }
        if (lang.isNotBlank()) result.put("language", lang)
        item.optInt("width").takeIf { it in 1..16384 }?.let { result.put("width", it) }
        item.optLong("filesize").takeIf { protocol == "https" && it in 1..100_000_000_000L }
            ?.let { result.put("filesize", it) }
        item.optInt("bitrate").takeIf { it in 1_000..500_000_000 }
            ?.let { result.put(if (sound) "abr" else "tbr", it / 1000) }
        return result
    }

    /** Stable selectors use the quality, language and container. Duplicate mirrors
     * of one quality are not separate files. The URLs remain in the in-memory table. */
    fun metadata(id: String, data: JSONObject): JSONObject? {
        if (!idPattern.matches(id) || data.text("id") != id) return null
        guard(data)
        if (data.has("error") && !data.isNull("error")) {
            val error = data.optJSONObject("error")
            if (error != null) guard(error)
            if (error?.optInt("code") in setOf(401, 403, 451) ||
                accessError.containsMatchIn(data.text("error").take(2000))) throw ProtectedMedia()
            return null
        }
        val live = data.text("mode").equals("live", true) || data.optBoolean("is_live")
        val rows = data.optJSONObject("qualities") ?: JSONObject()
        if (rows.length() > 32) throw NativeLimit()
        val seen = mutableSetOf<String>()
        val variants = linkedMapOf<String, JSONObject>()
        fun add(key: String, item: JSONObject) {
            val row = format(key, item, live) ?: return
            val selector = row.text("format_id")
            if (selector !in variants && seen.add(row.text("url"))) variants[selector] = row
        }
        for (key in rows.keys().asSequence().sorted()) {
            val entries = rows.optJSONArray(key) ?: continue
            if (entries.length() > 16) throw NativeLimit()
            for (item in entries.items()) add(key, item)
        }
        (data.opt("stream_audio_url") as? String)?.let { add("stream_audio_url", JSONObject().put("url", it)) }
        if (variants.isEmpty()) return null
        return JSONObject().put("id", id).put("extractor", "NativeDaily")
            .put("webpage_url", "https://www.dailymotion.com/video/$id")
            .put("title", socialText(data.text("title"))).put("duration", data.optInt("duration").coerceIn(0, 604800))
            .put("description", data.text("description").take(12_000)).put("thumbnail", artwork(data))
            .put("uploader", socialText(data.optJSONObject("owner").socialValue("screenname", "username", "name")))
            .put("view_count", data.optLong("views_total").coerceAtLeast(0L)).put("is_live", live)
            .put("subtitles", captions(data)).put("formats", JSONArray(variants.values))
    }
}
