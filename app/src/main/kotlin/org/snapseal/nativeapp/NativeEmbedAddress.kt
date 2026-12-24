package org.snapseal.nativeapp

import java.net.URI

/** Matching these names is local. Manual aliases are never expanded, tested or visited on launch.
 * Only the HTTPS article explicitly selected by the user can enter this branch. */
internal val manualArticleHosts = setOf(
    "wapking.com", "freshmaza.info", "yumvideo.com", "vuclip.com", "dailytube.in", "hotsouth.net",
    "mirchifun.com", "animeflv.net", "animeflv.one", "mp4mania.com", "elanimeonline.com", "animalog.com.br",
    "animeq.com.br", "animeyt.tv", "atozmp3.co", "djpunjab.com", "tubetamil.com", "filmywap.com", "videoming.com",
    "live.cima4u.tv", "jkanime.net", "joymovies.com", "indianmoviepro.com", "yevideo.com", "yovideo.in"
)
private val blockedArticleRoute = Regex(
    """(?i)(?:^|[./_-])(?:age[-_]?verif(?:ication|y)|verify[-_]?age|login|signin|auth|captcha|challenge|checkpoint|private|consent|paywall|membership|subscribe|blocked|checkout|locked)(?:[./_-]|$)"""
)
private val privateQuery = Regex("""(?i)(?:^|[&;])(?:access_?key|authkey|hash|pass|private|ticket|bearer|secret|pwd)=""")
private val listing = setOf("home", "index", "index.html", "search", "results", "trending", "feed", "profile",
    "author", "users", "user", "account", "category", "categories", "tag", "tags", "channel", "channels",
    "archive", "playlist", "playlists", "redirect", "go", "api", "upload", "share", "ads", "premium")
private val bolaId = Regex("""/(?:[^/]+/)?(?:read|video)/([0-9]{3,16})(?:/[^/]+)?/?""")
private val thaiId = Regex("""(?:^|/)([0-9]{3,18})(?:\.html?)?/?$""")
private val sharedId = Regex("""/(?:video|music|audio|mp3|file|embed|embedMP3|embedVideo)/([a-zA-Z0-9_-]{3,96})(?:/[^/]+)?/?""")
private val vidioPath = Regex("""/(watch|embed)/([0-9]{3,18})(?:-[a-zA-Z0-9_-]{1,220})?/?""")
private val youkuId = Regex("""/(?:v_show/id_|video/)([A-Za-z0-9_-]{6,90}={0,2})(?:\.html?)?/?""")
private val youkuInternational = Regex("""/v/v_show/id_([A-Za-z0-9_-]{6,90}={0,2})\.html?""")
private val iqInternational = Regex("""/(?:short|play)/(?:[A-Za-z0-9_][A-Za-z0-9_-]{0,180}-)?([a-z0-9]{8,18})""")
private val iqFrame = Regex("""id=([a-z0-9]{8,18})""")
internal val internationalVideoSites = setOf("youku.tv", "iq.com")
internal val regionalVideoSites = internationalVideoSites + setOf("youku.com", "tudou.com", "iqiyi.com")
private val localeQuery = Regex("""lang=[a-zA-Z]{2}(?:[_-][a-zA-Z]{2})?""")
private val tudouShow = Regex("""showid=[a-zA-Z0-9]{10,48}""")
private val pressRedirect = Regex("""(?i)(?:^|[&;])(?:url|redirect|redirect_uri|to|target|next|callback)=""")
private val iqiyiId = Regex("""/(?:v_|w_)([a-zA-Z0-9_-]{4,100})\.html?/?""")
private val knownVidio = setOf("www.vidio.com", "vidio.com", "m.vidio.com")

private fun vidioId(uri: URI): String? {
    val id = vidioPath.matchEntire(uri.rawPath)?.groupValues?.get(2) ?: return null
    if (!publicVideoPath(uri)) return null
    val ids = uri.query.orEmpty().split('&', ';').filter {
        it.substringBefore('=').lowercase() in setOf("id", "video", "video_id", "vidio_id")
    }
    if (ids.size > 1 || ids.any { it.substringAfter('=', "") != id }) return null
    return id
}

internal fun privateEmbedQuery(uri: URI) = privateQuery.containsMatchIn(uri.query.orEmpty())

internal fun embedUri(raw: String): URI? {
    val clean = rememberedUrl(publicAsset(raw) ?: return null) ?: return null
    val uri = URI(clean)
    if (uri.port !in listOf(-1, 443) || privateEmbedQuery(uri) ||
        uri.rawPath.contains("%2f", true) || uri.rawPath.contains("%5c", true) ||
        uri.path.split('/').any { it == ".." || it == "." }) return null
    return uri
}

internal data class EmbedArticle(val url: String, val domain: String, val key: String) {
    fun accepts(raw: String): Boolean {
        val destination = publicAsset(raw)?.let(::URI) ?: return false
        if (blockedArticleRoute.containsMatchIn(destination.host + destination.path)) throw ProtectedMedia()
        val next = embedArticle(raw) ?: return false
        return next.domain == domain && next.key == key
    }
}

internal fun embedArticle(raw: String): EmbedArticle? {
    val uri = embedUri(raw) ?: return null
    if (mediaUrl(uri.toString()) != null || blockedArticleRoute.containsMatchIn(uri.host + uri.path)) return null
    val host = uri.host.lowercase()
    if (host in NativeMusical.origins) return NativeMusical.source(uri)
    val bare = host.removePrefix("www.").removePrefix("m.")
    if (host.startsWith("www.m.") && (bare in regionalVideoSites || bare in pressHosts)) return null
    if ((bare in pressHosts || bare == "video.mthai.com") && pressRedirect.containsMatchIn(uri.query.orEmpty()))
        return null
    if (bare in regionalVideoSites || host in setOf("v.youku.com", "play.tudou.com")) {
        if ('#' in raw) return null
        if (uri.rawQuery != null && when {
            bare in internationalVideoSites -> !localeQuery.matches(uri.rawQuery)
            host == "play.tudou.com" -> !tudouShow.matches(uri.rawQuery)
            else -> true
        }) return null
    }
    val path = uri.path.orEmpty().trimEnd('/')
    val parts = path.trim('/').split('/')
    if (path.isEmpty() || parts.first().lowercase() in listing || parts.any { it.isBlank() }) return null
    fun page(domain: String, key: String?) = key?.let { EmbedArticle(uri.toString(), domain, it) }
    return when {
        host == "em.iq.com" && uri.rawPath == "/player.html" && '#' !in raw -> {
            val key = iqFrame.matchEntire(uri.rawQuery.orEmpty())?.groupValues?.get(1)?.takeIf { id ->
                id.any(Char::isDigit)
            }
            page("iq.com", key)
        }
        bare == "bola.com" -> page(bare, bolaId.matchEntire(path)?.groupValues?.get(1))
        bare in setOf("mthai.com", "video.mthai.com") -> page("mthai.com", thaiId.find(path)?.groupValues?.get(1))
        host == "blog.4shared.com" -> page(host, path)
        bare == "4shared.com" -> page(bare, sharedId.matchEntire(path)?.groupValues?.get(1))
        bare == "funnyordie.com" && parts.size >= 2 -> page(bare, path)
        host in knownVidio -> page("vidio.com", vidioId(uri))
        host in setOf("v.youku.com", "www.youku.com", "youku.com", "play.tudou.com", "www.tudou.com", "tudou.com") -> {
            val clean = uri.rawPath.trimEnd('/').replace("%3d", "=", ignoreCase = true)
            page(if (host.endsWith("tudou.com")) "tudou.com" else "youku.com",
                youkuId.matchEntire(clean)?.groupValues?.get(1))
        }
        bare == "iqiyi.com" -> page(bare, iqiyiId.matchEntire(uri.rawPath)?.groupValues?.get(1))
        bare in internationalVideoSites -> {
            val clean = uri.rawPath.trimEnd('/').replace("%3d", "=", ignoreCase = true)
            val key = if (bare == "youku.tv") youkuInternational.matchEntire(clean)?.groupValues?.get(1)
            else iqInternational.matchEntire(clean)?.groupValues?.get(1)?.takeIf { id -> id.any(Char::isDigit) }
            page(bare, key)
        }
        bare in manualArticleHosts -> page(bare, path + "?" + uri.rawQuery.orEmpty())
        else -> null
    }
}

internal enum class EmbedService {
    YOUTUBE, DAILY, ARCHIVE, PEER, SOCIAL, THREADS, MUSIC, MUSICAL, VIDIO, BROADCAST, JOY, REGIONAL
}
internal data class EmbedTarget(val service: EmbedService, val key: String, val url: String)

/** Only player forms with a known public identity. Nothing here follows arbitrary frame URLs. */
internal fun embedTarget(raw: String): EmbedTarget? {
    val uri = embedUri(raw) ?: return null
    val host = uri.host.lowercase()
    val path = uri.rawPath
    val url = uri.toString()
    val youTube = NativeYouTube.page(url)
    if (youTube != null) return EmbedTarget(EmbedService.YOUTUBE, youTube.id, youTube.url)
    if (host in setOf("vimeo.com", "www.vimeo.com", "player.vimeo.com",
            "www.twitch.tv", "m.twitch.tv", "twitch.tv", "player.twitch.tv", "clips.twitch.tv")) {
        val route = broadcastRoute(url) ?: return null
        return EmbedTarget(EmbedService.BROADCAST, route.kind.name + "/" + route.id, route.page)
    }
    if (host in knownVidio) {
        val id = vidioId(uri) ?: return null
        return EmbedTarget(EmbedService.VIDIO, id, "https://$host$path")
    }
    if (regionalVideoSites.any { host == it || host.endsWith(".$it") }) {
        val article = embedArticle(raw)?.takeIf { it.domain in regionalVideoSites } ?: return null
        return EmbedTarget(EmbedService.REGIONAL, "${article.domain}/${article.key}", article.url)
    }
    ThreadMedia.frame(uri)?.let { return it }
    NativeDaily.target(uri)?.let { return it }
    NativeProviders.target(uri)?.let { return it }
    musicPageLink(url)?.takeUnless { it.short || it.collection }?.let { track ->
        return EmbedTarget(EmbedService.MUSIC, "${track.site.id}/${track.owner}/${track.slug}", track.url)
    }
    val page = if (host in setOf("www.instagram.com", "instagram.com")) {
        "https://$host" + path.trimEnd('/').removeSuffix("/embed/captioned").removeSuffix("/embed")
    } else url
    val post = socialPost(page) ?: return null
    val owner = if (post.site == SocialSite.BLUESKY) post.author else ""
    return EmbedTarget(EmbedService.SOCIAL, post.site.tag + "/" + owner + "/" + post.id, post.url)
}
