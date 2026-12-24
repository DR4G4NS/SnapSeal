package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private fun objects(value: Any?): List<JSONObject> = when (value) {
    is JSONObject -> listOf(value)
    is JSONArray -> (0 until minOf(60, value.length())).mapNotNull { value.optJSONObject(it) }
    else -> emptyList()
}

private fun MaturePost.mediaNode(root: Element, audio: Boolean): Element? {
    val nodes = mutableListOf<Element>()
    val identified = mutableListOf<Element>()
    for (node in root.select(if (audio) "video,audio" else "video")) {
        if (!node.matureContent()) continue
        when (playerIdentity(node)) {
            true -> identified.add(node)
            null -> nodes.add(node)
            false -> continue
        }
        if (identified.size > 1 || nodes.size > 64) return null
    }
    if (identified.isNotEmpty()) return identified.single()
    if (nodes.size <= 1) return nodes.singleOrNull()
    return nodes.singleOrNull { it.closest("#player,#video-player,[itemprop=video],main,article") != null }
}

/** The selected document carries all declarations. Reading it performs no subrequests. */
internal class MatureDocument(private val post: MaturePost, private val doc: Document) {
    private val meta = doc.select("meta[content]")
    private fun meta(name: String) = meta.firstOrNull {
        it.attr("property").equals(name, true) || it.attr("name").equals(name, true)
    }?.attr("content")?.trim().orEmpty()
    private val title by lazy {
        socialText(meta("og:title").ifBlank { doc.title() }).ifBlank { post.site }.take(200)
    }

    private fun openGraph(tracks: MatureTracks) {
        val fields = mutableMapOf<String, String>()
        for (tag in meta) {
            val key = tag.attr("property").ifBlank { tag.attr("name") }.lowercase()
            if (key != "og:video" && !key.startsWith("og:video:")) continue
            val raw = tag.attr("content").trim()
            if (raw.isBlank()) continue
            val address = key == "og:video" || key == "og:video:url" || key == "og:video:secure_url"
            if (!address && key !in setOf("og:video:width", "og:video:height", "og:video:type")) continue
            val value = if (address) {
                runCatching { post.page.resolve(raw).toString() }.getOrNull() ?: return
            } else raw
            val previous = fields.put(if (address) "url" else key, value)
            if (previous != null && previous != value) return
        }
        fun value(key: String) = fields[key].orEmpty()
        tracks.add(value("url"), value("og:video:height"), value("og:video:type"),
            value("og:video:width").toIntOrNull() ?: 0)
    }

    fun read(): JSONObject? {
        val canonical = doc.select("link[rel=canonical][href]").map { it.attr("href") } +
            meta.filter { it.attr("property").equals("og:url", true) || it.attr("name").equals("og:url", true) }
                .map { it.attr("content") }
        if (canonical.size > 16) return null
        for (locator in canonical) {
            if (locator.isBlank()) continue
            val page = runCatching { post.page.resolve(locator).toString() }.getOrNull() ?: return null
            if (!post.accepts(page)) return null
        }
        val structured = structuredVideo()
        if (post.site == "Erome") {
            val groups = doc.select(".media-group").filter { it.matureContainer() }
            if (groups.isNotEmpty()) return album(groups)
        }
        val tracks = MatureTracks(post)
        val main = post.mediaNode(doc, false)
        if (main != null) tracks.html(main)
        tracks.declaredPlayer(doc, post)
        if (structured != null) {
            tracks.title = structured.socialValue("name", "headline")
            if (tracks.duration == 0) tracks.duration = structured.socialSeconds("duration")
            for (obj in listOf(structured) + objects(structured.opt("encoding"))) {
                checkMatureRecord(obj)
                if (obj !== structured && post.entityMatch(obj) == false) continue
                tracks.add(obj.socialValue("contentUrl"), obj.socialValue("height"),
                    obj.socialValue("encodingFormat"), obj.socialInt("width"))
            }
        }
        if (tracks.empty) openGraph(tracks)
        if (tracks.duration == 0) tracks.duration = meta("video:duration").toIntOrNull() ?: 0
        return tracks.json(title)
    }

    private fun structuredVideo(): JSONObject? {
        val videos = mutableListOf<JSONObject>()
        videos += matureMicrodata(doc)
        for (item in doc.select("script[type=application/ld+json]:not([src])").take(12)) {
            if (!item.matureContent()) continue
            val roots = objects(matureLiteral(item.data()))
            for (root in roots) {
                checkMatureRecord(root)
                for (entity in listOf(root) + objects(root.opt("@graph"))) {
                    checkMatureRecord(entity)
                    val rows = listOf(entity) + objects(entity.opt("mainEntity")) + objects(entity.opt("video"))
                    for (row in rows) {
                        checkMatureRecord(row)
                        if (row.matureVideoType()) {
                            if (videos.size >= 80) return null
                            videos.add(row)
                        }
                    }
                }
            }
        }
        return post.chooseEntity(videos)
    }

    private fun album(groups: List<Element>): JSONObject? {
        if (groups.size > 100 || groups.any { it.parent()?.closest(".media-group") != null }) return null
        val entries = JSONArray()
        for ((index, group) in groups.withIndex()) {
            if (group.matureHidden()) continue
            val node = post.mediaNode(group, true) ?: continue
            val tracks = MatureTracks(post)
            tracks.html(node)
            val item = tracks.json(title) ?: continue
            entries.put(item.put("playlist_index", index + 1))
        }
        if (entries.length() == 0) return null
        return JSONObject().put("title", title).put("extractor", post.site)
            .put("_type", "multi_video").put("playlist_count", groups.size).put("entries", entries)
    }
}
