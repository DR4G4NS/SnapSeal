package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

/** One named player is one publication. Qualities never cross the videoId boundary. */
internal data class WixQuality(val url: String, val height: Int)

private val wixVideoId = Regex("[A-Za-z0-9_-]{6,96}")

internal fun Document.wixSources(access: PageAccess, cover: String, author: String): List<PageSource> {
    val pages = linkedMapOf<String, PageSource>()
    for (item in select("wix-video[data-video-info]").take(8)) {
        val video = item.select("video[aria-label]").singleOrNull() ?: continue
        if (!access.belongs(video) || hiddenMediaElement(video) || video.closest("[inert]") != null) continue
        val title = video.attr("aria-label").trim().take(200)
        if (title.isBlank()) continue
        val raw = item.attr("data-video-info").trim()
        if (raw.length !in 2..65_536) continue
        val player = socialJson(raw) as? JSONObject ?: continue
        val id = player.text("videoId")
        if (!wixVideoId.matches(id) || player.text("videoFormat") != "mp4") continue
        socialGuard(player)
        val qualities = player.optJSONArray("qualities") ?: continue
        if (qualities.length() !in 1..64) continue
        val variants = qualities.items().mapNotNull { option ->
            val height = option.text("quality").removeSuffix("p").toIntOrNull() ?: return@mapNotNull null
            val path = option.text("url")
            if (height !in 100..4320 || path != "video/$id/${height}p/mp4/file.mp4") return@mapNotNull null
            socialGuard(option)
            val url = mediaUrl("https://video.wixstatic.com/$path", "video/mp4") ?: return@mapNotNull null
            if (linkIn(url) != url) return@mapNotNull null
            WixQuality(url, height)
        }
        if (variants.isEmpty()) continue
        // Desktop and mobile layouts sometimes repeat the same player. Its stable key
        // remains valid after a reorder, and cannot bind to another video on refresh.
        val key = "native-wix-" + manifestId(id)
        val prior = pages[key]
        val options = (prior?.wix.orEmpty() + variants).distinctBy { it.height }.sortedByDescending { it.height }
        val best = options.first()
        pages[key] = PageSource(key, best.url, prior?.title ?: title, cover, author,
            height = best.height, wix = options)
    }
    return pages.values.toList()
}

/** The same formats drive the video quality menu, playback and the saved transfer selector. */
internal fun PageSource.wixMetadata(page: String): JSONObject {
    val formats = JSONArray()
    for (quality in wix) {
        formats.put(JSONObject().put("format_id", "$key-${quality.height}")
            .put("url", quality.url).put("protocol", "https").put("ext", "mp4")
            .put("height", quality.height).put("acodec", "unknown").put("vcodec", "unknown"))
    }
    return JSONObject().put("id", key).put("title", title).put("webpage_url", page)
        .put("thumbnail", image).put("uploader", author).put("duration", seconds)
        .put("extractor", "NativeWix").put("formats", formats)
}
