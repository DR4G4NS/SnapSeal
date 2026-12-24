package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Public Vidio documents reached directly or from a declared Bola frame.
 * A watch or embed URL identifies a publication. It is never a video file. */
internal object NativeEmbedVidio {
    private const val provider = "NativeVidio"
    private val headers = mapOf("Accept" to "text/html,application/xhtml+xml", "Accept-Language" to "es,en;q=0.8")

    internal suspend fun read(
        page: EmbedArticle, keepPlayer: Boolean,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text
    ): EmbeddedPage? {
        val target = embedTarget(page.url) ?: return null
        if (page.domain != "vidio.com" || target.service != EmbedService.VIDIO || target.key != page.key) return null
        val clean = embedArticle(target.url) ?: return null
        val html = try {
            fetch(clean.url, 4_000_000, headers, clean::accepts)
        } catch (failure: NativeHttpError) {
            when (failure.status) {
                401, 403, 451 -> throw ProtectedMedia()
                404, 410 -> return null
                else -> throw failure
            }
        }
        return withContext(Dispatchers.Default) { embeddedPage(clean, html, keepPlayer) }
    }

    private fun metadata(target: EmbedTarget, title: String) = JSONObject()
        .put("extractor", provider).put("id", target.key).put("title", title)
        .put("webpage_url", target.url).put("official_player", target.url).put("formats", JSONArray())

    internal fun reply(page: EmbeddedPage): JSONObject? {
        val target = embedTarget(page.page.url) ?: return null
        if (target.service != EmbedService.VIDIO || target.key != page.page.key ||
            page.page.domain != "vidio.com" || page.players.isNotEmpty() || page.officialPlayer != target.url)
            return null
        return verified(target, page.direct ?: metadata(target, page.title))
    }

    internal fun verified(target: EmbedTarget, data: JSONObject): JSONObject? {
        if (target.service != EmbedService.VIDIO || embedTarget(target.url) != target ||
            data.text("extractor") != provider || data.text("id") != target.key || data.text("title").isBlank() ||
            data.text("webpage_url") != target.url || data.text("official_player") != target.url ||
            data.has("entries")) return null
        data.requireBroadcastAccess()
        val formats = data.optJSONArray("formats") ?: return null
        val page = embedArticle(target.url) ?: return null
        if (formats.length() > 16 || formats.length() > 0 && data.optBoolean("is_live")) return null
        for (i in 0 until formats.length()) {
            val row = formats.optJSONObject(i) ?: return null
            row.requireBroadcastAccess()
            val file = page.publisherFormat(DeclaredFile(row.text("url")), ownHost = false) ?: return null
            if (listOf("format_id", "url", "ext", "protocol").any { row.text(it) != file.text(it) }) return null
        }
        data.identifyManualPlayer("native-manual-" + manifestId("vidio", target.key))
        return data
    }

    private fun Element.source(): DeclaredFile? {
        val url = listOf("src", "data-src", "data-source", "data-video-src")
            .map { attr(it).trim() }.filter { it.isNotBlank() && it != "about:blank" }
            .distinct().singleOrNull() ?: return null
        val height = listOf("height", "res", "label", "data-quality").firstNotNullOfOrNull {
            attr(it).trim().lowercase().removeSuffix("p").toIntOrNull()
        } ?: 0
        return DeclaredFile(url, attr("type"), height = height, width = attr("width").toIntOrNull() ?: 0)
    }

    internal fun document(page: EmbedArticle, doc: Document, title: String,
                          canonical: Boolean, keepPlayer: Boolean): EmbeddedPage? {
        val target = embedTarget(page.url) ?: return null
        if (target.service != EmbedService.VIDIO || target.key != page.key) return null
        val base = URI(target.url)
        fun matches(raw: String): Boolean {
            val absolute = runCatching { base.resolve(raw.trim()).toString() }.getOrNull() ?: return false
            return page.accepts(absolute)
        }
        val declarations = doc.declaredVideos().map { item ->
            val content = item.video.socialValue("contentUrl")
            val id = item.identity(page.key, ::matches)
            val result = when {
                id == false -> false
                content.isBlank() -> id
                matches(content) -> true
                embedTarget(content)?.service == EmbedService.VIDIO -> false
                else -> id
            }
            item to result
        }
        val exact = declarations.filter { it.second == true }.map { it.first }
        for (declaration in exact) declaration.check()
        val selection = exact.distinctBy { it.video.toString() }
        if (selection.size > 1) return null
        val marked = selection.singleOrNull()
        val selected = marked ?: declarations.singleOrNull()?.takeIf { it.second == null }?.first
        selected?.check()
        val video = selected?.video
        val all = doc.select("[data-video-id]").filterNot { it.unrelatedVideo() }
        val scopes = all.filter { it.attr("data-video-id") == page.key &&
            it.parents().none { p -> p.hasAttr("data-video-id") && p.attr("data-video-id") != page.key } }
        if (all.isNotEmpty() && scopes.isEmpty()) return null
        if (scopes.count { it.parent()?.closest("[data-video-id]") == null } > 1) return null
        if (scopes.isEmpty() && declarations.isNotEmpty() && video == null) return null
        val owner = scopes.firstOrNull() ?: doc.selectFirst("main") ?: doc.body()
        fun eligible(el: Element): Boolean = page.publisherOwns(el)
        if (owner.restrictedBroadcast() || owner.parents().any { it.restrictedBroadcast() } ||
            owner.select("video,source,[download],[data-download-url],[data-download-enabled]," +
                "[data-allow-download],[data-download-disabled],[data-downloadable],[data-can-download]," +
                "[data-private],[data-drm],[data-requires-login],[data-requires-subscription]")
                .any { eligible(it) && it.restrictedBroadcast() }) throw ProtectedMedia()
        val elements = owner.select("video").filter(::eligible)
        if (elements.size > 1) return null
        val element = elements.singleOrNull()
        val player = element != null || owner.select("#player,.video-player,[data-player]").any(::eligible)
        val name = socialText(video.socialValue("name").ifBlank { title }.ifBlank { "Vidio" })
        val live = video?.currentBroadcast() == true || owner.closest("[data-live=true],[data-live=1]") != null ||
            element?.closest("[data-live=true],[data-live=1]") != null
        val formats = linkedMapOf<String, JSONObject>()
        fun add(file: DeclaredFile, fromSchema: Boolean) {
            val row = page.publisherFormat(file, ownHost = fromSchema) ?: return
            formats.putIfAbsent(row.text("url"), row)
            if (formats.size > 16) throw NativeLimit()
        }
        if (!live && element != null) {
            val access = PageAccess(base)
            val tags = element.select("video,source").filter { eligible(it) && access.belongs(it) }
            if (tags.size > 32) throw NativeLimit()
            for (tag in tags) tag.source()?.let { add(it, false) }
        }
        if (!live) for (file in page.publisherDownloads(owner)) add(file, true)
        if (!player && marked == null && !(canonical && video != null) && formats.isEmpty()) return null
        if (!live && marked != null) {
            for (file in marked.video.downloadActions(page.key, ::matches)) add(file, true)
            if (marked.video.authorizesDownload())
                for (file in marked.video.declaredEncodings(page.key, ::matches)) add(file, true)
        }
        if (formats.isEmpty() && !keepPlayer) return null
        val result = if (formats.isEmpty()) null else metadata(target, name)
            .put("duration", video.socialSeconds("duration")).put("formats", JSONArray(formats.values))
            .apply {
                val image = video?.optJSONArray("thumbnailUrl")?.optString(0)
                    ?: video.socialValue("thumbnailUrl").ifBlank { element?.attr("poster").orEmpty() }
                page.asset(image)?.takeIf { photoUrl(it) != null }?.let { put("thumbnail", it) }
                identifyManualPlayer("native-manual-" + manifestId("vidio", target.key))
            }
        return EmbeddedPage(page, name, emptyList(), result, officialPlayer = target.url)
    }
}
