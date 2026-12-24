package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** Images explicitly attached to this post. Never infer an album from a video
 * thumbnail, the page's metadata image, avatars or the surrounding feed. */
internal class PostPictures {
    private val items = linkedMapOf<String, Clip>()
    val photos get() = items.values.toList()
    val hasImages get() = items.isNotEmpty()

    fun add(page: String, index: Int, raw: String?, caption: String, author: String) {
        if (items.size >= 60 || index !in 1..100) return
        val picture = photoUrl(raw, displayed = true) ?: return
        val name = socialText(caption).ifBlank { URI(page).host + " · " + index }
        items.putIfAbsent(picture, Clip(page, name, socialText(author), picture, itemIndex = index))
    }

    fun attach(media: Media?): Media? {
        if (items.isEmpty()) return media
        val first = items.values.first()
        val post = media ?: Media(first.copy(cover = "", itemIndex = 0), emptyList(), emptyList())
        return post.copy(photos = photos)
    }
}

internal fun SocialPage.picture(index: Int, raw: String?, caption: String, author: String) {
    val output = pictures ?: return
    if (post.slot > 0 && (post.slot != index || !post.photo)) return
    val url = post.asset(raw) ?: return
    val uri = URI(url)
    val host = uri.host.lowercase()
    if (post.site.owns(host) && host.removePrefix("www.").removePrefix("m.") in post.site.origins) return
    if (post.site == SocialSite.X && (host != "pbs.twimg.com" || !uri.path.startsWith("/media/"))) return
    output.add(post.url, index, url, caption.ifBlank { title }, author.ifBlank { post.author })
}

/** Both Instagram and Threads describe an ordered array of render sizes.
 * Only use the largest usable public version supplied for this image. */
internal fun JSONObject.postImage(accept: (String) -> String?): String? {
    if (socialInt("media_type") == 2 || optBoolean("is_video") ||
        (optJSONArray("video_versions")?.length() ?: 0) > 0 || socialValue("video_url", "video_dash_manifest").isNotEmpty()) return null
    if (socialInt("media_type") != 1 && !(has("is_video") && !optBoolean("is_video", true)) &&
        text("__typename") != "GraphImage") return null
    socialGuard(this)
    socialGuard(optJSONObject("owner"))
    socialGuard(optJSONObject("user"))
    val versions = optJSONObject("image_versions2")
    socialGuard(versions)
    val choices = versions?.optJSONArray("candidates") ?: optJSONArray("display_resources")
    var best: String? = null
    var width = -1
    if (choices != null) for (i in 0 until minOf(choices.length(), 24)) {
        val item = choices.optJSONObject(i) ?: continue
        socialGuard(item)
        val size = item.socialInt("width", "config_width").coerceIn(0, 32768)
        if (size <= width) continue
        val url = accept(item.socialValue("url", "src")) ?: continue
        best = photoUrl(url, displayed = true) ?: continue
        width = size
    }
    return best ?: accept(socialValue("display_url"))
}

internal fun SocialPage.imageSet(
    pictures: JSONArray?, text: String, author: String, itemUrls: (JSONObject) -> JSONArray?
) {
    if (pictures == null || pictures.length() !in 1..100 || this.pictures == null) return
    for (n in 0 until pictures.length()) {
        val row = pictures.optJSONObject(n) ?: continue
        socialGuard(row)
        val urls = itemUrls(row) ?: continue
        for (i in 0 until minOf(12, urls.length())) {
            val option = urls.optJSONObject(i)
            socialGuard(option)
            val raw = if (option != null) option.socialValue("url") else urls.optString(i)
            val safe = photoUrl(post.asset(raw), displayed = true) ?: continue
            picture(n + 1, safe, text, author)
            break
        }
    }
}
