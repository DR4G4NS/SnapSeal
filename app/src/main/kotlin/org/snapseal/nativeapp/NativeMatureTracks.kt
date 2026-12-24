package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Element

private val quality = Regex("""(?i)^(?:[0-9]{2,5}x)?([0-9]{2,4})p?(?:[0-9]{2})?(?:\s+(?:hd|sd|uhd))?$""")
private val unsupportedEndpoint = Regex(
    """(?i)(?:^|/)(?:api|xhr|iframe|redirect|embed|player|playerconfig|metadata|preview|trailer|teaser|track|ad|ads|drm|license|protected|age[-_]?gate)(?:/|$)"""
)
private val excludedVariant = Regex("""(?i)(?:^|[/._-])(?:preview|trailer|teaser|advert|sponsored)(?:$|[/._-])""")
private val indirect = Regex("""(?i)(?:^|[&;])(?:url|target|redirect(?:_uri)?|next|destination|return_?to|callback)=""")
private val mediaTypes = mapOf(
    "mp4" to "mp4", "video/mp4" to "mp4", "video/webm" to "webm", "webm" to "webm",
    "hls" to "m3u8", "m3u8" to "m3u8", "application/x-mpegurl" to "m3u8",
    "application/vnd.apple.mpegurl" to "m3u8", "audio/mpeg" to "mp3", "audio/mp4" to "m4a"
)

private fun height(value: String) = quality.matchEntire(value.trim())?.groupValues?.get(1)?.toIntOrNull()
    ?.takeIf { it in 90..8640 } ?: 0

/** Accept only explicit media links from the chosen player. No probing, URL reconstruction or cookies. */
internal class MatureTracks(private val post: MaturePost) {
    private data class Track(val url: String, val ext: String, val height: Int, val width: Int, val audio: Boolean)
    private val tracks = linkedMapOf<String, Track>()
    var title: String = ""
    var duration: Int = 0
    val empty get() = tracks.isEmpty()

    fun add(raw: String, label: String = "", mime: String = "", width: Int = 0, audio: Boolean = false): Boolean {
        if (tracks.size >= 24 || raw.isBlank() || raw.length > 8192 || '\\' in raw) return false
        val resolved = runCatching { post.page.resolve(raw.trim()).toString() }.getOrNull() ?: return false
        val url = screenAsset(resolved) ?: return false
        val uri = URI(url)
        if (uri.port !in listOf(-1, 443) || uri.rawFragment != null || uri.path.isNullOrBlank() ||
            uri.rawPath.contains("%2f", true) || uri.rawPath.contains("%5c", true) ||
            maturePrivateQuery(uri.query) || indirect.containsMatchIn(uri.query.orEmpty()) ||
            unsupportedEndpoint.containsMatchIn(uri.path) ||
            uri.path.split('/').any { it == ".." } || excludedVariant.containsMatchIn(uri.path)) return false
        val otherSite = NativeMature.name(uri.host)
        if (otherSite != null && otherSite != post.site) return false
        val type = mime.substringBefore(';').trim().lowercase()
        if (type.contains("drm")) throw ProtectedMedia()
        val expected = mediaTypes[type]
        if (expected == null && type.isNotEmpty() && type != "application/octet-stream") return false
        val file = uri.path.substringAfterLast('/')
        if (file.isBlank()) return false
        val suffix = file.substringAfterLast('.', "").lowercase()
        val ext = when (suffix) {
            "mp4", "m3u8", "webm", "m4a", "mp3" -> suffix
            "m4v" -> "mp4"
            "" -> if (otherSite == null || uri.host.startsWith("cdn.")) expected ?: return false else return false
            else -> return false
        }
        if (expected != null && ext != expected) return false
        if (audio != (ext == "mp3" || ext == "m4a") || audio && post.site != "Erome") return false
        val row = Track(url, ext, if (audio) 0 else height(label), width.takeIf { it in 1..16384 } ?: 0, audio)
        val old = tracks[url]
        if (old == null || old.height == 0 && row.height > 0) tracks[url] = row
        return true
    }

    fun html(node: Element) {
        val audio = node.normalName() == "audio"
        val children = listOf(node) + node.select("source").take(24)
        for (tag in children) {
            if (!tag.matureContent()) continue
            if (tag !== node && (tag.hasAttr("data-video-id") || tag.hasAttr("itemscope")) &&
                post.playerIdentity(tag) == false) continue
            val label = listOf("label", "data-quality", "res", "data-res", "height")
                .firstNotNullOfOrNull { tag.attr(it).takeIf { value -> height(value) > 0 } }.orEmpty()
            val mime = tag.attr("type")
            for (field in listOf("src", "data-src", "data-video-src", "data-source", "data-lazy-src", "data-file")) {
                if (add(tag.attr(field), label, mime, tag.attr("width").toIntOrNull() ?: 0, audio)) break
            }
        }
        if (duration == 0) duration = node.attr("data-duration").toIntOrNull() ?: 0
    }

    fun merge(other: MatureTracks) {
        for ((url, track) in other.tracks) {
            if (tracks.size >= 24) break
            val previous = tracks[url]
            if (previous == null || previous.height == 0 && track.height > 0) tracks[url] = track
        }
        if (duration == 0) duration = other.duration
    }

    fun json(defaultTitle: String): JSONObject? {
        if (empty) return null
        val formats = JSONArray()
        val occurrences = tracks.values.groupingBy { (it.ext == "m3u8") to it.height }.eachCount()
        for (row in tracks.values) {
            val hls = row.ext == "m3u8"
            val protocol = if (hls) "m3u8_native" else "https"
            val base = "web-$protocol-" + row.height
            // Same-quality alternatives are identified by their own declared file.
            // Reordering them cannot redirect a saved choice to another URL.
            val suffix = if (occurrences[hls to row.height] == 1) "0" else manifestId(post.site, post.id, row.url)
            formats.put(JSONObject().put("format_id", "$base-$suffix")
                .put("ext", if (hls) "mp4" else row.ext).put("url", row.url).put("protocol", protocol)
                .apply {
                    if (row.height > 0) put("height", row.height)
                    if (row.width > 0) put("width", row.width)
                    if (row.audio) put("vcodec", "none")
                })
        }
        return JSONObject().put("title", socialText(title).ifBlank { defaultTitle }.take(200))
            .put("extractor", post.site).put("duration", duration.takeIf { it in 1..604800 } ?: 0)
            .put("formats", formats)
    }
}
