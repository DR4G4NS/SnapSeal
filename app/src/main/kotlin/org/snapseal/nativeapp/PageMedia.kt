package org.snapseal.nativeapp

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** A public asset explicitly identified as media by the page. Keys are stable
 * across refreshes. Expiring CDN locations are never saved in the transfer. */
internal data class PageSource(val key: String, val url: String, val title: String, val image: String,
                               val author: String, val position: Int = 0, val height: Int = 0, val seconds: Int = 0,
                               val wix: List<WixQuality> = emptyList(), val html: HtmlSource? = null)

/** A site's explicit refusal is terminal for this publication. Unrelated playlist rows, sidebars
 * and recommendation cards are neither permission signals nor media candidates. */
internal class PageAccess(private val page: URI, private val music: MusicLink? = musicPageLink(page.toString())) {
    private val hidden = "[hidden],[aria-hidden=true],template"
    private val unrelated = "aside,nav,footer,template,.related,.related-videos,.recommendations," +
        ".recommended,.suggestions,[data-recommendation],[data-related]"

    private fun samePublication(raw: String): Boolean {
        if (raw.isBlank() || raw.startsWith('#')) return true
        val target = runCatching { page.resolve(raw.substringBefore('#')) }.getOrNull() ?: return false
        if (mediaUrl(target.toString()) != null) return true
        if (music != null) return music.matches(target.toString())
        if (page.host.lowercase().removePrefix("www.").removePrefix("m.") in internationalVideoSites)
            return embedArticle(page.toString())?.accepts(target.toString()) == true
        return target.host.equals(page.host, true) && target.path?.trimEnd('/') == page.path?.trimEnd('/') &&
            (target.rawQuery == null || target.rawQuery == page.rawQuery)
    }

    fun belongs(tag: Element): Boolean {
        if (tag.closest(unrelated) != null) return false
        if (music != null) {
            val player = tag.closest("audio,video")
            if (player != null) {
                val slug = player.attr("data-slug").ifBlank { player.attr("data-dns") }
                if (slug.isNotBlank() && slug != music.slug) return false
            }
            val row = tag.closest("#js-cnt-musicas li")
            if (row != null && row.select("a[href]").none {
                    it.closest("li") == row && music.matches(it.absUrl("href"))
                }) return false
        }
        val scope = tag.closest("[itemscope]") ?: return true
        val identity = scope.attr("itemid").ifBlank {
            val field = scope.select("[itemprop=url]").firstOrNull { it.parent()?.closest("[itemscope]") == scope }
            field?.attr("href")?.ifBlank { field.attr("content") }.orEmpty()
        }
        return identity.isBlank() || samePublication(identity)
    }

    fun check(doc: Document): List<Pair<Int, JSONObject>> {
        for (tag in doc.select("audio[controlslist],video[controlslist],input[type=password]," +
            "[itemprop=isAccessibleForFree],[data-login-required=true],[data-age-gate=true]," +
            "[data-paywall=true],[data-download-disabled=true],[data-allow-download=false]," +
            "[data-download-allowed=false],[data-private=true],[data-protected=true]," +
            "video[data-drm],audio[data-drm],source[data-drm]")) {
            if (!belongs(tag)) continue
            if (tag.normalName() == "input" && tag.attr("type").equals("password", true)) {
                if (tag.closest(hidden) == null) throw ProtectedMedia()
            } else if (tag.attr("controlslist").split(Regex("\\s+")).any { it.equals("nodownload", true) } ||
                tag.attr("itemprop").equals("isAccessibleForFree", true) &&
                    tag.attr("content").ifBlank { tag.ownText() }.trim().lowercase() in setOf("false", "no", "0") ||
                tag.hasAttr("data-drm") && tag.attr("data-drm").lowercase() !in setOf("none", "false", "0") ||
                tag.attr("data-login-required") == "true" || tag.attr("data-age-gate") == "true" ||
                tag.attr("data-paywall") == "true" || tag.attr("data-download-disabled") == "true" ||
                tag.attr("data-allow-download") == "false" || tag.attr("data-download-allowed") == "false" ||
                tag.attr("data-private") == "true" || tag.attr("data-protected") == "true") throw ProtectedMedia()
        }
        val media = mutableListOf<Pair<Int, JSONObject>>()
        var parsed = 0
        fun collect(node: Any?, depth: Int) {
            if (depth > 6 || parsed++ > 120) return
            when (node) {
                is JSONArray -> for (i in 0 until minOf(30, node.length())) collect(node.opt(i), depth + 1)
                is JSONObject -> {
                    val types = node.optJSONArray("@type")?.let { array ->
                        (0 until minOf(16, array.length())).map { array.optString(it) }
                    } ?: listOf(node.text("@type"))
                    val kind = types.map { it.removePrefix("https://schema.org/").removePrefix("http://schema.org/") }
                    val playable = kind.any { it == "VideoObject" || it == "AudioObject" }
                    val identity = (node.opt("url") as? String)?.takeUnless { it == node.text("contentUrl") }.orEmpty()
                    if (!samePublication(identity)) return
                    if (playable || kind.any { it in setOf("", "WebPage", "Article", "NewsArticle", "MusicRecording",
                            "MusicAlbum", "MusicPlaylist", "PodcastEpisode", "CreativeWork") }) {
                        if (music == null) socialGuard(node) else node.checkMusicAccess(music.site, music.collection)
                        if (playable) media += parsed to node
                    }
                    for (name in listOf("@graph", "video", "audio", "mainEntity", "associatedMedia"))
                        if (node.has(name)) collect(node.opt(name), depth + 1)
                }
            }
        }
        for (script in doc.select("script[type=application/ld+json]").take(10)) {
            if (!belongs(script)) continue
            val body = script.data().trim()
            if (body.length <= 250_000) collect(socialJson(body), 0)
        }
        return media
    }
}

internal object PageMedia {
    private const val LIMIT = 4_000_000

    /** Denied and rate-limited responses must not become a generic "no formats" retry. */
    internal fun checkStatus(status: Int) {
        if (status in setOf(401, 403, 429, 451)) throw NativeHttpError(status)
    }

    internal fun checkRedirect(raw: String) {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return
        if (uri.path.orEmpty().split('/').any {
                it.lowercase() in setOf("login", "log-in", "signin", "sign-in", "captcha", "checkpoint",
                    "age-gate", "verify-age", "paywall", "consent")
            }) throw ProtectedMedia()
    }

    /** A single generic inspection can continue in the compatibility reader.
     * Retain only the selected rows of a complete HTML response for that same
     * inspection. Never retain the document, an error or a partial response. */
    internal class Inspection(
        private val address: String,
        private val fetch: suspend (String) -> List<PageSource>? = { readPage(it, null) }
    ) {
        private var rows: List<PageSource>? = null

        suspend fun sources(url: String): List<PageSource> {
            currentCoroutineContext().ensureActive()
            if (url != address) return fetch(url).orEmpty()
            rows?.let { return it }
            return fetch(url)?.also { rows = it }.orEmpty()
        }
    }

    suspend fun sources(url: String, pictures: PostPictures? = null): List<PageSource> =
        readPage(url, pictures).orEmpty()

    private suspend fun readPage(url: String, pictures: PostPictures?): List<PageSource>? = withContext(Dispatchers.IO) {
        if (rememberedUrl(url) == null || mediaUrl(url) != null) return@withContext null
        val spotlight = Spotlight.id(url)
        val thread = URI(url).takeIf(ThreadMedia::belongsToSite)
        var target = url
        repeat(5) {
            ensureActive()
            val location = URL(publicAsset(target) ?: return@withContext null)
            val web = location.openConnection() as HttpsURLConnection
            try {
                web.instanceFollowRedirects = false
                web.connectTimeout = 9000
                web.readTimeout = 13000
                web.setRequestProperty("Accept", "text/html,application/xhtml+xml")
                web.setRequestProperty("Accept-Language", "es,en;q=0.8")
                val status = web.responseCode
                checkStatus(status)
                when (status) {
                    301, 302, 303, 307, 308 -> {
                        val destination = web.getHeaderField("Location") ?: return@withContext null
                        target = URL(location, destination).toString()
                        checkRedirect(target)
                        if (rememberedUrl(target) == null ||
                            !NativeInternationalCricket.redirect(url, target) ||
                            (spotlight != null && Spotlight.id(target) != spotlight) ||
                            thread != null && !ThreadMedia.samePost(thread, URI(target))) return@withContext null
                    }
                    200 -> {
                        if (!web.contentType.orEmpty().contains("html", ignoreCase = true) ||
                            web.contentLengthLong > LIMIT) return@withContext null
                        val html = web.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            val body = StringBuilder()
                            val data = CharArray(16384)
                            while (body.length <= LIMIT) {
                                ensureActive()
                                val count = reader.read(data, 0, minOf(data.size, LIMIT + 1 - body.length))
                                if (count < 0) break
                                body.append(data, 0, count)
                            }
                            body.toString()
                        }
                        if (html.length !in 1..LIMIT) return@withContext null
                        return@withContext parse(html, target, pictures)
                    }
                    else -> return@withContext null
                }
            } finally { web.disconnect() }
        }
        null
    }

    fun parse(html: String, source: String, pictures: PostPictures? = null): List<PageSource> {
        val page = URI(rememberedUrl(source) ?: return emptyList())
        if (html.length !in 1..LIMIT) return emptyList()
        val document = Jsoup.parse(html, source)
        val access = PageAccess(page)
        val structured = access.check(document)
        NativeInternationalCricket.sources(page, document, structured)?.let { return it }
        if (Spotlight.id(source) != null) return Spotlight.sources(page, document)
        if (ThreadMedia.belongsToSite(page)) return ThreadMedia.parse(page, document, pictures)
        val results = mutableListOf<PageSource>()
        fun meta(name: String) = document.selectFirst("meta[property=$name],meta[name=$name]")?.attr("content").orEmpty()
        val title = (meta("og:title").ifEmpty { document.title() }).take(200)
        val image = publicAsset(meta("og:image")).orEmpty()
        val author = meta("author").take(120)
        fun add(key: String, raw: String, mime: String = "", label: String = title, artist: String = author,
                element: HtmlSource? = null) {
            if (results.size >= 16 || raw.isBlank() || raw.startsWith('#')) return
            val absolute = runCatching { page.resolve(raw.trim()).toString() }.getOrNull() ?: return
            val url = mediaUrl(absolute, mime) ?: return
            if (url == source || url != linkIn(url) || results.any { row ->
                    row.url == url || row.wix.any { it.url == url }
                }) return
            results += PageSource(key, url, label, image, artist, html = element)
        }
        val bandcamp = page.host == "bandcamp.com" || page.host.endsWith(".bandcamp.com")
        if (bandcamp && page.path.startsWith("/track/")) {
            // Only use the public preview advertised by the visible audio player.
            val published = document.selectFirst("[data-tralbum]")?.attr("data-tralbum")
            val data = published?.trim()?.let { musicObject(it) }
            val row = data?.bandTrack { address ->
                val target = runCatching { page.resolve(address) }.getOrNull()
                target != null && target.host.equals(page.host, true) &&
                    target.path?.trimEnd('/') == page.path?.trimEnd('/') && rememberedUrl(target.toString()) != null
            }
            if (row != null) {
                add("preview", row.optJSONObject("file")?.text("mp3-128").orEmpty(),
                    "audio/mpeg", row.text("title").ifBlank { title }, data.text("artist"))
            }
        }
        val tags = document.select("video[src],audio[src],video source[src],audio source[src]")
        val owners = mutableMapOf<Element, HtmlPlayer>()
        for ((index, tag) in tags.take(16).withIndex()) {
            if (!access.belongs(tag) || hiddenMediaElement(tag) ||
                tag.closest("[inert],wix-video[data-video-info]") != null) continue
            val root = tag.closest("audio,video") ?: continue
            val mime = tag.attr("type").substringBefore(';').trim().lowercase()
            if (!htmlMediaType(mime)) continue
            val owner = owners.getOrPut(root) { root.htmlPlayer(access) }
            add("element-$index", tag.absUrl("src"), mime,
                element = HtmlSource(owner, mime, if (owner.audio) 0 else tag.sourceHeight()))
        }
        for (kind in listOf("video", "audio")) {
            val mime = meta("og:$kind:type")
            for (suffix in listOf(":secure_url", ":url", "")) add("og-$kind-$suffix", meta("og:$kind$suffix"), mime)
        }
        add("twitter-stream", meta("twitter:player:stream"), meta("twitter:player:stream:content_type"))

        // Schema.org Microdata uses contentUrl for the actual file and embedUrl for a player.
        // Require an owning media object. Arbitrary itemprop attributes are not enough.
        val items = document.select("[itemscope][itemtype]").filter { item ->
            item.attr("itemtype").split(' ').any {
                it.removePrefix("https://").removePrefix("http://").trimEnd('/') in
                    setOf("schema.org/VideoObject", "schema.org/AudioObject")
            }
        }
        for ((index, item) in items.take(16).withIndex()) {
            if (!access.belongs(item)) continue
            fun property(name: String): String {
                val element = item.select("[itemprop=$name]").firstOrNull {
                    it.parent()?.closest("[itemscope]") == item
                } ?: return ""
                for (attr in listOf("content", "href", "src")) {
                    if (element.hasAttr(attr)) return element.attr(attr)
                }
                return element.text()
            }
            add("microdata-$index", property("contentUrl"), property("encodingFormat"),
                property("name").take(200).ifBlank { title })
        }

        for (player in document.wixSources(access, image, author)) {
            // HTML and Open Graph can repeat one of the same renditions. Keep one grouped
            // entry in the original place instead of picking just that one file.
            val files = player.wix.map { it.url }.toSet()
            val slot = results.indexOfFirst { it.url in files }
            if (slot >= 0) {
                results.removeAll { it.url in files }
                results.add(slot, player)
            } else if (results.size < 16) results.add(player)
        }
        for ((index, node) in structured) {
            add("json-$index", node.text("contentUrl"), node.text("encodingFormat"),
                node.text("name").ifBlank { title })
        }
        return results
    }
}
