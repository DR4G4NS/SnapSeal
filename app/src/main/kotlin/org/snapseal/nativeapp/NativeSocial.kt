package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup

/**
 * Public post HTML only. Each redirect must still name the requested post.
 * No API discovery, account requests, JavaScript execution or media retries.
 */
internal object NativeSocial {
    private const val LIMIT = 4_000_000
    fun supports(url: String): Boolean = socialPost(url) != null || socialAlias(url) != null

    internal val pageHeaders = mapOf(
        "Accept" to "text/html,application/xhtml+xml", "Accept-Language" to "es,en;q=0.8"
    )

    suspend fun extract(url: String, restricted: Boolean = false, pictures: PostPictures? = null): JSONObject? =
        read(url, restricted, pictures, NativeWeb::text)

    internal suspend fun read(
        url: String, restricted: Boolean, pictures: PostPictures?,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String
    ): JSONObject? {
        val post = socialPost(url)
        if (post != null) {
            var identity: SocialPost = post
            val html = fetch(post.url, LIMIT, pageHeaders) { next ->
                val accepted = identity.follow(next)
                if (accepted != null) identity = accepted
                accepted != null
            }
            return resolve(identity, html, restricted, pictures, NativeYouTube::extract)
        }
        val site = socialAlias(url) ?: return null
        val start = url.substringBefore('#')
        val redirects = SocialRedirect(start, site)
        val html = fetch(start, LIMIT, pageHeaders, redirects::check)
        redirects.resolved?.let { return resolve(it, html, restricted, pictures, NativeYouTube::extract) }
        // Some share pages serve the publication in place. Never open a link from the HTML.
        return withContext(Dispatchers.Default) {
            if (html.length !in 1..LIMIT || '<' !in html) throw SocialLinkError()
            val document = Jsoup.parse(html, start)
            val destination = redirects.publication(document)
            analyze(SocialPage(destination, document, pictures))?.media
        }
    }

    internal suspend fun resolve(
        post: SocialPost, html: String, restricted: Boolean, pictures: PostPictures? = null,
        player: suspend (String, Boolean) -> JSONObject?
    ): JSONObject? {
        val choice = withContext(Dispatchers.Default) { analyze(post, html, pictures) } ?: return null
        choice.media?.let { return it }
        val frame = choice.youtube ?: return null
        val data = player(frame, restricted) ?: return null
        socialGuard(data)
        return data.put("webpage_url", post.url)
    }

    private data class Choice(val media: JSONObject?, val youtube: String? = null)

    /** Separate the document parser from the network so fixtures use exactly the production code. */
    internal fun parse(url: String, html: String, pictures: PostPictures? = null): JSONObject? =
        socialPost(url)?.let { analyze(it, html, pictures)?.media }

    private fun analyze(post: SocialPost, html: String, pictures: PostPictures?): Choice? {
        if (html.length !in 1..LIMIT || '<' !in html) return null
        return analyze(SocialPage(post, Jsoup.parse(html, post.url), pictures))
    }

    private fun analyze(page: SocialPage): Choice? {
        val post = page.post
        if (!page.readable()) return null
        val native = when (post.site) {
            SocialSite.INSTAGRAM -> page.instagram()
            SocialSite.FACEBOOK -> page.facebook()
            SocialSite.TIKTOK -> page.tiktok()
            SocialSite.X -> page.twitter()
            SocialSite.PINTEREST -> page.pinterest()
            SocialSite.KWAI, SocialSite.SNACK -> page.kwai()
            SocialSite.VK -> page.vkontakte()
            SocialSite.OK -> page.odnoklassniki()
            SocialSite.BLUESKY -> null
        }
        if (post.photo) return null
        if (native != null) return Choice(native)
        if (!page.allowStandaloneVideo || page.pictures?.hasImages == true) return null
        if (post.slot > 0) return null
        page.publicPlayer()?.let { return Choice(it) }
        page.declaredVideo()?.let { return Choice(it) }
        return page.vkYoutube()?.let { Choice(null, it) }
    }
}

internal enum class SocialSite(val tag: String, val origins: Set<String>, val assets: Set<String>) {
    INSTAGRAM("ig", setOf("instagram.com"), setOf("cdninstagram.com", "fbcdn.net")),
    FACEBOOK("fb", setOf("facebook.com", "fb.com"), setOf("fbcdn.net", "fbsbx.com")),
    TIKTOK("tt", setOf("tiktok.com"), setOf("tiktok.com", "tiktokcdn.com", "tiktokcdn-us.com",
        "tiktokcdn-eu.com", "tiktokv.com", "byteoversea.com", "ibytedtos.com", "muscdn.com")),
    X("x", setOf("x.com", "twitter.com"), setOf("video.twimg.com", "pbs.twimg.com")),
    BLUESKY("bsky", setOf("bsky.app"), setOf("video.bsky.app", "cdn.bsky.app")),
    PINTEREST("pin", setOf("pinterest.com", "pinterest.es", "pinterest.ca", "pinterest.co.uk",
        "pinterest.com.mx", "pinterest.com.br", "pinterest.de", "pinterest.fr", "pinterest.it",
        "pinterest.pt", "pinterest.cl", "pinterest.com.au"), setOf("pinimg.com")),
    VK("vk", setOf("vk.com", "vk.ru", "vkvideo.ru", "vkvideo.com"),
        setOf("vkuser.net", "vkuserlive.ru", "vk-cdn.net", "cdn-vk.ru", "userapi.com",
            "vkuser.ru", "vkvideo.ru", "vkvideo.com", "vk.com", "mycdn.me", "vk-cdn.com")),
    OK("ok", setOf("ok.ru", "odnoklassniki.ru"),
        setOf("ok.ru", "okcdn.ru", "mycdn.me", "cdn-vk.ru", "vkuser.net", "userapi.com")),
    KWAI("kwai", setOf("kwai.com"), setOf("kwai.net", "kwai.com", "kwai-video.com", "kwaicdn.com")),
    SNACK("snack", setOf("snackvideo.com"), setOf("kwai.net", "snackvideo.com", "kwai-video.com", "kwaicdn.com"));

    fun owns(host: String) = origins.any { host == it || host.endsWith(".$it") }
}

internal data class SocialPost(
    val site: SocialSite, val url: String, val id: String, val author: String = "", val slot: Int = 0,
    val photo: Boolean = false
) {
    fun samePost(other: SocialPost?) = other != null && other.site == site && other.id == id &&
        (site != SocialSite.BLUESKY || other.author.equals(author, true)) &&
        (site != SocialSite.TIKTOK || photo == other.photo) &&
        (site != SocialSite.TIKTOK && site != SocialSite.INSTAGRAM ||
            author.isEmpty() || other.author.isEmpty() || author.equals(other.author, true)) &&
        (slot == 0 || other.slot == 0 || slot == other.slot && photo == other.photo)

    fun acceptRedirect(next: String) = follow(next) != null

    /** A short permalink may not yet identify its author. Once a first-party
     * redirect supplies one, another hop cannot silently replace it. */
    fun follow(next: String): SocialPost? {
        val uri = runCatching { URI(next) }.getOrNull() ?: return null
        site.checkAccess(uri)
        val destination = socialPost(next) ?: return null
        if (!samePost(destination)) return null
        return if (author.isEmpty() && destination.author.isNotEmpty() &&
            (site == SocialSite.TIKTOK || site == SocialSite.INSTAGRAM)) destination else this
    }
}

private val accessHosts = setOf("login", "signin", "auth", "oauth", "sso", "captcha", "challenge", "consent")
private val socialBarrier = Regex("""(?i)(?:^|/)(?:login|signin|log-in|auth|checkpoint|challenge|captcha|paywall|consent)(?:$|/|\.)""")
private val privateQuery = Regex("""(?i)(?:^|[&;])(?:access_?key|hash|private|authkey)(?:=|&|;|$)""")
private val numericId = Regex("""[0-9]{3,32}""")
private val shortCode = Regex("""[A-Za-z0-9_-]{3,64}""")
private val vkPost = Regex("""(?:video|clip)(-?[0-9]{1,20}_[0-9]{1,20})""")
private val vkId = Regex("""-?[0-9]{1,20}_[0-9]{1,20}""")
private val publicUsername = Regex("""[A-Za-z0-9_.:-]{1,128}""")

internal fun SocialSite.checkAccess(uri: URI) {
    val host = uri.host?.lowercase() ?: return
    if (owns(host) && (host.substringBefore('.') in accessHosts ||
            socialBarrier.containsMatchIn(uri.path.orEmpty()))) throw ProtectedMedia()
}

/** Restrict dispatch to permalinks. A feed or an account can contain dozens of unrelated videos. */
internal fun socialPost(raw: String): SocialPost? {
    val url = rememberedUrl(publicAsset(raw) ?: return null) ?: return null
    val uri = URI(url)
    if (uri.port !in listOf(-1, 443)) return null
    val host = uri.host.lowercase()
    val service = SocialSite.entries.firstOrNull { it.owns(host) } ?: return null
    if (host.substringBefore('.') in accessHosts || socialBarrier.containsMatchIn(uri.path)) return null
    val path = uri.path.orEmpty().trim('/').split('/')
    if (path.any { it == "." || it == ".." || it.isBlank() }) return null
    if (privateQuery.containsMatchIn(uri.query.orEmpty())) return null
    if (service == SocialSite.INSTAGRAM || service == SocialSite.FACEBOOK || service == SocialSite.TIKTOK) {
        if (uri.rawPath.startsWith("//") || uri.rawPath.count { it == '/' } != uri.path.count { it == '/' } ||
            socialForward(uri)) return null
    }
    fun post(id: String?, author: String = "", pattern: Regex = numericId): SocialPost? {
        if (id == null || !pattern.matches(id) || author.isNotEmpty() && !publicUsername.matches(author)) return null
        return SocialPost(service, url, id, author)
    }
    return when (service) {
        SocialSite.INSTAGRAM -> {
            // /share/reel/<token> is a redirect, not a post by an account called "share".
            if (path.first().equals("share", true)) return null
            val index = path.indexOfFirst { it in setOf("p", "reel", "reels", "tv", "video") }
            if (index !in 0..1 || path.size != index + 2) return null
            if (path[index] in setOf("reel", "reels") && path.last() == "audio") return null
            post(path.last(), if (index == 1) path.first() else "", shortCode)
        }
        SocialSite.FACEBOOK -> {
            val ids = uri.query.orEmpty().split('&', ';').filter { it.substringBefore('=').equals("v", true) }
            if (ids.size > 1) return null
            val video = ids.singleOrNull()?.substringAfter('=', "")
            when {
                path.size == 1 && path.first() in setOf("watch", "video.php", "watch.php") -> post(video)
                video != null && video != path.last() -> null
                path.size == 2 && path.first() in setOf("reel", "reels", "videos") -> post(path.last())
                path.size in 3..4 && path[1] == "videos" -> post(path.last(), path.first())
                else -> null
            }
        }
        SocialSite.X -> {
            val canonical = path.size >= 4 && path.take(3) == listOf("i", "web", "status")
            val position = if (canonical) 3 else 2
            if (!canonical && (path.size < 3 || path[1] !in setOf("status", "statuses"))) return null
            val suffix = path.drop(position + 1)
            val slot = when {
                suffix.isEmpty() || suffix == listOf("video") -> 0
                suffix.size == 2 && suffix[0] in setOf("video", "photo") && suffix[1] in setOf("1", "2", "3", "4") ->
                    suffix[1].toInt()
                else -> return null
            }
            post(path[position], if (canonical) "" else path.first())?.copy(slot = slot, photo = suffix.firstOrNull() == "photo")
        }
        SocialSite.BLUESKY -> if (path.size == 4 && path[0] == "profile" && path[2] == "post")
            post(path.last(), path[1], shortCode) else null
        SocialSite.TIKTOK, SocialSite.KWAI, SocialSite.SNACK -> when {
            path.first() == "@" -> null
            service == SocialSite.TIKTOK && path.size == 3 && path[0].startsWith('@') && path[1] == "photo" ->
                post(path.last(), path.first().drop(1))?.copy(photo = true)
            path.size == 3 && path[0].startsWith('@') && path[1] == "video" ->
                post(path.last(), path.first().drop(1))
            path.size == 2 && path.first() == "video" -> post(path.last())
            service == SocialSite.TIKTOK && (path.size == 2 && path.first() == "v" ||
                path.size == 3 && path.take(2) == listOf("share", "video") ||
                path.size == 4 && path.take(3) == listOf("i18n", "share", "video")) ->
                post(path.last().removeSuffix(".html"))
            else -> null
        }
        SocialSite.PINTEREST -> if (path.size == 2 && path[0] == "pin")
            post(path[1].substringAfterLast("--")) else null
        SocialSite.OK -> if (path.size == 2 && path.first() in setOf("video", "videoembed"))
            post(path.last()) else null
        SocialSite.VK -> when {
            path.size != 1 -> null
            path[0] == "video_ext.php" -> {
                val fields = uri.rawQuery.orEmpty().split('&')
                if (fields.count { it.startsWith("oid=") } != 1 ||
                    fields.count { it.startsWith("id=") } != 1) return null
                val query = fields.associate { it.substringBefore('=') to it.substringAfter('=', "") }
                post(query["oid"] + "_" + query["id"], pattern = vkId)
            }
            else -> post(vkPost.matchEntire(path[0])?.groupValues?.get(1), pattern = vkId)
        }
    }
}
