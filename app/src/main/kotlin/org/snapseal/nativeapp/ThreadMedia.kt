package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

/** Select the post named by this public permalink, never media from the surrounding timeline. */
internal object ThreadMedia {
    private val permalink = Regex("""^/@([A-Za-z0-9_.]{1,64})/post/([A-Za-z0-9_-]{3,64})/?$""")
    private val domains = listOf("threads.com", "threads.net")
    private val cdns = listOf("fbcdn.net", "cdninstagram.com")

    private fun cdnUrl(raw: String) = publicAsset(raw)?.takeIf { link ->
        val host = URI(link).host.lowercase()
        cdns.any { host.endsWith(".$it") } && linkIn(link) == link
    }

    fun belongsToSite(page: URI): Boolean {
        val host = page.host?.lowercase() ?: return false
        return domains.any { host == it || host.endsWith(".$it") }
    }

    private fun identity(page: URI): MatchResult? {
        if (page.scheme != "https" || page.userInfo != null || page.port !in listOf(-1, 443)) return null
        val host = page.host?.lowercase() ?: return null
        if (host.removePrefix("www.") !in domains && host.removePrefix("m.") !in domains) return null
        return permalink.matchEntire(page.rawPath)
    }

    fun isPost(page: URI) = identity(page) != null

    fun samePost(first: URI, second: URI): Boolean {
        val a = identity(first)?.groupValues ?: return false
        val b = identity(second)?.groupValues ?: return false
        return a[1].equals(b[1], true) && a[2] == b[2]
    }

    /** Embedded URLs may name the same post on either publishing domain. The
     * frame itself is never opened, only its public post with a checked identity. */
    fun frame(uri: URI): EmbedTarget? {
        if (!belongsToSite(uri)) return null
        val address = uri.toString().substringBefore('#').substringBefore('?').trimEnd('/').removeSuffix("/embed")
        val post = URI(address)
        if (!isPost(post)) return null
        val key = post.rawPath.substringAfter("/@").substringBefore('/').lowercase() + "/" +
            post.rawPath.substringAfter("/post/")
        return EmbedTarget(EmbedService.THREADS, key, address)
    }

    fun parse(page: URI, document: Document, pictures: PostPictures? = null): List<PageSource> {
        val match = identity(page) ?: return emptyList()
        val (username, code) = match.destructured
        val post = document.select("script[type=application/json]").asSequence()
            .map { it.data() }.filter { it.length < 640000 && code in it &&
                ("video_versions" in it || "carousel_media" in it || "image_versions2" in it) }
            .take(8).mapNotNull { raw ->
                val data = runCatching { JSONObject(raw) }.getOrNull() ?: return@mapNotNull null
                find(data.optJSONArray("require"), username, code)
            }.firstOrNull() ?: return emptyList()
        socialGuard(post)
        socialGuard(post.optJSONObject("user"))
        val caption = post.optJSONObject("caption")?.text("text").orEmpty().trim().take(200)
        val pieces = post.optJSONArray("carousel_media")?.takeIf { it.length() > 0 }
        val count = pieces?.length() ?: 1
        return (0 until minOf(count, 20)).mapNotNull { index ->
            val video = if (pieces == null) post else pieces.optJSONObject(index) ?: return@mapNotNull null
            socialGuard(video)
            socialGuard(video.optJSONObject("user"))
            if (pictures != null) video.postImage { url ->
                SocialPost(SocialSite.INSTAGRAM, page.toString(), code).asset(url)
            }?.let { image ->
                pictures.add(page.toString(), index + 1, image, caption, "@$username")
                return@mapNotNull null
            }
            if (video.optInt("media_type") != 2) return@mapNotNull null
            val variants = video.optJSONArray("video_versions").items()
            variants.forEach(::socialGuard)
            val variant = variants.sortedByDescending { it.optInt("width") }
                .firstOrNull { cdnUrl(it.text("url")) != null } ?: return@mapNotNull null
            val file = variant.text("url")
            val image = video.optJSONObject("image_versions2")?.optJSONArray("candidates")
                .items().firstNotNullOfOrNull { cdnUrl(it.text("url")) }.orEmpty()
            PageSource("threads-$index", file, caption.ifBlank { "Threads · @$username" }, image, "@$username",
                if (count > 1) index + 1 else 0, variant.optInt("height").coerceIn(0, 16384),
                video.optInt("video_duration").coerceIn(0, 864000))
        }.distinctBy { it.url }
    }

    private fun PageSource.confirmed() = position in 0..20 &&
        key == "threads-${(position - 1).coerceAtLeast(0)}" && cdnUrl(url) != null

    /** Reuse the public post parser for a single article frame. A carousel with
     * intervening images keeps its original video slots on the outer article. */
    internal suspend fun embedded(
        target: EmbedTarget,
        read: suspend (String) -> List<PageSource> = { PageMedia.sources(it) }
    ): JSONObject? {
        val page = embedUri(target.url) ?: return null
        if (target != frame(page)) return null
        val sources = read(target.url)
        if (sources.size !in 1..20 || sources.any { !it.confirmed() } ||
            sources.map { it.position }.distinct().size != sources.size ||
            sources.size > 1 && sources.any { it.position == 0 }) return null
        val rows = sources.map { source ->
            val format = JSONObject().put("format_id", source.key).put("url", source.url)
                .put("protocol", "https").put("ext", "mp4").put("height", source.height)
            JSONObject().put("title", source.title).put("thumbnail", cdnUrl(source.image).orEmpty())
                .put("uploader", source.author).put("duration", source.seconds).put("id", source.key)
                .put("formats", JSONArray().put(format))
                .apply { if (source.position > 0) put("playlist_index", source.position) }
        }
        val data = if (sources.singleOrNull()?.position == 0) rows.single() else
            JSONObject().put("title", sources.first().title).put("entries", JSONArray(rows))
        data.identifyManualPlayer("native-manual-" + manifestId("threads", target.key))
        return data
    }

    /** Preserve the original carousel positions even if photos or removed entries separate the videos.
     * Only a permalink and a slot identifier reach the queue. Re-resolve the public CDN on each save.
     */
    internal fun carousel(sources: List<PageSource>, page: String, requested: Int, convert: Boolean): Media? {
        if (!isPost(URI(page))) return null
        val parts = sources.filter { it.position > 0 && (requested == 0 || it.position == requested) }
            .mapNotNull { source ->
                if (!source.confirmed()) return@mapNotNull null
                val data = JSONObject().put("title", "${fileTitle(source.title).take(62)} · ${source.position}")
                    .put("thumbnail", source.image).put("uploader", source.author)
                    .put("url", source.url).put("protocol", "https").put("ext", "mp4")
                    .put("height", source.height).put("duration", source.seconds).put("format_id", "best")
                val item = Metadata.read(data, page, convert)
                val clip = item.clip.copy(itemIndex = source.position, pageSource = source.key)
                item.copy(clip = clip, formats = item.formats.map { it.forClip(clip) },
                    additional = item.additional.map { it.forClip(clip) })
            }
        val head = parts.firstOrNull() ?: return null
        return if (parts.size == 1) head else head.copy(parts = parts)
    }

    private fun find(root: JSONArray?, username: String, code: String): JSONObject? {
        var budget = 16_000
        fun visit(value: Any?, depth: Int): JSONObject? {
            if (--budget < 0 || depth > 25) return null
            when (value) {
                is JSONObject -> {
                    if (value.text("code") == code &&
                        value.optJSONObject("user")?.text("username").equals(username, true) &&
                        (value.has("video_versions") || value.has("carousel_media") || value.has("image_versions2"))) return value
                    val keys = value.keys()
                    while (keys.hasNext() && budget > 0)
                        visit(value.opt(keys.next()), depth + 1)?.let { return it }
                }
                is JSONArray -> for (index in 0 until value.length()) {
                    if (budget <= 0) break
                    visit(value.opt(index), depth + 1)?.let { return it }
                }
            }
            return null
        }
        return visit(root, 0)
    }
}
