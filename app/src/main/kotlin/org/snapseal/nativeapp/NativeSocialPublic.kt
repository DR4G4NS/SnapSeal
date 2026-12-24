package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.nodes.Element

private val secondaryMedia = Regex(
    """(?i)(?:^|[\s_-])(?:ad|ads|promo|recommended|recommendations|related|suggestions|avatar|sponsored|comments|retweet|quote|feed|playlist)(?:$|[\s_-])"""
)
private val hiddenPlayer = Regex("""(?i)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)(?:\s*!important)?\s*(?:$|;)""")
private val publicHeight = Regex("""\.(\d{3,4})\.mp4$""", RegexOption.IGNORE_CASE)
private val videoTypes = setOf("video/mp4", "video/webm", "application/vnd.apple.mpegurl", "application/x-mpegurl")

/** Only a visible player in the exact post. Never choose a feed item, preview or recommendation. */
private fun SocialPage.selected(node: Element): Boolean {
    var current: Element? = node
    while (current != null) {
        if (current.hasAttr("hidden") || current.attr("aria-hidden").equals("true", true) ||
            current.normalName() in setOf("template", "noscript", "nav", "aside", "footer") ||
            secondaryMedia.containsMatchIn(current.className() + " " + current.id()) ||
            hiddenPlayer.containsMatchIn(current.attr("style"))) return false
        val id = if (post.site == SocialSite.X) current.attr("data-tweet-id") else current.attr("data-video-id")
        if (id.isNotEmpty() && id != post.id && !(post.site == SocialSite.VK &&
                id == post.id.substringAfter('_') && current.attr("data-owner-id") == post.id.substringBefore('_')))
            return false
        current = current.parent()
    }
    return true
}

private val namedPlayers = mapOf(
    SocialSite.FACEBOOK to listOf("data-video-id"),
    SocialSite.INSTAGRAM to listOf("data-shortcode", "data-media-shortcode"),
    SocialSite.TIKTOK to listOf("data-item-id", "data-aweme-id", "data-video-id")
)

/** Feed pages can keep a single visible video unrelated to their permalink.
 * Require a matching ID on the player or its containing publication. */
private fun SocialPage.namedPlayer(node: Element, keys: List<String>): Boolean {
    var named = false
    var current: Element? = node
    while (current != null) {
        for (field in keys) {
            if (!current.hasAttr(field)) continue
            if (current.attr(field) != post.id) return false
            named = true
        }
        current = current.parent()
    }
    if (!named || node.closest(".preview,.teaser,[data-is-preview=true],[data-is-live=true]") != null) return false
    if (node.closest("[data-private=true],[data-is-private=true],[data-download-allowed=false]," +
            "[data-allow-download=false],[data-no-download=true],[data-drm],[data-restricted=true]") != null)
        throw ProtectedMedia()
    return true
}

internal fun SocialPage.publicPlayer(): JSONObject? {
    if (!identified) return null
    val required = namedPlayers[post.site]
    if (required == null && post.site != SocialSite.VK && post.site != SocialSite.X) return null
    val result = SocialVideo(this)
    result.seconds = meta("video:duration").toIntOrNull() ?: 0
    fun accepted(tag: Element) = selected(tag) && (required == null || namedPlayer(tag, required))
    val main = document.select("video").filter { accepted(it) }.singleOrNull()
    if (main != null) {
        result.image = main.attr("poster")
        for (tag in listOf(main) + main.select("source").take(24)) {
            if (tag !== main && !accepted(tag)) continue
            val src = tag.attr("src").trim()
            if (src.isBlank()) continue
            val url = runCatching { URI(post.url).resolve(src).toString() }.getOrNull() ?: continue
            val path = runCatching { URI(url).path.orEmpty() }.getOrNull() ?: continue
            val mime = tag.attr("type").substringBefore(';').trim().lowercase()
            if (mime.isNotEmpty() && mime !in videoTypes) continue
            if (path.substringAfterLast('.').lowercase() !in setOf("mp4", "m4v", "webm", "m3u8")) continue
            val height = listOf("height", "data-quality", "label", "res").firstNotNullOfOrNull {
                tag.attr(it).trim().lowercase().removeSuffix("p").toIntOrNull()?.takeIf { n -> n in 90..8640 }
            } ?: publicHeight.find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            result.add("element", url, tag.attr("width").toIntOrNull() ?: 0, height, type = mime)
        }
    }
    if (post.site == SocialSite.X) {
        val source = meta("twitter:player:stream")
        val type = meta("twitter:player:stream:content_type").substringBefore(';').trim().lowercase()
        if (type in videoTypes && source.substringBefore('?').substringAfterLast('.').lowercase() in setOf("mp4", "m3u8"))
            result.add("twitter-player", source, type = type)
    }
    return result.json()
}

/** A VK publication can name one public YouTube iframe. The caller delegates once and passes
 * the actual restricted-mode flag. A missing ID or access gate never triggers an iframe request. */
internal fun SocialPage.vkYoutube(): String? {
    if (post.site != SocialSite.VK || !identified) return null
    val frames = document.select("iframe.vv_inline_video[src],iframe#vv_inline_video[src],.vv_inline_video iframe[src]")
        .filter { selected(it) && !it.hasAttr("srcdoc") }
    val frame = frames.singleOrNull() ?: return null
    val address = runCatching { URI(post.url).resolve(frame.attr("src")).toString() }.getOrNull() ?: return null
    val uri = URI(rememberedUrl(publicAsset(address) ?: return null) ?: return null)
    if (!uri.path.startsWith("/embed/") || uri.port !in listOf(-1, 443)) return null
    return NativeYouTube.page(address)?.url
}
