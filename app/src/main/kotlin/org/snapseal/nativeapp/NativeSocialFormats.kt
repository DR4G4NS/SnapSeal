package org.snapseal.nativeapp

import java.net.URI
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject

/** Only names of declared variants and their dimensions form an ID. Never persist a CDN URL as an ID. */
private data class SocialFormat(
    val label: String, val url: String, val width: Int, val height: Int, val hls: Boolean,
    val ext: String, val bitrate: Int, val bytes: Long, val codec: String
)

private val softSpaces = Regex("""[\s\p{Cc}\p{Cf}]+""")
private val nonVideoFile = Regex("""(?i)\.(?:html?|css|m?js|xml|json|zip|svgz?|jpe?g|avif|png|bmp|webp|gif|pdf|mpd|m4s|ts|mp3|m4a|aac|vtt|srt)(?:$|[;/])""")
private val unsafeField = Regex("""(?i)(?:^|[&;])(?:access_token|access_?key|token|auth|authorization|password|passwd|cookie|session(?:id)?|credential|api_?key|bearer|secret|jwt|sid|key)=""")
private val blockedMediaPath = Regex("""(?i)(?:^|/)(?:inbox|private|messages|login|signin|accounts|settings|auth|paywall|drm)(?:/|$)""")

internal fun socialText(raw: String): String = raw.replace(softSpaces, " ").trim().take(512)
internal fun JSONObject?.socialValue(vararg names: String): String {
    if (this == null) return ""
    for (name in names) {
        val item = opt(name)
        if (item is Number) return item.toString()
        if (item is String && item.isNotBlank() && item != "null") return item.trim()
    }
    return ""
}
internal fun JSONObject?.socialInt(vararg names: String) = socialValue(*names).toDoubleOrNull()?.toInt() ?: 0
internal fun JSONObject?.socialSeconds(seconds: String, millis: String = ""): Int {
    val s = socialValue(seconds)
    if (s.startsWith("P")) return runCatching { Duration.parse(s).seconds.coerceIn(0, 604800).toInt() }
        .getOrDefault(0)
    val n = s.toDoubleOrNull() ?: if (millis.isNotBlank()) (socialValue(millis).toDoubleOrNull() ?: 0.0) / 1000 else 0.0
    return n.toInt().takeIf { it in 1..604800 } ?: 0
}

internal fun SocialPost.asset(raw: String?): String? {
    val url = publicAsset(raw) ?: return null
    if (linkIn(url) != url) return null
    val uri = URI(url)
    val host = uri.host.lowercase()
    if (uri.port !in listOf(-1, 443) || !site.assets.any { host == it || host.endsWith(".$it") }) return null
    if (uri.path.isNullOrBlank() || uri.path == "/" || blockedMediaPath.containsMatchIn(uri.path) ||
        uri.fragment != null || unsafeField.containsMatchIn(uri.query.orEmpty())) return null
    return url
}

internal class SocialVideo(private val page: SocialPage) {
    var title = ""
    var author = ""
    var image = ""
    var seconds = 0
    var description = ""
    var silent = false
    private val formats = linkedMapOf<String, SocialFormat>()
    private var manifest: List<JSONObject> = emptyList()

    fun dash(xml: String, position: Int = 1) {
        manifest = page.post.inlineDash(xml, position)
    }

    fun add(label: String, raw: String?, width: Int = 0, height: Int = 0, bitrate: Int = 0,
            size: Long = 0, codec: String = "", type: String = "") {
        if (formats.size >= 40) return
        val post = page.post
        val url = post.asset(raw) ?: return
        val uri = URI(url)
        val path = uri.path.lowercase()
        val mime = type.substringBefore(';').trim().lowercase()
        if (mime.contains("drm")) throw ProtectedMedia()
        if (nonVideoFile.containsMatchIn(path) || mime.startsWith("audio/") || mime.startsWith("image/") ||
            mime in setOf("application/dash+xml", "text/html", "application/javascript")) return
        if (post.site == SocialSite.X && uri.host.lowercase() != "video.twimg.com") return
        if (post.site == SocialSite.BLUESKY && uri.host.lowercase() != "video.bsky.app") return
        val host = uri.host.lowercase()
        if (post.site.owns(host)) {
            if (socialPost(url) != null) return
            // A public post can point back to an HTML player. Never expose it as an MP4.
            if (host.removePrefix("www.").removePrefix("m.") in post.site.origins &&
                path.substringAfterLast('.') !in setOf("mp4", "m3u8", "webm", "m4v")) return
        }
        val hls = ".m3u8" in path || mime.contains("mpegurl") || mime == "hls"
        val ext = when {
            hls -> "mp4"
            path.endsWith(".webm") || mime == "video/webm" -> "webm"
            else -> "mp4"
        }
        val entry = SocialFormat(label.lowercase().replace(Regex("[^a-z0-9_-]"), "-").take(32),
            url, width.takeIf { it in 1..16384 } ?: 0, height.takeIf { it in 1..16384 } ?: 0, hls,
            ext, bitrate.coerceIn(0, 1_000_000), size.takeIf { it in 1..100_000_000_000L } ?: 0L,
            codec.lowercase().takeIf { it.matches(Regex("[a-z0-9._-]{2,32}")) }.orEmpty())
        val old = formats[url]
        if (old == null || (entry.height > 0 && old.height == 0)) formats[url] = entry
    }

    fun json(): JSONObject? {
        if (formats.isEmpty() && manifest.isEmpty()) return null
        val post = page.post
        val list = JSONArray()
        val seen = mutableMapOf<String, Int>()
        val identified = manifest.mapTo(hashSetOf()) { it.text("url") }
        for (row in formats.values) {
            if (row.url in identified) continue
            val protocol = if (row.hls) "m3u8_native" else "https"
            val base = "social-" + post.site.tag + "-" + (if (row.hls) "hls" else "http") +
                "-" + row.height + "-" + row.label
            val count = (seen[base] ?: 0) + 1
            seen[base] = count
            val id = if (count == 1) base else "$base-$count"
            list.put(JSONObject().put("format_id", id).put("protocol", protocol)
                .put("ext", row.ext).put("url", row.url).apply {
                    if (row.width > 0) put("width", row.width)
                    if (row.height > 0) put("height", row.height)
                    if (row.bitrate > 0) put("tbr", row.bitrate)
                    if (row.bytes > 0 && !row.hls) put("filesize", row.bytes)
                    if (row.codec.isNotBlank()) put("vcodec", row.codec)
                    if (silent && !row.hls) put("acodec", "none")
                })
        }
        for (track in manifest) list.put(track)
        val cover = post.asset(image) ?: post.asset(page.meta("og:image")).orEmpty()
        val name = socialText(title).ifBlank { page.title }.ifBlank { URI(post.url).host + " · " + post.id }
        return JSONObject().put("id", post.id).put("extractor", "NativeSocial").put("webpage_url", post.url)
            .put("title", name).put("thumbnail", cover)
            .put("uploader", socialText(author).ifBlank { post.author })
            .put("duration", seconds.takeIf { it in 1..604800 } ?: 0)
            .put("description", socialText(description)).put("formats", list)
    }
}

internal fun SocialPage.album(count: Int, read: (Int) -> SocialVideo?): JSONObject? {
    if (count !in 1..100) return null
    val entries = JSONArray()
    for (i in 0 until count) {
        val video = read(i)?.json() ?: continue
        entries.put(video.put("playlist_index", i + 1))
    }
    val first = entries.optJSONObject(0) ?: return null
    return JSONObject().put("extractor", "NativeSocial").put("webpage_url", post.url)
        .put("id", post.id).put("_type", "multi_video")
        .put("title", first.socialValue("title")).put("uploader", first.socialValue("uploader"))
        .put("thumbnail", first.socialValue("thumbnail")).put("playlist_count", count).put("entries", entries)
}
