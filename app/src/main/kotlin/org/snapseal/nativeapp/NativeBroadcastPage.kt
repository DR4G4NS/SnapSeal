package org.snapseal.nativeapp

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val broadcastBarrier = listOf(
    "#challenge-running", "#challenge-stage", "#challenge-form", ".challenge-body-text",
    "form[action*=challenge]", "form input[name*=challenge]", "form input[value*=challenge]",
    "form[action*=captcha]", "main form input[type=password]", "main [data-testid=login-wall]",
    "[data-testid=age-gate]", "[data-a-target=content-classification-gate]", "[data-a-target=video-gate]"
).joinToString(", ")
private val broadcastRestriction = Regex(
    """(?i)\b(?:verify (?:that )?you are (?:a )?human|you.ve been blocked by network security|log in to (?:watch|view) this video|this video is (?:private|password protected)|this content is for subscribers only|verifica que eres (?:un )?humano)\b"""
)
private val broadcastDate = Regex("""\d{4}-\d{2}-\d{2}""")
private val activeFlags = setOf("", "true", "1", "yes", "required")
private val deniedFlags = setOf("false", "0", "no", "disabled")
private fun Element.flag(name: String) = hasAttr(name) && attr(name).lowercase() in activeFlags

private fun JSONObject.views(): Long {
    val rows = optJSONArray("interactionStatistic")?.items()
        ?: listOfNotNull(optJSONObject("interactionStatistic"))
    return rows.firstOrNull { row ->
        val kind = row.optJSONObject("interactionType")?.text("@type") ?: row.text("interactionType")
        kind.substringAfterLast('/') in setOf("WatchAction", "ViewAction")
    }?.optLong("userInteractionCount")?.coerceAtLeast(0) ?: 0L
}

internal fun JSONObject.currentBroadcast(): Boolean {
    val info = optJSONObject("publication") ?: this
    if (!info.optBoolean("isLiveBroadcast")) return false
    val now = Instant.now()
    fun instant(field: String) = info.text(field).takeIf { it.isNotBlank() }?.let {
        runCatching { Instant.parse(it) }.getOrNull()
    }
    return instant("startDate")?.isAfter(now) != true && instant("endDate")?.isBefore(now) != true
}

internal fun Element.restrictedBroadcast(): Boolean {
    if (attr("controlslist").split(' ', '\n', '\t', '\r').any { it.equals("nodownload", true) }) return true
    if (listOf("data-downloadable", "data-download-enabled", "data-allow-download", "data-can-download")
            .any { attr(it).lowercase() in deniedFlags }) return true
    if (listOf("data-drm", "data-requires-login", "data-requires-subscription", "data-private",
            "data-password-protected", "data-age-restricted", "data-download-disabled", "data-paywall",
            "data-login-required", "nsfw", "over-18", "quarantined").any(::flag))
        return true
    if (hasAttr("data-drm") && attr("data-drm").lowercase() !in deniedFlags + "none") return true
    val control = hasAttr("download") || hasAttr("data-download-url") ||
        attr("data-testid") in setOf("download", "download-button")
    return control && (hasAttr("disabled") || flag("aria-disabled"))
}

internal class NativeBroadcastPage(private val route: BroadcastRoute, private val doc: Document) {
    private fun meta(field: String) = doc.selectFirst("meta[property=$field], meta[name=$field]")
        ?.attr("content")?.trim().orEmpty()

    private fun identifier(node: Element): String = when (route.kind) {
        BroadcastKind.REDDIT -> node.attr("post-id").ifBlank { node.attr("data-post-id") }
            .ifBlank { if (node.tagName() == "shreddit-post") node.id() else "" }.removePrefix("t3_")
        BroadcastKind.TWITCH_CHANNEL -> node.attr("data-channel").lowercase()
        BroadcastKind.TWITCH_CLIP -> node.attr("data-clip-id").ifBlank { node.attr("data-clip-slug") }
        BroadcastKind.TWITCH_VIDEO, BroadcastKind.VIMEO -> node.attr("data-video-id")
    }

    private fun publicationScopes(): List<Element> {
        val selector = when (route.kind) {
            BroadcastKind.REDDIT -> "shreddit-post, article[data-post-id], main[data-post-id]"
            BroadcastKind.TWITCH_CHANNEL -> "main[data-channel], article[data-channel], video[data-channel]"
            BroadcastKind.TWITCH_CLIP -> "[data-clip-id], [data-clip-slug]"
            else -> "[data-video-id]"
        }
        return doc.select(selector).filter { node ->
            identifier(node).isNotBlank() && !node.unrelatedVideo() &&
                node.parents().none { parent -> identifier(parent).let { it.isNotBlank() && it != route.id } }
        }
    }

    private fun belongs(node: Element, root: Element): Boolean {
        var current: Element? = node
        while (current != null && current !== root) {
            if (current.tagName() in setOf("aside", "nav", "footer", "shreddit-post", "shreddit-comment",
                    "article", "blockquote", "template") || current.attr("slot") == "text-body" ||
                current.attr("data-testid") == "comment" || current.hasAttr("data-recommendations") ||
                current.flag("data-ad")) return false
            val id = identifier(current)
            if (id.isNotBlank() && id != route.id) return false
            current = current.parent()
        }
        return current === root
    }

    /** Only explicit gallery slots or the image of this exact Reddit post.
     * Do not synthesize a higher quality address from a resized image. */
    private fun postPictures(root: Element, title: String, output: PostPictures) {
        fun picture(raw: String, index: Int) {
            val url = route.asset(raw, cover = true) ?: return
            val host = browserHost(url).lowercase()
            if (host !in setOf("i.redd.it", "preview.redd.it") || photoUrl(url) == null) return
            output.add(route.official, index, url, title, root.attr("author"))
        }
        val kind = root.attr("post-type").lowercase()
        if (kind == "image") {
            picture(root.attr("content-href"), 1)
            if (output.hasImages) return
        }
        if (kind !in setOf("gallery", "image", "")) return
        val selector = if (kind == "image") "img[slot=post-media][src], [slot=post-media] img[src]"
            else "gallery-carousel img[src], shreddit-gallery img[src]"
        val images = root.select(selector).filter { image ->
            belongs(image, root) && image.closest("[hidden], [aria-hidden=true], [data-testid=avatar], " +
                "[data-ad=true], [slot=thumbnail]") == null
        }
        if (images.size !in 1..60 || kind == "image" && images.size > 1) return
        for ((i, image) in images.withIndex()) {
            if (image.restrictedBroadcast() || image.parents().takeWhile { it !== root }.any { it.restrictedBroadcast() })
                throw ProtectedMedia()
            picture(image.absUrl("src"), i + 1)
        }
    }

    fun details(pictures: PostPictures? = null): JSONObject? {
        if (doc.selectFirst(broadcastBarrier) != null) throw ProtectedMedia()
        val visible = doc.body().text()
        if (visible.length < 1500 && broadcastRestriction.containsMatchIn(visible)) throw ProtectedMedia()
        val links = doc.select("link[rel=canonical][href]").map { it.attr("href") }.filter(String::isNotBlank)
        val openGraph = doc.select("meta[property=og:url][content],meta[name=og:url][content]")
            .map { it.attr("content") }.filter(String::isNotBlank)
        val canonical = links + openGraph
        if (canonical.size > 16 || canonical.any { !route.references(it) }) return null
        val scopes = publicationScopes()
        val scope = scopes.firstOrNull { identifier(it) == route.id }
        if (scope?.restrictedBroadcast() == true || scope?.parents()?.any { it.restrictedBroadcast() } == true)
            throw ProtectedMedia()
        val objects = doc.declaredVideos().map { it to it.identity(route.id, route::references) }
        val matching = objects.filter { it.second == true }.map { it.first }
        for (item in matching) item.check()
        val distinct = matching.distinctBy { it.video.toString() }
        if (distinct.size > 1) return null
        val identified = distinct.singleOrNull()?.video
        val pageOnly = objects.singleOrNull()?.takeIf { it.second == false &&
            route.publicVimeoPageOnly(it.first, links, openGraph) }?.first
        val selected = distinct.singleOrNull() ?: pageOnly ?: objects.singleOrNull()?.takeIf { it.second == null }?.first
        selected?.check()
        val video = selected?.video
        val players = route.vimeoDeclarations(doc)
        if (players.size > 1) return null
        val vimeo = players.singleOrNull()
        if (scope == null && identified == null && vimeo == null &&
            (canonical.isEmpty() || scopes.any { it.normalName() in setOf("main", "article", "shreddit-post", "video") }))
            return null
        // A canonical link can remain on an error page even when every declared video is different.
        if (scope == null && vimeo == null && video == null && objects.isNotEmpty() &&
            objects.all { it.second == false }) return null
        val player = scope ?: doc.selectFirst("main") ?: doc.body()
        val controls = player.select("video, source, shreddit-player, [download], [data-download-url], [data-testid=download], " +
            "[data-testid=download-button], [data-drm], [data-download-enabled], [data-downloadable], " +
            "[data-allow-download], [data-can-download], [data-requires-login], [data-requires-subscription], " +
            "[data-download-disabled], [data-private], [data-paywall], [data-login-required]")
            .filter { belongs(it, player) }
        if (player.restrictedBroadcast() || controls.any { it.restrictedBroadcast() }) throw ProtectedMedia()
        // An unscoped control may belong to another video. Only accept actions
        // bound to the requested ID by the page or structured data.
        val elements = if (scope == null) emptyList() else controls
        val localPlayer = elements.firstOrNull { it.tagName() in setOf("video", "shreddit-player") }
        val title = meta("og:title").ifBlank { video?.text("name").orEmpty() }
            .ifBlank { vimeo?.video?.text("title").orEmpty() }
            .ifBlank { scope?.attr("post-title").orEmpty() }
            .ifBlank { scope?.selectFirst("h1")?.text().orEmpty() }
            .ifBlank { localPlayer?.attr("title").orEmpty() }.trim().take(512)
        if (title.isEmpty()) return null
        if (scope != null && route.kind == BroadcastKind.REDDIT && pictures != null)
            postPictures(scope, title, pictures)
        val postVideo = scope?.attr("post-type") in setOf("video", "hosted:video")
        val media = video != null || vimeo != null || meta("og:type").startsWith("video") || postVideo ||
            localPlayer != null || elements.any { it.hasAttr("download") || it.hasAttr("data-download-url") }
        if (!media) return null
        val live = video?.currentBroadcast() == true || vimeo?.video?.currentBroadcast() == true ||
            scope?.flag("data-live") == true
        val duration = meta("og:video:duration").toLongOrNull()
            ?: meta("video:duration").toLongOrNull()
            ?: video.socialSeconds("duration").takeIf { it > 0 }?.toLong()
            ?: vimeo?.video.socialSeconds("duration").takeIf { it > 0 }?.toLong()
            ?: scope?.attr("duration")?.toLongOrNull() ?: localPlayer?.attr("duration")?.toLongOrNull() ?: 0
        val author = video?.optJSONObject("author")?.text("name").orEmpty().ifBlank {
            (video?.opt("author") as? String).orEmpty()
        }.ifBlank { vimeo?.video?.optJSONObject("owner")?.text("name").orEmpty() }
            .ifBlank { scope?.attr("author").orEmpty() }.ifBlank {
            if (route.kind == BroadcastKind.TWITCH_CHANNEL) route.id else meta("author")
        }
        val date = meta("og:video:release_date").ifBlank { video?.text("uploadDate").orEmpty() }.take(10)
        val picture = meta("og:image:secure_url").ifBlank { meta("og:image") }.ifBlank {
            video?.optJSONArray("thumbnailUrl")?.optString(0) ?: video?.text("thumbnailUrl").orEmpty()
        }.ifBlank { vimeo?.video?.text("thumbnail_url").orEmpty() }
            .ifBlank { scope?.attr("thumbnail").orEmpty() }.ifBlank { localPlayer?.absUrl("poster").orEmpty() }
        val formats = if (live || pageOnly != null) JSONArray()
            else BroadcastDownloads(route).read(player, elements, identified, vimeo)
        val out = JSONObject().put("id", route.id).put("extractor", route.kind.provider)
            .put("webpage_url", route.official).put("official_player", route.official)
            .put("title", title).put("uploader", author.take(256)).put("is_live", live)
            .put("description", meta("og:description").ifBlank { video?.text("description").orEmpty() }.take(12000))
            .put("duration", if (live || duration !in 0..604_800L) 0 else duration.toInt())
            .put("view_count", video?.views() ?: 0).put("formats", formats)
        if (broadcastDate.matches(date)) out.put("upload_date", date.replace("-", ""))
        route.asset(picture, cover = true)?.let { out.put("thumbnail", it) }
        return out
    }
}
