package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val unrelated = Regex(
    """(?i)(?:^|[\s_-])(?:ad|ads|advert|advertising|sponsored|promo|banner|related|recommended|recommendations?|sidebar|sharebar|comments?|playlist|trending|navigation)(?:$|[\s_-])"""
)
private val hiddenElement = Regex("""(?i)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)(?:\s*!important)?\s*(?:$|;)""")
private val blockedPage = Regex(
    """(?i)^(?:access denied|forbidden|not found|page not found|video unavailable|private video|members only|sign ?in|log ?in|verify (?:your )?(?:age|identity)|just a moment|verification required|please wait|captcha|inicia sesión|suscríbete para|contenido bloqueado|masuk untuk|akses ditolak|video tidak tersedia|กรุณาเข้าสู่ระบบ|请先登录|访问受限)\b"""
)
private val blockedFlag = Regex(
    """(?i)["'](?:(?:isAccessibleForFree|allow_?download|can_?download|download_?enabled|can_?play)["']\s*:\s*["']?(?:false|0)|(?:no_?download|(?:is_?)?private|has_?drm|login_?required|requires_?login|(?:is_?)?geo_?blocked|paywall|is_?premium|requires_?subscription|age_?verification_?required)["']\s*:\s*["']?(?:true|1))\b"""
)

internal data class EmbeddedPage(
    val page: EmbedArticle,
    val title: String,
    val players: List<EmbedTarget>,
    val direct: JSONObject?,
    val poster: String = "",
    val manualId: String = "",
    val officialPlayer: String = "",
    val studio: StudioTrailer? = null
)

internal fun hiddenMediaElement(el: Element): Boolean {
    var item: Element? = el
    while (item != null) {
        if (item.hasAttr("hidden") || item.attr("aria-hidden").equals("true", true) ||
            item.normalName() == "template" || hiddenElement.containsMatchIn(item.attr("style"))) return true
        item = item.parent()
    }
    return false
}

private fun access(doc: Document, html: String) {
    if (blockedFlag.containsMatchIn(html) || blockedPage.containsMatchIn(doc.title().trim()) ||
        doc.select("video[controlslist],audio[controlslist]").any {
            it.attr("controlslist").contains("nodownload", true)
        } || doc.select("[itemprop=isAccessibleForFree]").any { it.attr("content").equals("false", true) } ||
        doc.select("form[action*=captcha],form[action*=age-verif],form[action*=verify-age],#age-verification," +
            "[data-age-gate],[data-paywall=true],[data-login-required=true],video[data-drm],audio[data-drm]," +
            ".download-countdown,.download-wait,.password-protected,.restricted-content").isNotEmpty() ||
        doc.select("input[type=password],form[action*=login],form[action*=signin],form[action*=sign-in]," +
            "#captcha,#challenge-form,.age-gate,.login-required,.paywall,.consent-required,[data-access=private]")
            .any { !hiddenMediaElement(it) } ||
        doc.select("h1").any { !hiddenMediaElement(it) && blockedPage.containsMatchIn(it.text().trim()) }
    ) throw ProtectedMedia()
}

private fun cleanContent(doc: Document, episode: Boolean) {
    doc.select("base,aside,nav,footer,template,noscript,[hidden],[aria-hidden=true],iframe[srcdoc]," +
        "link[rel=preload],style").remove()
    if (!episode) doc.select("script:not([type=application/ld+json])").remove()
    for (tag in doc.select("[class],[id],[style]")) {
        if (unrelated.containsMatchIn(tag.className() + " " + tag.id()) ||
            hiddenElement.containsMatchIn(tag.attr("style"))) tag.remove()
    }
}

private class ArticleReader(private val page: EmbedArticle, private val doc: Document) {
    private val address = URI(page.url)
    private val main = linkedMapOf<String, EmbedTarget>()
    private val structured = linkedMapOf<String, EmbedTarget>()
    private val alternatives = linkedMapOf<String, EmbedTarget>()
    private val meta = doc.select("meta[content]")
    private fun meta(key: String) = meta.firstOrNull {
        it.attr("property").equals(key, true) || it.attr("name").equals(key, true)
    }?.attr("content")?.trim().orEmpty()

    private fun target(raw: String): EmbedTarget? {
        if (raw.isBlank() || raw.length > 2048 || '\\' in raw || raw.startsWith('#') ||
            page.domain == "vidio.com") return null
        val absolute = runCatching { address.resolve(raw.trim()).toString() }.getOrNull() ?: return null
        return embedTarget(absolute)
    }

    private fun collect(destination: MutableMap<String, EmbedTarget>, value: EmbedTarget?) {
        if (value == null || destination.size > 8) return
        val key = value.service.name + ":" + value.key
        val previous = destination[key]
        if (previous == null || value.service == EmbedService.VIDIO && URI(value.url).path.startsWith("/watch/") ||
            value.service == EmbedService.REGIONAL && URI(previous.url).host.equals("em.iq.com", true) &&
                !URI(value.url).host.equals("em.iq.com", true))
            destination[key] = value
    }

    private fun frames() {
        val selector = "iframe,amp-iframe,embed[src],object[data],lite-youtube,amp-youtube,[data-youtube-id]," +
            "[data-embed-url],.fb-video[data-href],.instagram-media[data-instgrm-permalink]," +
            "blockquote[data-text-post-permalink],blockquote.tiktok-embed[cite]," +
            "blockquote.twitter-tweet a[href],.wp-block-embed a[href]," +
            "figure.video a[href],.video-player[data-link],.ver-anime__mirror[data-link]" +
            if (page.domain in pressHosts) ",.wp-block-embed__wrapper" else ""
        for (tag in doc.select(selector).take(80)) {
            if (page.domain in pressHosts && tag.hasClass("wp-block-embed__wrapper")) {
                collect(main, tag.wordPressPlayer())
                continue
            }
            if (tag.hasAttr("data-text-post-permalink")) {
                val link = target(tag.attr("data-text-post-permalink"))
                collect(main, link?.takeIf { it.service == EmbedService.THREADS })
                continue
            }
            val id = when (tag.normalName()) {
                "amp-youtube" -> tag.attr("data-videoid")
                "lite-youtube" -> tag.attr("videoid")
                else -> tag.attr("data-youtube-id")
            }
            val explicit = if (id.matches(Regex("[A-Za-z0-9_-]{11}")))
                target("https://www.youtube.com/embed/$id") else null
            val locations = listOf("src", "data-src", "data-lazy-src", "data-embed-url", "data",
                "data-href", "data-instgrm-permalink", "cite", "href", "data-link")
                .map { tag.attr(it).trim() }.filter { it.isNotEmpty() && it != "about:blank" && it != "#" }
            val frame = explicit ?: locations.firstOrNull()?.let(::target) ?: continue
            if (page.domain in pressHosts) {
                if (!tag.permitsPressPlayer(frame) || id.isNotEmpty() && explicit == null) continue
                val extra = if (explicit != null) locations else locations.drop(1)
                if (extra.any {
                        val second = target(it)
                        second?.service != frame.service || second.key != frame.key
                    }) continue
                tag.checkPressControls()
            }
            collect(main, frame)
        }
        for (node in doc.select("[itemscope][itemtype]").take(32)) {
            if (node.attr("itemtype").trimEnd('/').substringAfterLast('/') != "VideoObject") continue
            for (field in node.select("[itemprop=embedUrl],[itemprop=contentUrl]")) {
                if (field.parent()?.closest("[itemscope]") != node) continue
                for (attribute in listOf("content", "src", "href")) collect(structured, target(field.attr(attribute)))
            }
        }
        for (property in listOf("og:video:secure_url", "og:video:url", "og:video", "twitter:player"))
            collect(alternatives, target(meta(property)))
    }

    private fun linkedData() {
        var budget = 220
        var mismatch = false
        fun visit(value: Any?, depth: Int) {
            if (--budget < 0 || depth > 8) return
            when (value) {
                is JSONArray -> for (i in 0 until minOf(32, value.length())) visit(value.opt(i), depth + 1)
                is JSONObject -> {
                    if (page.domain in pressHosts && !page.pressDeclaration(value)) {
                        mismatch = true
                        return
                    }
                    socialGuard(value)
                    if (value.optBoolean("requiresSubscription") || value.optBoolean("isPremium") ||
                        value.optBoolean("ageVerificationRequired")) throw ProtectedMedia()
                    val array = value.optJSONArray("@type")
                    val types = if (array == null) listOf(value.socialValue("@type"))
                        else (0 until minOf(12, array.length())).map { array.optString(it) }
                    if (types.any { it.substringAfterLast('/') == "VideoObject" }) {
                        val embed = target(value.socialValue("embedUrl"))
                        val content = target(value.socialValue("contentUrl"))
                        if (embed != null && content != null &&
                            (embed.service != content.service || embed.key != content.key)) return
                        collect(structured, embed)
                        collect(structured, content)
                    }
                    for (key in listOf("@graph", "mainEntity", "video", "associatedMedia"))
                        if (value.has(key)) visit(value.opt(key), depth + 1)
                }
            }
        }
        for (node in doc.select("script[type=application/ld+json]").take(12)) {
            val previous = if (page.domain in pressHosts) structured.toMap() else emptyMap()
            mismatch = false
            visit(socialJson(node.data().trim()), 0)
            if (mismatch) {
                structured.clear()
                structured.putAll(previous)
                // The generic media reader sees this same document later.
                node.remove()
            }
        }
    }

    fun result(keepPublicVidio: Boolean): EmbeddedPage? {
        val canonical = doc.select("link[rel=canonical][href]").map { it.attr("href") }
        val declarations = canonical + doc.select("meta[property=og:url][content],meta[name=og:url][content]")
            .map { it.attr("content") }
        if (declarations.size > 16) return null
        for (field in declarations) {
            if (field.isBlank()) continue
            val url = runCatching { address.resolve(field.trim()).toString() }.getOrNull() ?: return null
            if (!page.accepts(url)) return null
        }
        if (page.domain == "vidio.com") {
            cleanContent(doc, false)
            val label = socialText(meta("og:title").ifEmpty { doc.title() }).take(200)
            return NativeEmbedVidio.document(page, doc, label, declarations.any { it.isNotBlank() }, keepPublicVidio)
        }
        if (page.domain in regionalVideoSites) {
            cleanContent(doc, true)
            return page.internationalPlayer(doc, declarations.any { it.isNotBlank() })
        }
        val press = page.domain in pressHosts
        val gallery: List<EmbedTarget>
        if (press) {
            // This WordPress theme adds the flag to the whole document
            // when comments are closed. The article itself remains visible.
            if (page.domain == "funnyordie.com") doc.body().removeClass("comment-hidden")
            cleanContent(doc, true)
            if (!page.preparePress(doc)) return null
            gallery = page.bolaPlayers(doc, canonical.any { it.isNotBlank() }) ?: return null
            doc.select("script:not([type=application/ld+json])").remove()
        } else gallery = emptyList()
        linkedData()
        val episode = page.episodeSite()
        if (!press) cleanContent(doc, episode != null)
        val title = socialText(meta("og:title").ifEmpty { doc.title() }).take(200)
        if (page.domain in manualArticleHosts) {
            // A selected server or explicit quality button outranks unrelated preview frames.
            val manual = NativeEmbedManual(page, doc, title, episode)
            if (manual.matches()) return manual.read()
        }
        if (episode != null) doc.select("script:not([type=application/ld+json])").remove()
        frames()
        if (main.isEmpty()) for (frame in gallery) collect(main, frame)
        // Visible frames establish order. Structured records may specify an exact public watch
        // document for the same ID, but cannot insert an unrelated recommended player.
        val players = when {
            main.isNotEmpty() -> main.apply {
                for ((key, value) in structured) if (key in main) collect(main, value)
            }
            structured.isNotEmpty() -> structured
            else -> alternatives
        }
        if (players.size > 8) return null
        val direct = if (players.isEmpty()) page.declaredMedia(doc, title) ?:
            if (canonical.any { it.isNotBlank() }) page.studioPreview(doc, title) else null
        else null
        if (players.isEmpty() && direct == null)
            return if (canonical.any { it.isNotBlank() }) page.studioPlayer(doc) else null
        return EmbeddedPage(page, title, players.values.toList(), direct)
    }
}

internal fun embeddedPage(article: EmbedArticle, html: String, keepPublicVidio: Boolean): EmbeddedPage? {
    if (html.length !in 1..4_000_000 || '<' !in html) return null
    val doc = Jsoup.parse(html, article.url)
    access(doc, html)
    if (article.domain == NativeMusical.DOMAIN) {
        cleanContent(doc, false)
        return NativeMusical.declared(article, doc)
    }
    return ArticleReader(article, doc).result(keepPublicVidio)
}
