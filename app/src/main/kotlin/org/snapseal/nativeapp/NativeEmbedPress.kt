package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal val pressHosts = setOf("bola.com", "mthai.com", "funnyordie.com")
private val studioClip = Regex(
    """/([A-Za-z0-9_-]{8})/([a-z0-9][a-z0-9-]{1,96})-sizzle_mp4_(?:sd|hd)\.mp4"""
)
private val pressInactive = "[inert],[data-related],[data-recommendations],[data-sponsored=true]," +
    ".related-posts,.other-posts,.read-also,.jp-relatedposts,.article-recommendation"

internal fun Element.checkPressControls() {
    if (restrictedBroadcast() || parents().any { it.restrictedBroadcast() }) throw ProtectedMedia()
}

/** A news page can append the next article below the current one. Retain
 * only the publisher's section for the requested article before reading
 * frames, structured media and public playback links. */
internal fun EmbedArticle.preparePress(doc: Document): Boolean {
    doc.select(pressInactive).remove()
    val selector = when (domain) {
        "bola.com" -> "article[data-article-id]"
        "mthai.com" -> "article[id^=post-]"
        else -> return true
    }
    val scopes = doc.select(selector)
    if (scopes.isEmpty()) return true
    val chosen = scopes.filter { item ->
        val id = if (domain == "bola.com") item.attr("data-article-id") else item.id().removePrefix("post-")
        id == key && item.parents().none { it.normalName() == "article" }
    }.singleOrNull() ?: return false
    chosen.checkPressControls()
    for (scope in doc.select("article")) if (scope !== chosen) scope.remove()
    for (other in doc.select("iframe,amp-iframe,object,embed,video,audio,[data-embed-url],lite-youtube," +
            "amp-youtube,[data-youtube-id],.wp-block-embed,.video-player,figure.video,[itemscope]")) {
        if (other.closest("article") !== chosen && other.selectFirst("article") == null) other.remove()
    }
    return true
}

/** The analytics declaration on Bola also describes the visible video
 * gallery. Only its explicit numbered public embeds are meaningful. */
internal fun EmbedArticle.bolaPlayers(doc: Document, canonical: Boolean): List<EmbedTarget>? {
    if (domain != "bola.com") return emptyList()
    val articles = doc.publisherData("window.kmklabs.article") ?: return emptyList()
    if (articles.isEmpty()) return emptyList()
    for (item in articles) {
        if (item.socialValue("id") != key || item.optBoolean("isAdvertorial")) return null
        item.checkRegionalAccess()
        if (item.optBoolean("isAdultContent")) throw ProtectedMedia()
    }
    if (!canonical || articles.size != 1) return emptyList()
    val gallery = doc.publisherData("window.kmklabs.gtm")?.singleOrNull() ?: return emptyList()
    if (gallery.socialValue("articleId") != key || gallery.optBoolean("isRecommendation")) return emptyList()
    gallery.checkRegionalAccess()
    val links = gallery.optJSONObject("videos") ?: return emptyList()
    if (links.length() !in 1..8) return emptyList()
    val targets = mutableListOf<EmbedTarget>()
    for (position in 1..links.length()) {
        val video = links.optJSONObject("video_$position") ?: return emptyList()
        if (video.text("video_type") != "embed") return emptyList()
        val raw = video.socialValue("video_url")
        val target = embedTarget(raw) ?: return emptyList()
        if (target.service != EmbedService.VIDIO || target.key != video.socialValue("video_id") ||
            targets.any { it.key == target.key }) return emptyList()
        video.checkRegionalAccess()
        targets.add(target)
    }
    return targets
}

/** A third-party player can own its own URL. The associated article, when
 * identified by a publisher, must always be the one the user opened. */
internal fun EmbedArticle.pressDeclaration(row: JSONObject): Boolean {
    val video = row.schemaType("VideoObject")
    if (!video && !row.schemaType("Article") && !row.schemaType("NewsArticle") &&
        !row.schemaType("WebPage") && !row.schemaType("BlogPosting")) return true
    for (field in listOf("mainEntityOfPage", "url", "@id")) {
        val raw = row.optJSONObject(field)?.socialValue("@id", "url") ?: row.socialValue(field)
        if (raw.isBlank() || raw.startsWith('#')) continue
        val address = runCatching { URI(url).resolve(raw.substringBefore('#')).toString() }.getOrNull() ?: return false
        if (accepts(address)) continue
        if (!video || field == "mainEntityOfPage") return false
        if (raw == row.socialValue("contentUrl") && mediaUrl(address) != null) continue
        val frame = embedTarget(address) ?: return false
        if (listOf("embedUrl", "contentUrl").none {
                val target = embedTarget(row.socialValue(it))
                target?.service == frame.service && target.key == frame.key
            }) return false
    }
    return true
}

/** Named WordPress providers must agree with the URL, including inside
 * lazy iframes and links. A bare embed block can still hold a real player. */
internal fun Element.permitsPressPlayer(target: EmbedTarget, named: Boolean = false): Boolean {
    val figure = closest("figure.wp-block-embed") ?: return !named
    val labels = figure.classNames().filter { it.startsWith("is-provider-") }
    if (!named && labels.none { it in setOf("is-provider-youtube", "is-provider-vimeo", "is-provider-dailymotion") })
        return true
    val kinds = figure.classNames().filter { it.startsWith("is-type-") }
    if (kinds.isNotEmpty() && kinds.singleOrNull() != "is-type-video" || named && kinds.isEmpty()) return false
    if (labels.isEmpty()) return !named
    return when (labels.singleOrNull()) {
        "is-provider-youtube" -> target.service == EmbedService.YOUTUBE
        "is-provider-vimeo" -> target.service == EmbedService.BROADCAST &&
            URI(target.url).host in setOf("vimeo.com", "www.vimeo.com", "player.vimeo.com")
        "is-provider-dailymotion" -> target.service == EmbedService.DAILY
        else -> false
    }
}

/** WordPress sometimes emits an oEmbed URL as the sole text of its block.
 * Arbitrary links in the article, author profile or description don't count. */
internal fun Element.wordPressPlayer(): EmbedTarget? {
    if (childrenSize() != 0 || unrelatedVideo()) return null
    val raw = ownText().trim()
    if (raw.any(Char::isWhitespace) || '#' in raw || raw.length !in 12..2048) return null
    val frame = embedTarget(raw) ?: return null
    if (!permitsPressPlayer(frame, named = true)) return null
    checkPressControls()
    return frame
}

/** The studio page labels this single WordPress reel as a 'sizzle'.
 * Site-wide backgrounds use the same component. Require the slug of
 * this article in the public file name and label the result as a preview. */
internal fun EmbedArticle.studioIdentity(raw: String): String? {
    if (domain != "funnyordie.com" || !raw.startsWith("https://videos.files.wordpress.com/")) return null
    val slug = studioPage.matchEntire(key)?.groupValues?.get(1) ?: return null
    if (asset(raw) != raw) return null
    val uri = URI(raw)
    if (uri.host != "videos.files.wordpress.com" || uri.rawQuery != null || uri.rawFragment != null) return null
    val id = studioClip.matchEntire(uri.rawPath)?.groupValues ?: return null
    if (id[2] != slug) return null
    return manifestId(domain, key, "sizzle", id[1])
}

internal fun EmbedArticle.studioPreview(doc: Document, title: String): JSONObject? {
    if (domain != "funnyordie.com" || !studioPage.matches(key)) return null
    val blocks = doc.select("article .entry-content .wp-block-nk-awb > " +
        ".nk-awb-wrap[data-awb-video]").filterNot { it.unrelatedVideo() }
    val block = blocks.singleOrNull() ?: return null
    if (block.attr("data-awb-type") != "video" ||
        block.parents().count { it.normalName() == "article" } != 1) return null
    block.checkPressControls()
    val data = block.attr("data-awb-video").trim()
    if (!data.startsWith("mp4:")) return null
    val address = data.removePrefix("mp4:")
    val identity = studioIdentity(address) ?: return null
    val label = socialText(block.closest("article")?.selectFirst("h1")?.text().orEmpty().ifBlank { title })
        .take(180).ifBlank { return null }
    val format = JSONObject().put("url", address).put("format_id", "studio-$identity")
        .put("ext", "mp4").put("protocol", "https")
    return JSONObject().put("extractor", "NativeEmbed").put("webpage_url", url)
        .put("title", "Vista previa · $label").put("snap_preview", true)
        .put("duration", 0).put("formats", JSONArray().put(format))
        .apply { identifyManualPlayer("native-manual-$identity") }
}
