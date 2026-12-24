package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.nodes.Document

private val slug = Regex("""/[A-Za-z0-9_-]{3,100}/?""")
private val tiktok = Regex("""/t/[A-Za-z0-9_-]{3,100}/?""")
private val instaShare = Regex("""/share/(?:(?:reels?|p|tv|video)/)?[A-Za-z0-9_-]{3,100}/?""")
private val facebookShare = Regex("""/(?:share/[vrp]/[A-Za-z0-9_-]{3,100}|share/[A-Za-z0-9_-]{10,100}|v/[A-Za-z0-9_-]{8,100})/?""")
private val externalTarget = Regex("""(?i)(?:^|[;&])(?:url|redirect(?:_uri)?|next|dest(?:ination)?|target|return_?to|u|private|accesskey|access_key|hash)=""")
private val gates = setOf("login", "signin", "logout", "accounts", "auth", "challenge", "captcha", "consent",
    "private", "checkpoint", "paywall", "mobile_center")

internal fun socialForward(uri: URI) = externalTarget.containsMatchIn(uri.query.orEmpty())

/** Only first-party share routes. Require a complete publication identifier
 * before using the page, and keep that identity across subsequent redirects. */
internal fun socialAlias(raw: String): SocialSite? {
    val address = rememberedUrl(publicAsset(raw) ?: return null) ?: return null
    val uri = URI(address)
    if (uri.port !in listOf(-1, 443) || uri.rawPath != uri.path || socialForward(uri) ||
        uri.path.trimEnd('/').substringAfterLast('/').lowercase() in gates) return null
    val path = uri.path
    return when (uri.host.lowercase()) {
        "pin.it", "www.pin.it" -> SocialSite.PINTEREST.takeIf { slug.matches(path) }
        "fb.watch", "www.fb.watch", "m.fb.watch" -> SocialSite.FACEBOOK.takeIf { slug.matches(path) }
        "vm.tiktok.com", "vt.tiktok.com" -> SocialSite.TIKTOK.takeIf { slug.matches(path) }
        "www.tiktok.com", "m.tiktok.com", "tiktok.com" -> SocialSite.TIKTOK.takeIf { tiktok.matches(path) }
        "www.instagram.com", "m.instagram.com", "instagram.com" -> SocialSite.INSTAGRAM.takeIf {
            instaShare.matches(path) && path.trimEnd('/').substringAfterLast('/') !in setOf("reel", "reels", "video")
        }
        "www.facebook.com", "m.facebook.com", "facebook.com", "www.fb.com", "fb.com", "m.fb.com" ->
            SocialSite.FACEBOOK.takeIf { facebookShare.matches(path) }
        else -> null
    }
}

internal class SocialLinkError : IllegalStateException("No se pudo identificar la publicación del enlace compartido.")

/** The alias can be redirected differently after a pause or cache expiry.
 * A new selection is bound to the resolved post, independent of tracking
 * parameters, its current permalink shape and rotating file addresses. */
internal fun socialSelection(link: String, data: JSONObject, requested: String): String? {
    val old = "native-social"
    val site = socialAlias(link) ?: return old.takeIf { requested.isEmpty() || requested == old }
    val resolved = socialPost(data.text("webpage_url")) ?: return null
    if (resolved.site != site || resolved.id != data.text("id") || data.text("extractor") != "NativeSocial")
        return null
    val key = "native-social-" + manifestId(site.tag, resolved.id, resolved.photo.toString())
    return when (requested) {
        "", key -> key
        old -> old // Selections created before alias binding retain their original key.
        else -> null
    }
}

internal class SocialRedirect(private val initial: String, private val site: SocialSite) {
    private var steps = 0
    var resolved: SocialPost? = null
        private set
    private val token = URI(initial).path.trimEnd('/').substringAfterLast('/')
    fun check(raw: String): Boolean {
        if (++steps > 6) throw SocialLinkError()
        val url = publicAsset(raw) ?: throw SocialLinkError()
        val uri = URI(url)
        if (uri.port !in listOf(-1, 443) || uri.fragment != null) throw SocialLinkError()
        site.checkAccess(uri)
        if (site.owns(uri.host.lowercase()) &&
            (uri.host.substringBefore('.').lowercase() in gates ||
                uri.path.split('/').any { it.lowercase() in gates })) throw ProtectedMedia()
        if (socialForward(uri)) throw SocialLinkError()
        if (url == initial && steps == 1) return true
        val known = resolved
        if (known != null) {
            resolved = known.follow(url) ?: throw SocialLinkError()
            return true
        }
        val destination = socialPost(url)
        if (destination == null) {
            if (socialAlias(url) == site && uri.path.trimEnd('/').substringAfterLast('/') == token) return true
            throw SocialLinkError()
        }
        if (destination.site != site) throw SocialLinkError()
        resolved = destination
        return true
    }

    fun publication(document: Document? = null): SocialPost {
        resolved?.let { return it }
        if (document != null && steps > 0) {
            landing(document)?.let { return it }
            document.checkSocialAccess()
        }
        throw SocialLinkError()
    }

    /** Two explicit head declarations must independently name the same public
     * post. Do not resolve relative, scripted or refresh-based destinations. */
    private fun landing(document: Document): SocialPost? {
        if (site != SocialSite.FACEBOOK && site != SocialSite.INSTAGRAM && site != SocialSite.TIKTOK) return null
        val head = document.head().children()
        if (head.any { it.normalName() == "base" || it.attr("http-equiv").equals("refresh", true) }) return null
        val canonical = head.singleOrNull { it.normalName() == "link" && it.attr("rel").equals("canonical", true) }
            ?.attr("href")?.trim() ?: return null
        val graph = head.singleOrNull {
            it.normalName() == "meta" &&
                (it.attr("property").equals("og:url", true) || it.attr("name").equals("og:url", true))
        }?.attr("content")?.trim() ?: return null
        if ('#' in canonical || '#' in graph) return null
        val uri = runCatching { URI(canonical) }.getOrNull() ?: return null
        site.checkAccess(uri)
        val publication = socialPost(canonical)?.takeIf { it.site == site } ?: return null
        return publication.follow(graph)
    }
}
