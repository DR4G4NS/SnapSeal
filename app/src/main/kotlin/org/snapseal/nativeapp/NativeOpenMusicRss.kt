package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

private val rssPath = Regex("""(?i)(?:^|/)(?:rss|feed)(?:/|$)|\.(?:xml|rss)$""")
private val rssDeclarations = Regex("""(?i)<!\s*(?:DOCTYPE|ENTITY)\b""")
private val rssBlocked = setOf("media:restriction", "media:price", "media:license", "media:peerlink",
    "media:rights", "drm", "contentprotection", "itunes:new-feed-url")

private fun cleanPodcastUri(raw: String): URI? {
    val link = screenAsset(raw) ?: return null
    val uri = URI(link)
    if (uri.port !in setOf(-1, 443) || uri.rawPath != uri.path || uri.normalize().path != uri.path ||
        uri.rawQuery != null || uri.fragment != null || !publicVideoPath(uri) ||
        uri.path.split('/').any { it.lowercase() in setOf("api", "redirect", "go") }) return null
    return uri
}

private fun JSONObject.webFeed(): String? {
    val feed = optJSONObject("webFeed") ?: return socialValue("webFeed").takeIf(String::isNotEmpty)
    if (feed.has("@type") && !feed.schemaType("DataFeed")) return null
    feed.guardPublication()
    return feed.socialValue("url", "@id").takeIf(String::isNotEmpty)
}

/** Only a feed advertised as such on the episode itself. External feeds
 * must be hosted by its explicitly credited publisher. Never infer a feed
 * from a show name or search by title. */
internal data class AnghamiEpisodeFeed(val url: String, val guid: String?, val publisher: String?) {
    companion object {
        fun declared(doc: Document, episode: JSONObject): AnghamiEpisodeFeed? {
            if (!episode.schemaType("PodcastEpisode")) return null
            val series = episode.optJSONObject("partOfSeries")?.takeIf { it.schemaType("PodcastSeries") }
            series?.guardPublication()
            val feeds = doc.head().select("link[rel=alternate][type=application/rss+xml][href]")
                .map { it.absUrl("href") }.toMutableSet()
            series?.webFeed()?.let(feeds::add)
            val uri = cleanPodcastUri(feeds.singleOrNull() ?: return null) ?: return null
            val host = uri.host.lowercase()
            val owners = listOfNotNull(episode.optJSONObject("publisher"), series?.optJSONObject("publisher"))
                .mapNotNull { cleanPodcastUri(it.socialValue("url"))?.host?.lowercase() }.distinct()
            val publisher = owners.singleOrNull()
            if (host != "anghami.com" && !host.endsWith(".anghami.com") && host != publisher) return null
            if (!rssPath.containsMatchIn(uri.path)) return null
            val property = episode.optJSONObject("identifier")
            val key = property?.takeIf {
                it.socialValue("propertyID").lowercase() in setOf("guid", "rss:guid")
            }?.socialValue("value")?.takeIf { it.length in 1..512 && it.none(Char::isISOControl) }
            return AnghamiEpisodeFeed(uri.toString(), key, publisher)
        }
    }

    internal suspend fun load(
        card: OpenMusicPage, fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String
    ): OpenMusicPage {
        val page = card.copy(episodeFeed = null)
        if (card.episodeFeed != this || page.origin.service != OpenMusicService.ANGHAMI ||
            page.origin.kind != "episode" || page.downloads.isNotEmpty() || page.preview != null) return page
        val xml = try {
            fetch(url, 1_500_000, mapOf("Accept" to "application/rss+xml,application/xml,text/xml")) { it == url }
        } catch (error: NativeHttpError) {
            when (error.status) {
                404, 410 -> return page
                401, 403, 451 -> throw ProtectedMedia()
                else -> throw error
            }
        }
        return parse(page, xml) ?: page
    }

    private fun Element.values(field: String) = children().filter { it.tagName() == field }
    private fun Element.field(field: String) = values(field).singleOrNull()?.ownText()?.trim().orEmpty()

    private fun Element.requireOpenPodcast() {
        for (node in children()) {
            val key = node.tagName().lowercase()
            if (key in rssBlocked || key in setOf("itunes:block", "private", "premium", "paywall",
                    "requireslogin", "downloadblocked", "encrypted") &&
                node.ownText().trim().lowercase() in setOf("yes", "true", "1") ||
                key in setOf("allowdownload", "isaccessibleforfree", "downloadenabled") &&
                node.ownText().trim().lowercase() in setOf("no", "false", "0")) throw ProtectedMedia()
        }
    }

    private fun Element.matches(origin: OpenMusicLink): Boolean {
        if (values("link").size > 1 || values("guid").size > 1) return false
        val link = field("link")
        val itemGuid = field("guid")
        if (guid != null && guid != itemGuid) return false
        val known = listOf(link, itemGuid).mapNotNull(NativeOpenMusic::link)
        if (known.any { !origin.identifies(it) }) return false
        if (guid == null && known.none { origin.identifies(it) }) return false
        if (link.isNotEmpty() && !origin.episodeReference(link) &&
            (publisher == null || cleanPodcastUri(link)?.host?.lowercase() != publisher)) return false
        return true
    }

    private fun String.seconds(): Int? {
        val fields = split(':')
        if (fields.size !in 1..3) return null
        var total = 0
        for ((i, value) in fields.withIndex()) {
            if (value.length !in 1..5 || !value.all(Char::isDigit)) return null
            val n = value.toIntOrNull() ?: return null
            if (i > 0 && n > 59) return null
            total = total * 60 + n
            if (total > 86_400) return null
        }
        return total.takeIf { it > 0 }
    }

    private fun parse(card: OpenMusicPage, xml: String): OpenMusicPage? {
        if (xml.length !in 20..1_500_000 || xml.count { it == '<' } > 50_000 ||
            rssDeclarations.containsMatchIn(xml)) return null
        val parser = Parser.xmlParser().setTrackErrors(1)
        val doc = Jsoup.parse(xml, url, parser)
        val root = doc.children().singleOrNull()?.takeIf { it.tagName() == "rss" && it.attr("version") == "2.0" }
            ?: return null
        if (parser.errors.isNotEmpty() || root.getAllElements().any { it.hasAttr("xml:base") }) return null
        val channel = root.values("channel").singleOrNull() ?: return null
        channel.requireOpenPodcast()
        val entries = channel.values("item")
        if (entries.size !in 1..500) return null
        val item = entries.singleOrNull { it.matches(card.origin) } ?: return null
        item.requireOpenPodcast()
        val title = item.field("title").musicLabel()
        if (title.isEmpty() || !title.equals(card.title, true) || anghamiSampleMarker.containsMatchIn(title) ||
            item.field("itunes:episodeType").lowercase() !in setOf("", "full")) return null
        val length = item.field("itunes:duration")
        val seconds = if (length.isBlank()) 0 else length.seconds() ?: return null
        if (seconds > 0 && card.seconds > 0 && kotlin.math.abs(card.seconds - seconds) > 1) return null
        val enclosure = item.values("enclosure").singleOrNull() ?: return null
        val raw = enclosure.attr("url").trim()
        val mime = enclosure.attr("type").trim()
        val bytes = enclosure.attr("length").toLongOrNull()?.takeIf { it in 1..10_000_000_000L } ?: return null
        if (!mime.startsWith("audio/", true) || entries.any { row ->
                row !== item && row.values("enclosure").any { it.attr("url").trim() == raw }
            }) return null
        val file = card.origin.anghamiFile(raw, 0, "AudioObject", mime, publisher) ?: return null
        return card.copy(seconds = card.seconds.takeIf { it > 0 } ?: seconds,
            downloads = listOf(file.copy(bytes = bytes)))
    }
}
