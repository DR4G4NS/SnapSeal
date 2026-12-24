package org.snapseal.nativeapp

import java.net.URI

/** The official URL is a first-party page suitable for opening in the
 * browser. Never copy an embedded player token or a sharing secret into it. */
internal enum class BroadcastKind(val provider: String, private vararg val mediaHosts: String) {
    TWITCH_VIDEO("twitch", "jtvnw.net", "twitchcdn.net"),
    TWITCH_CHANNEL("twitch", "jtvnw.net", "twitchcdn.net"),
    TWITCH_CLIP("twitch", "jtvnw.net", "twitchcdn.net", "twitch.tv"),
    VIMEO("vimeo", "vimeocdn.com", "vimeo.com"),
    REDDIT("reddit", "redd.it", "redditmedia.com", "redditstatic.com");

    fun accepts(host: String): Boolean = mediaHosts.any { host == it || host.endsWith(".$it") }
}

internal data class BroadcastRoute(
    val kind: BroadcastKind, val id: String, val page: String, val official: String = page,
    val embedded: Boolean = false
) {
    fun same(other: BroadcastRoute?) = other?.kind == kind && other.id == id

    fun references(raw: String): Boolean {
        val address = runCatching { URI(page).resolve(raw.trim()).toString() }.getOrNull() ?: return false
        return same(broadcastRoute(address))
    }

    fun redirect(raw: String): Boolean {
        val uri = broadcastUri(raw) ?: return false
        if (broadcastWall.containsMatchIn(uri.path.orEmpty()) || privateParameter.containsMatchIn(uri.query.orEmpty()))
            throw ProtectedMedia()
        val next = broadcastRoute(raw)
        return same(next) && next?.embedded == embedded
    }

    /** A direct action and its transport must describe the same asset. A
     * VOD needs its own ID as a path component. Clip URLs or channel artwork
     * can coexist with a recording and must not be treated as that recording. */
    fun rendition(value: String): BroadcastAsset? {
        val link = asset(value) ?: return null
        val uri = URI(link)
        val ext = uri.path.substringAfterLast('.').lowercase()
        if (kind == BroadcastKind.TWITCH_CHANNEL) return null
        if (kind == BroadcastKind.TWITCH_VIDEO &&
            (uri.host.startsWith("clips.") || uri.rawPath.split('/').none { it == id || it == "v$id" })) return null
        val protocol = when (ext) {
            "mpd" -> "dash"
            "m3u8" -> "m3u8_native"
            else -> "https"
        }
        val output = if (protocol == "https") ext else "mp4"
        val key = manifestId(kind.name, id, link)
        return BroadcastAsset(link, protocol, output, "${kind.provider}-download-$key")
    }

    fun asset(url: String, cover: Boolean = false): String? {
        val clean = (if (cover) publicAsset(url) else screenAsset(url)) ?: return null
        val uri = broadcastUri(clean) ?: return null
        val host = uri.host.lowercase()
        if (!kind.accepts(host) || uri.fragment != null || privateParameter.containsMatchIn(uri.query.orEmpty()))
            return null
        if (!cover) {
            if (kind == BroadcastKind.REDDIT && host != "v.redd.it" && host != "i.redd.it") return null
            if (!publicVideoPath(uri)) return null
            if (uri.path.substringAfterLast('.', "").lowercase() !in setOf("mp4", "m4v", "webm", "m3u8", "mpd")) return null
        }
        return clean
    }
}

internal data class BroadcastAsset(val link: String, val protocol: String, val ext: String, val id: String) {
    fun accepts(type: String): Boolean {
        val mime = type.substringBefore(';').trim().lowercase()
        if (mime == "" || mime == "application/octet-stream") return true
        return when (protocol) {
            "m3u8_native" -> mime in setOf("application/x-mpegurl", "application/vnd.apple.mpegurl", "audio/mpegurl")
            "dash" -> mime == "application/dash+xml"
            else -> mime == "video/$ext" || ext == "m4v" && mime == "video/mp4"
        }
    }
}

private val excludedAsset = Regex(
    """(?i)(?:^|[/_.-])(?:ad|ads|sponsored|preview|trailer|teaser|redirect|license|drm|protected|signed|signature)(?:[/_.-]|$)"""
)
private val indirectAsset = Regex("""(?i)(?:^|[&;])(?:url|u|redirect|redirect_uri|next|target|callback)=""")

internal fun publicVideoPath(uri: URI) = !broadcastWall.containsMatchIn(uri.path) &&
    !excludedAsset.containsMatchIn(uri.path) && !indirectAsset.containsMatchIn(uri.query.orEmpty()) &&
    !privateParameter.containsMatchIn(uri.query.orEmpty()) && !uri.rawPath.contains("%2f", true) &&
    !uri.rawPath.contains("%5c", true)

private val broadcastWall = Regex(
    """(?i)(?:^|/)(?:login|log-in|sign-in|signin|auth|oauth|age-check|captcha|challenge|verification|verify|password|paywall|consent|blocked)(?:[./]|$)"""
)
private val privateParameter = Regex(
    """(?i)(?:^|[&;])(?:h|hash|password|accesskey|access_key|auth|authkey|oauth|token|private|passcode|jwt|session|sig|signature|access_token|api_key)(?:=|[&;]|$)"""
)
private val broadcastNumeric = Regex("""[1-9][0-9]{0,17}""")
private val publicSlug = Regex("""[a-zA-Z0-9_-]{1,100}""")
private val streamerName = Regex("""[a-zA-Z0-9_]{2,25}""")
private val redditPostId = Regex("""[a-z0-9]{4,12}""")
private val clipSlug = Regex("""[a-zA-Z0-9_-]{5,160}""")
private val twitchSections = setOf("videos", "settings", "directory", "search", "downloads", "inventory",
    "subscriptions", "creatorcamp", "store", "jobs", "about", "privacy", "drops", "wallet", "browse", "turbo",
    "friends", "messages", "clips", "clip", "login", "signup", "activate", "account", "embed", "products",
    "communities", "following", "moderator", "broadcast", "dashboard", "teams", "team", "p", "prime")

private fun broadcastUri(url: String): URI? {
    val clean = publicAsset(url) ?: return null
    val uri = URI(clean)
    if (uri.port !in setOf(-1, 443) || uri.rawPath.contains("%2f", true) || '\\' in uri.path ||
        uri.path.split('/').any { it == "." || it == ".." }) return null
    return uri
}

internal fun broadcastRoute(url: String): BroadcastRoute? {
    val uri = broadcastUri(url) ?: return null
    if (privateParameter.containsMatchIn(uri.query.orEmpty()) || broadcastWall.containsMatchIn(uri.path))
        return null
    val host = uri.host.lowercase()
    val segments = uri.path.removePrefix("/").removeSuffix("/").split('/')
    val first = segments.first()
    return when (host) {
        "vimeo.com", "www.vimeo.com", "player.vimeo.com" -> {
            val embedded = host == "player.vimeo.com"
            val id = when {
                embedded && segments.size == 2 && first == "video" -> segments[1]
                embedded -> return null
                segments.size == 1 -> first
                segments.size == 3 && first == "channels" && publicSlug.matches(segments[1]) -> segments[2]
                segments.size == 4 && first == "groups" && publicSlug.matches(segments[1]) &&
                    segments[2] == "videos" -> segments[3]
                else -> return null
            }
            if (!broadcastNumeric.matches(id)) return null
            val official = "https://vimeo.com/$id"
            val page = if (embedded) "https://player.vimeo.com/video/$id" else "https://vimeo.com/" + segments.joinToString("/")
            BroadcastRoute(BroadcastKind.VIMEO, id, page, official, embedded)
        }
        "twitch.tv", "www.twitch.tv", "m.twitch.tv", "clips.twitch.tv", "player.twitch.tv" ->
            twitchRoute(host, segments, uri.rawQuery.orEmpty())
        "www.reddit.com", "reddit.com", "old.reddit.com", "m.reddit.com", "redd.it" -> {
            val id = when {
                host == "redd.it" && segments.size == 1 -> first
                host == "redd.it" -> return null
                first == "comments" && segments.size in 2..3 -> segments[1]
                first in listOf("r", "user") && segments.size in 4..5 && publicSlug.matches(segments[1]) &&
                    segments[2] == "comments" -> segments[3]
                else -> return null
            }
            if (!redditPostId.matches(id)) return null
            val official = "https://www.reddit.com/comments/$id/"
            val page = if (host == "redd.it") "https://redd.it/$id" else "https://$host${uri.rawPath.trimEnd('/')}/"
            BroadcastRoute(BroadcastKind.REDDIT, id, page, official)
        }
        else -> null
    }
}

private fun twitchRoute(host: String, path: List<String>, query: String): BroadcastRoute? {
    fun video(id: String) = id.takeIf(broadcastNumeric::matches)
        ?.let { BroadcastRoute(BroadcastKind.TWITCH_VIDEO, it, "https://www.twitch.tv/videos/$it") }
    fun clip(id: String) = id.takeIf { clipSlug.matches(it) && it.lowercase() !in twitchSections }
        ?.let { BroadcastRoute(BroadcastKind.TWITCH_CLIP, it, "https://clips.twitch.tv/$it") }
    fun channel(name: String) = name.lowercase().takeIf { streamerName.matches(it) && it !in twitchSections }
        ?.let { BroadcastRoute(BroadcastKind.TWITCH_CHANNEL, it, "https://www.twitch.tv/$it") }
    if (host == "player.twitch.tv" || host == "clips.twitch.tv" && path == listOf("embed")) {
        if (host == "player.twitch.tv" && path != listOf("")) return null
        val key = query.split('&').singleOrNull { it.substringBefore('=') in setOf("clip", "channel", "video") }
            ?: return null
        val value = key.substringAfter('=', "")
        return when {
            host == "clips.twitch.tv" && key.startsWith("clip=") -> clip(value)
            host != "player.twitch.tv" -> null
            key.startsWith("video=") -> video(value.removePrefix("v"))
            key.startsWith("channel=") -> channel(value)
            else -> null
        }
    }
    return when {
        host == "clips.twitch.tv" -> path.singleOrNull()?.let(::clip)
        path.size == 2 && path[0] == "videos" -> video(path[1])
        path.size == 3 && path[1] == "clip" && streamerName.matches(path[0]) -> clip(path[2])
        path.size == 1 -> channel(path[0])
        else -> null
    }
}
