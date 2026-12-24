package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** A user-supplied legacy publication can explicitly name a current TikTok
 * post. Never guess the creator, expand an opaque short code or query a catalog. */
internal object NativeMusical {
    const val DOMAIN = "musical.ly"
    val origins = setOf(DOMAIN, "www.musical.ly", "share.musemuse.cn")
    private val publishers = setOf("tiktok.com", "www.tiktok.com", "m.tiktok.com")
    private val legacyVideo = Regex("""/v/([1-9][0-9]{2,31})\.html""")
    private val legacyQuery = Regex("""id=([1-9][0-9]{2,31})""")
    private val postPath = Regex("""/@([A-Za-z0-9_][A-Za-z0-9_.]{0,63})/video/([1-9][0-9]{2,31})/?""")

    fun source(uri: URI): EmbedArticle? {
        val host = uri.host?.lowercase() ?: return null
        if (host !in origins || uri.scheme != "https" || uri.userInfo != null || uri.port !in listOf(-1, 443) ||
            uri.rawFragment != null || uri.rawPath != uri.path) return null
        val match = when {
            host != "share.musemuse.cn" && uri.path == "/tiktok/video" ->
                legacyQuery.matchEntire(uri.rawQuery.orEmpty())
            uri.rawQuery == null -> legacyVideo.matchEntire(uri.rawPath)
            else -> null
        } ?: return null
        return EmbedArticle(uri.toString(), DOMAIN, match.groupValues[1])
    }

    private fun destination(raw: String, id: String): SocialPost? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.host?.lowercase() !in publishers) return null
        PageMedia.checkRedirect(raw)
        if (privateEmbedQuery(uri)) throw ProtectedMedia()
        if (uri.rawQuery != null || uri.rawFragment != null || uri.rawPath != uri.path) return null
        val path = postPath.matchEntire(uri.rawPath) ?: return null
        if (path.groupValues[2] != id || ".." in path.groupValues[1] || path.groupValues[1].endsWith('.')) return null
        val post = socialPost(raw) ?: return null
        return post.takeIf { it.site == SocialSite.TIKTOK && it.id == id && !it.photo && it.author == path.groupValues[1] }
    }

    private fun declarations(doc: Document) = doc.select("link[rel=canonical][href]").map { it.attr("href") } +
        doc.select("meta[property=og:url][content],meta[name=og:url][content]").map { it.attr("content") }

    private fun identity(post: SocialPost) = "native-manual-" + manifestId(DOMAIN, post.id, post.author.lowercase())

    /** Only a canonical declaration or a first-party quotation can identify
     * the migrated post. A random link or a generic HTML player cannot. */
    fun declared(page: EmbedArticle, doc: Document): EmbeddedPage? {
        if (source(URI(page.url)) != page) return null
        PageAccess(URI(page.url)).check(doc)
        val fields = declarations(doc) + doc.select("blockquote.tiktok-embed[cite]").map { it.attr("cite") }
        if (fields.size !in 1..8) return null
        val candidates = mutableListOf<SocialPost>()
        for (raw in fields) {
            val address = runCatching { URI(page.url).resolve(raw.trim()) }.getOrNull() ?: return null
            val legacy = source(address)
            if (legacy != null && legacy.key == page.key) continue
            candidates += destination(address.toString(), page.key) ?: return null
        }
        val post = candidates.distinctBy { it.author.lowercase() }.singleOrNull() ?: return null
        val target = EmbedTarget(EmbedService.MUSICAL, post.id, post.url)
        return EmbeddedPage(page, socialText(doc.title()), listOf(target), null, manualId = identity(post))
    }

    private fun parse(post: SocialPost, html: String): JSONObject? {
        if (html.length !in 1..4_000_000 || '<' !in html) return null
        val doc = Jsoup.parse(html, post.url)
        val page = SocialPage(post, doc)
        if (!page.readable()) return null
        PageAccess(URI(post.url)).check(doc)
        val fields = declarations(doc)
        if (fields.size > 8) return null
        for (raw in fields) {
            val value = runCatching { URI(post.url).resolve(raw.trim()).toString() }.getOrNull() ?: return null
            val other = destination(value, post.id) ?: return null
            if (!post.author.equals(other.author, true)) return null
        }
        // The exact item record is required, even if a page also contains an unrelated video tag.
        val data = page.tiktok() ?: return null
        if (!data.text("uploader").equals(post.author, true) || data.text("id") != post.id) return null
        data.identifyManualPlayer(identity(post))
        return data
    }

    internal suspend fun article(
        page: EmbedArticle,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text
    ): EmbeddedPage? {
        if (source(URI(page.url)) != page) return null
        var redirected: SocialPost? = null
        val html = fetch(page.url, 4_000_000, NativeSocial.pageHeaders) { next ->
            when {
                redirected != null -> false
                next == page.url -> true
                else -> destination(next, page.key)?.also { redirected = it } != null
            }
        }
        return withContext(Dispatchers.Default) {
            val post = redirected ?: return@withContext embeddedPage(page, html, false)
            val data = parse(post, html) ?: return@withContext null
            EmbeddedPage(page, data.text("title"), emptyList(), data.put("webpage_url", page.url))
        }
    }

    internal suspend fun player(
        target: EmbedTarget,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text
    ): JSONObject? {
        if (target.service != EmbedService.MUSICAL) return null
        val post = destination(target.url, target.key) ?: return null
        val html = fetch(post.url, 4_000_000, NativeSocial.pageHeaders) { next -> next == post.url }
        return withContext(Dispatchers.Default) { parse(post, html) }
    }
}
