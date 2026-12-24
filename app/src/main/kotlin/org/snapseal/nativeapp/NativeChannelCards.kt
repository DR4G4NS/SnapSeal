package org.snapseal.nativeapp

import kotlin.math.roundToLong
import org.json.JSONObject

internal val publicChannelId = Regex("""UC[A-Za-z0-9_-]{22}""")
internal val publicListId = Regex("""[A-Za-z0-9_-]{2,100}""")
private val publicVideoId = Regex("""[A-Za-z0-9_-]{11}""")

internal fun JSONObject?.feedText(key: String): String {
    val field = this?.opt(key)
    if (field is String) return field
    if (field !is JSONObject) return ""
    return field.text("simpleText").ifBlank { field.text("content") }.ifBlank {
        field.optJSONArray("runs").ytRows(240).joinToString("") { it.text("text") }
    }
}

internal fun String.feedImage(): String {
    val host = youtubeHttps(this)?.host?.lowercase() ?: return ""
    if (!host.endsWith(".ytimg.com") && !host.endsWith(".ggpht.com") &&
        !host.endsWith(".googleusercontent.com")) return ""
    return this
}

internal fun JSONObject?.feedPhoto(): String {
    val sizes = this?.optJSONArray("sources") ?: this?.optJSONArray("thumbnails")
    val valid = sizes.ytRows(16).filter { it.text("url").feedImage().isNotBlank() }.toList()
    return (valid.firstOrNull { it.optInt("width") in 360..800 } ?: valid.lastOrNull())?.text("url").orEmpty()
}

private val countPrefix = Regex("""^([0-9][0-9., ]{0,23})\s*([\p{L}]*)""")

/** Counts on cards are often compact localized labels. Only call with a
 * designated count field, never a timestamp, accessibility title or ID. */
internal fun String.feedCount(): Long {
    val line = trim().take(96).replace('\u00a0', ' ').replace('\u202f', ' ')
    val match = countPrefix.find(line) ?: return 0
    val digits = match.groupValues[1].replace(" ", "").trimEnd('.', ',')
    val scale = when (match.groupValues[2].lowercase()) {
        "k", "mil" -> 1_000
        "m", "mi", "millones", "million", "milhões" -> 1_000_000
        "b", "bi", "billion" -> 1_000_000_000
        else -> 1
    }
    if (scale == 1) return digits.replace(".", "").replace(",", "").toLongOrNull() ?: 0
    val value = digits.replace(',', '.').toDoubleOrNull() ?: return 0
    return (value * scale).roundToLong()
}

private fun clock(text: String): Int {
    val fields = text.trim().split(':')
    if (fields.size !in 2..3) return 0
    var seconds = 0
    for ((i, part) in fields.withIndex()) {
        if (part.length !in 1..3 || !part.all { it in '0'..'9' }) return 0
        val value = part.toInt()
        if (i > 0 && value >= 60) return 0
        seconds = seconds * 60 + value
    }
    return seconds
}

private fun JSONObject?.ownerLink(): String {
    val id = this?.text("browseId")?.takeIf(publicChannelId::matches) ?: return ""
    return "$YT_WEB/channel/$id"
}

/** A channel grid contains cards, while a playlist contains its own tracks.
 * Never recurse through menus, carousels or companion lists on those cards. */
internal class NativeChannelCards(
    private val route: NativeChannelRoute,
    private val meta: CollectionPage,
    private val restricted: Boolean
) {
    private val lists = route.tab == "playlists"
    private val shorts = route.tab == "shorts"

    fun parse(row: JSONObject): Clip? {
        val item = row.ytAt("richItemRenderer", "content") ?: row
        if (shorts) item.optJSONObject("shortsLockupViewModel")?.let { return short(it) }
        if (!shorts) item.optJSONObject("lockupViewModel")?.let { return lockup(it) }
        val renderer = when {
            lists -> item.optJSONObject("gridPlaylistRenderer") ?: item.optJSONObject("playlistRenderer")
            shorts -> item.optJSONObject("reelItemRenderer") ?: item.optJSONObject("shortsLockupRenderer")
            route.list.isNotBlank() -> item.optJSONObject("playlistVideoRenderer")
            else -> item.optJSONObject("videoRenderer") ?: item.optJSONObject("gridVideoRenderer")
        } ?: return null
        return classic(renderer)
    }

    private fun canShow(item: JSONObject): Boolean {
        if (item.optBoolean("isPrivate") || !item.optBoolean("isPlayable", true) ||
            restricted && !item.optBoolean("isFamilySafe", true)) return false
        val id = item.ytAt("navigationEndpoint", "watchEndpoint")?.text("playlistId").orEmpty()
        return route.list.isEmpty() || id.isEmpty() || id == route.list
    }

    private fun clip(
        id: String, title: String, image: String, author: String = "", owner: String = "",
        views: Long = 0, published: String = "", seconds: Int = 0, live: Boolean = false,
        count: Long = 0, avatar: String = ""
    ): Clip? {
        if (title.isBlank()) return null
        val url = when {
            lists && publicListId.matches(id) -> "$YT_WEB/playlist?list=$id"
            lists || !publicVideoId.matches(id) -> return null
            shorts -> "$YT_WEB/shorts/$id"
            else -> "$YT_WEB/watch?v=$id"
        }
        val channel = route.list.isEmpty()
        return Clip(url, title.trim().take(512), author.ifBlank { if (channel) meta.author else "" }.take(256),
            image, if (live) 0 else seconds, owner.ifBlank { route.owner }, views,
            published = published.take(100), playlist = lists,
            entryCount = count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            avatar = avatar.ifBlank { if (channel) meta.cover else "" }, live = live)
    }

    private fun short(item: JSONObject): Clip? {
        if (!canShow(item)) return null
        val id = item.ytAt("onTap", "innertubeCommand", "reelWatchEndpoint")?.text("videoId")
            ?: item.text("entityId").removePrefix("shorts-shelf-item-")
        val info = item.optJSONObject("overlayMetadata")
        val title = info.feedText("primaryText")
        val detail = info?.optJSONObject("secondRow")?.optJSONArray("metadataParts")?.optJSONObject(0)
        val image = item.ytAt("thumbnailViewModel", "thumbnailViewModel", "image")
            ?: item.ytAt("thumbnailViewModel", "image")
        return clip(id, title, image.feedPhoto(), views = detail.feedText("text").feedCount())
    }

    private fun lockup(item: JSONObject): Clip? {
        val expected = if (lists) "LOCKUP_CONTENT_TYPE_PLAYLIST" else "LOCKUP_CONTENT_TYPE_VIDEO"
        if (item.text("contentType") != expected || !canShow(item)) return null
        val id = item.text("contentId")
        val target = item.ytAt("rendererContext", "commandContext", "onTap", "innertubeCommand", "watchEndpoint")
        if (!lists && target != null) {
            if (target.has("videoId") && target.text("videoId") != id) return null
            if (route.list.isNotBlank() && target.has("playlistId") && target.text("playlistId") != route.list)
                return null
        }
        val info = item.ytAt("metadata", "lockupMetadataViewModel") ?: return null
        val picture = item.ytAt("contentImage", "thumbnailViewModel")
            ?: item.ytAt("contentImage", "collectionThumbnailViewModel", "primaryThumbnail", "thumbnailViewModel")
        val badges = picture?.optJSONArray("overlays").ytRows(12).flatMap { overlay ->
            (overlay.optJSONObject("thumbnailBottomOverlayViewModel")?.optJSONArray("badges")
                ?: overlay.optJSONObject("thumbnailOverlayBadgeViewModel")?.optJSONArray("thumbnailBadges")).ytRows(6)
        }.mapNotNull { it.optJSONObject("thumbnailBadgeViewModel") }.toList()
        val live = badges.any { it.text("badgeStyle") in setOf("THUMBNAIL_OVERLAY_BADGE_STYLE_LIVE",
            "THUMBNAIL_OVERLAY_BADGE_STYLE_LIVE_NOW", "THUMBNAIL_BADGE_STYLE_LIVE") }
        val duration = badges.maxOfOrNull { clock(it.feedText("text")) } ?: 0
        val avatar = info.ytAt("image", "decoratedAvatarViewModel")
        val owner = avatar?.ytAt("rendererContext", "commandContext", "onTap", "innertubeCommand", "browseEndpoint")
        val rows = info.ytAt("metadata", "contentMetadataViewModel")?.optJSONArray("metadataRows")
        val byline = rows?.optJSONObject(0)?.optJSONArray("metadataParts")?.optJSONObject(0)
        val linked = byline?.optJSONObject("text")?.optJSONArray("commandRuns")?.optJSONObject(0)
            ?.ytAt("onTap", "innertubeCommand", "browseEndpoint")
        val withAuthor = !lists && (owner != null || linked != null || route.list.isNotEmpty() && (rows?.length() ?: 0) >= 2)
        val details = rows?.optJSONObject(if (withAuthor) 1 else 0)?.optJSONArray("metadataParts")
        return clip(id, info.feedText("title"), picture?.optJSONObject("image").feedPhoto(),
            if (withAuthor) byline.feedText("text") else "", (owner ?: linked).ownerLink(),
            if (lists) 0 else details?.optJSONObject(0).feedText("text").feedCount(),
            if (lists) "" else details?.optJSONObject(1).feedText("text"), duration, live,
            if (lists) badges.maxOfOrNull { it.feedText("text").feedCount() } ?: 0 else 0,
            avatar?.ytAt("avatar", "avatarViewModel", "image").feedPhoto())
    }

    private fun classic(item: JSONObject): Clip? {
        if (!canShow(item)) return null
        val image = item.optJSONObject("thumbnail") ?: item.optJSONArray("thumbnails")?.optJSONObject(0)
        val byline = item.optJSONObject("shortBylineText") ?: item.optJSONObject("longBylineText")
        val owner = byline?.optJSONArray("runs")?.optJSONObject(0)?.ytAt("navigationEndpoint", "browseEndpoint")
        val overlays = item.optJSONArray("thumbnailOverlays").ytRows(12)
            .mapNotNull { it.optJSONObject("thumbnailOverlayTimeStatusRenderer") }.toList()
        val live = overlays.any { it.text("style") == "LIVE" } || item.optJSONArray("badges").ytRows(10)
            .any { it.optJSONObject("metadataBadgeRenderer")?.text("style") == "BADGE_STYLE_TYPE_LIVE_NOW" }
        val seconds = item.optInt("lengthSeconds").takeIf { it in 1..604_800 }
            ?: clock(item.feedText("lengthText").ifBlank { overlays.firstOrNull().feedText("text") })
        return clip(item.text(if (lists) "playlistId" else "videoId"),
            item.feedText("title").ifBlank { item.feedText("headline") }, image.feedPhoto(),
            item.feedText("shortBylineText").ifBlank { item.feedText("longBylineText") }, owner.ownerLink(),
            item.feedText("viewCountText").ifBlank { item.feedText("shortViewCountText") }.feedCount(),
            item.feedText("publishedTimeText"), seconds, live,
            item.text("videoCount").ifBlank { item.feedText("videoCountText") }.feedCount())
    }
}
