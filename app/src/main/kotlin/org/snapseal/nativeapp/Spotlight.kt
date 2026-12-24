package org.snapseal.nativeapp

import java.net.URI
import org.jsoup.nodes.Document
import org.json.JSONObject

/** Only the public player for this exact Spotlight. Never select another clip from the feed. */
internal object Spotlight {
    private val path = Regex("""^/(?:@[a-zA-Z0-9_.-]{1,64}/)?spotlight/([a-zA-Z0-9_-]{12,192})/?$""")
    fun id(url: String): String? {
        val uri = runCatching { URI(screenAsset(url) ?: return null) }.getOrNull() ?: return null
        if (uri.host.lowercase() !in setOf("snapchat.com", "www.snapchat.com") || uri.port !in setOf(-1, 443)) return null
        return path.matchEntire(uri.rawPath)?.groupValues?.get(1)
    }

    fun publicMovie(raw: String): Boolean {
        val file = URI(screenAsset(raw) ?: return false)
        return file.host == "cf-st.sc-cdn.net" && file.path.startsWith("/d/") && file.port in setOf(-1, 443)
    }

    fun metadata(page: String, source: PageSource, length: Long, convert: Boolean): Media {
        require(source.key == "spotlight-${id(page) ?: error("Spotlight")}" && publicMovie(source.url))
        val data = JSONObject().apply {
            put("url", source.url)
            put("protocol", "https")
            put("ext", "mp4")
            put("format_id", "mp4")
            put("filesize", length)
            put("height", source.height)
            put("title", source.title)
            put("thumbnail", source.image)
        }
        val item = Metadata.read(data, page, convert)
        return item.copy(clip = item.clip.copy(pageSource = source.key),
            formats = item.formats.map { it.copy(pageSource = source.key) },
            additional = item.additional.map { it.copy(pageSource = source.key) })
    }

    fun sources(page: URI, document: Document): List<PageSource> {
        val post = id(page.toString()) ?: return emptyList()
        fun meta(key: String) = document.selectFirst("meta[property=$key],meta[name=$key]")
            ?.attr("content").orEmpty()
        val names = listOfNotNull(document.selectFirst("link[rel=canonical]")?.absUrl("href"),
            meta("og:url").ifBlank { null })
        if (names.isEmpty() || names.any { id(it) != post }) return emptyList()
        if (!meta("og:video:type").equals("video/mp4", ignoreCase = true)) return emptyList()
        val url = screenAsset(meta("og:video:secure_url").ifBlank { meta("og:video") }) ?: return emptyList()
        if (!publicMovie(url)) return emptyList()
        val player = document.select("video[src],video source[src]").any {
            it.closest("[hidden],[aria-hidden=true],template") == null && it.absUrl("src") == url
        }
        if (!player) return emptyList()
        val name = meta("og:title").take(160).ifBlank { "Spotlight" }
        return listOf(PageSource("spotlight-$post", url, name, screenAsset(meta("og:image")).orEmpty(),
            "", height = meta("og:video:height").toIntOrNull()?.coerceIn(0, 8640) ?: 0))
    }
}
