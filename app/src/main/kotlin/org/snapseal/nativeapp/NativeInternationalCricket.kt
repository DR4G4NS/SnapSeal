package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.nodes.Document

/** ICC puts the selected match in a VideoObject and may also serialize a
 * list of other matches. Do not walk that list or infer a file from a slug. */
internal object NativeInternationalCricket {
    private const val domain = "icc-cricket.com"
    private val pages = setOf(domain, "www.$domain", "m.$domain")
    private val media = pages + setOf("media.$domain", "vod-i-01-icc-we.akamaized.net")
    private val matchPath = Regex("""/videos/([A-Za-z0-9_-]{3,230})/?""")
    private val campaign = Regex("""utm_(?:source|medium|campaign|term|content)=[A-Za-z0-9._-]{1,120}""")

    private fun owns(uri: URI) = uri.host?.lowercase() in pages

    private fun publication(uri: URI): String? {
        if (!owns(uri) || uri.scheme != "https" || uri.port !in setOf(-1, 443) || uri.rawUserInfo != null ||
            uri.rawFragment != null || uri.rawQuery?.split('&')?.any { !campaign.matches(it) } == true)
            return null
        return matchPath.matchEntire(uri.rawPath)?.groupValues?.get(1)
    }

    fun redirect(original: String, next: String): Boolean {
        val from = URI(original)
        val to = URI(next)
        if (!owns(from) && !owns(to)) return true
        val slug = publication(from) ?: return false
        return publication(to) == slug
    }

    /** Reuse the exact declared address in memory. The key retained by the
     * queue is the same json-N or element-N index that PageMedia assigned. */
    private fun asset(page: URI, raw: String, mime: String): String? {
        val absolute = runCatching { page.resolve(raw.trim()).toString() }.getOrNull() ?: return null
        val address = mediaUrl(absolute, mime) ?: return null
        val uri = URI(address)
        if (uri.host.lowercase() !in media || !publicVideoPath(uri) || uri.port !in setOf(-1, 443) ||
            uri.rawFragment != null || linkIn(address) != address || uri.path.split('/').any { it == "." || it == ".." })
            return null
        val type = mime.substringBefore(';').trim().lowercase()
        val valid = when (uri.path.substringAfterLast('.', "").lowercase()) {
            "m3u8" -> type in setOf("", "application/vnd.apple.mpegurl", "application/x-mpegurl")
            "mpd" -> type in setOf("", "application/dash+xml")
            "mp4", "webm" -> type.isEmpty() || type == "video/${uri.path.substringAfterLast('.').lowercase()}"
            else -> false
        }
        return address.takeIf { valid }
    }

    fun sources(page: URI, doc: Document, structured: List<Pair<Int, JSONObject>>): List<PageSource>? {
        if (!owns(page)) return null
        val slug = publication(page) ?: return emptyList()
        fun matches(raw: String): Boolean {
            val target = runCatching { page.resolve(raw.trim()) }.getOrNull() ?: return false
            return publication(target) == slug
        }
        val canonical = doc.select("link[rel=canonical][href]").map { it.attr("href") } +
            doc.select("meta[property=og:url][content],meta[name=og:url][content]").map { it.attr("content") }
        if (canonical.size !in 1..12 || canonical.any { !matches(it) }) return emptyList()
        val title = socialText(doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty()
            .ifBlank { doc.title() }).take(200)
        val image = screenAsset(doc.selectFirst("meta[property=og:image]")?.attr("content")).orEmpty()
        val author = socialText(doc.selectFirst("meta[name=author]")?.attr("content").orEmpty()).take(120)
        val exact = doc.declaredVideos().filter { it.identity(slug, ::matches) == true }
        if (exact.isNotEmpty()) {
            for (entry in exact) entry.check()
            val video = exact.first().video
            if (exact.any { !sameMusicDeclaration(video, it.video) } || video.currentBroadcast()) return emptyList()
            val index = structured.firstOrNull { sameMusicDeclaration(it.second, video) }?.first ?: return emptyList()
            val address = asset(page, video.socialValue("contentUrl"), video.socialValue("encodingFormat"))
                ?: return emptyList()
            val name = socialText(video.socialValue("name").ifBlank { title }).take(200)
            val thumb = screenAsset(video.optJSONArray("thumbnailUrl")?.optString(0) ?:
                video.socialValue("thumbnailUrl")) ?: image
            return listOf(PageSource("json-$index", address, name, thumb, author,
                height = video.socialInt("height").takeIf { it in 90..8640 } ?: 0,
                seconds = video.socialSeconds("duration")))
        }

        // A visible player must be attached to this exact article. The page
        // can contain a carousel or an unrelated auto-playing clip as well.
        val access = PageAccess(page)
        val selected = doc.select("video").filter {
            !it.unrelatedVideo() && access.belongs(it) &&
                it.closest("[data-video-slug]")?.attr("data-video-slug") == slug
        }.singleOrNull() ?: return emptyList()
        selected.checkPressControls()
        val player = selected.htmlPlayer(access)
        val tags = doc.select("video[src],audio[src],video source[src],audio source[src]")
        val results = mutableListOf<PageSource>()
        for ((index, tag) in tags.take(32).withIndex()) {
            if (tag.closest("video") !== selected || tag.unrelatedVideo() || !access.belongs(tag)) continue
            tag.checkPressControls()
            val type = tag.attr("type").substringBefore(';').trim().lowercase()
            val url = asset(page, tag.attr("src"), type) ?: continue
            if (results.none { it.url == url }) {
                val html = HtmlSource(player, type, tag.sourceHeight())
                results.add(PageSource("element-$index", url, title, image, author, html = html))
            }
            if (results.size > 16) throw NativeLimit()
        }
        return results
    }
}
