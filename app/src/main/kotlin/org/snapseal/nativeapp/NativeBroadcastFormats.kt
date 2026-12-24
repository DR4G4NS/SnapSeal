package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Element

private val sourceOnly = Regex("""(?i)(?:^|[^a-z])(?:source|original|fuente)(?:[^a-z]|$)""")
private val heightLabel = Regex("""(?i)(?<![0-9])([1-9][0-9]{1,3})p(?![a-z0-9])""")

internal class BroadcastDownloads(private val route: BroadcastRoute) {
    private val formats = linkedMapOf<String, JSONObject>()
    private val authorized = setOf(BroadcastKind.VIMEO, BroadcastKind.TWITCH_CLIP)

    private fun add(file: DeclaredFile) {
        val asset = route.rendition(file.url) ?: return
        val link = asset.link
        if (route.kind == BroadcastKind.VIMEO && (sourceOnly.containsMatchIn(file.label) ||
                sourceOnly.containsMatchIn(URI(link).path))) return
        if (!asset.accepts(file.type)) return
        val labels = heightLabel.findAll(file.label.take(500)).map { it.groupValues[1].toInt() }.distinct().toList()
        if (labels.size > 1 || labels.isNotEmpty() && file.height > 0 && labels.single() != file.height) return
        val height = file.height.takeIf { it > 0 } ?: labels.singleOrNull() ?: 0
        if (link !in formats && formats.size >= 16) return
        val entry = formats.getOrPut(link) {
            JSONObject().put("format_id", asset.id).put("url", link)
                .put("ext", asset.ext).put("protocol", asset.protocol)
                .put("vcodec", "unknown").put("acodec", "unknown")
        }
        if (!entry.has("height") && height in 1..16_384) entry.put("height", height)
        if (!entry.has("width") && file.width in 1..16_384) entry.put("width", file.width)
        if (!entry.has("filesize") && file.size in 1..100_000_000_000L) entry.put("filesize", file.size)
    }

    private fun control(node: Element, root: Element) {
        if (node.unrelatedVideo() || node.closest("[disabled],form") != null) return
        val href = when {
            node.hasAttr("data-download-url") -> node.attr("data-download-url")
            node.tagName() == "a" && node.hasAttr("download") -> node.attr("href")
            route.kind in authorized && (node.tagName() == "video" ||
                node.tagName() == "source" && node.parent()?.normalName() == "video") &&
                generateSequence(node) { if (it === root) null else it.parent() }.any { it.authorizesDownload() } ->
                node.attr("src")
            else -> return
        }
        if (href.isBlank() || node.hasAttr("data-is-source") &&
            node.attr("data-is-source").lowercase() !in setOf("false", "0", "no")) return
        val address = runCatching { URI(route.page).resolve(href.trim()).toString() }.getOrNull() ?: return
        val label = listOf("data-quality", "data-rendition", "label", "download", "aria-label", "title")
            .joinToString(" ") { node.attr(it).take(120) } + " " + node.text().take(120)
        val type = if (node.tagName() in setOf("video", "source", "a")) node.attr("type") else ""
        add(DeclaredFile(address, type, label, node.attr("data-height").toIntOrNull() ?: 0,
            node.attr("data-width").toIntOrNull() ?: 0))
    }

    fun read(root: Element, elements: List<Element>, video: JSONObject?, vimeo: VimeoDeclaration?): JSONArray {
        if (route.embedded || route.kind == BroadcastKind.TWITCH_CHANNEL) return JSONArray()
        if (route.kind == BroadcastKind.TWITCH_VIDEO) {
            // Past broadcasts need a matching, explicit action from the
            // publisher. Never treat a clip or playback URL as a recording.
            if (root.attr("data-video-id") == route.id && root.authorizesDownload())
                for (item in elements.take(64)) control(item, root)
            if (video?.authorizesDownload() == true)
                video.downloadActions(route.id, route::references).forEach(::add)
            return JSONArray(formats.values)
        }
        for (item in elements.take(64)) control(item, root)
        if (video != null) {
            video.downloadActions(route.id, route::references).forEach(::add)
            if (route.kind in authorized && video.authorizesDownload())
                video.declaredEncodings(route.id, route::references).forEach(::add)
        }
        if (vimeo != null) {
            val permission = vimeo.video.authorizesDownload() || video?.authorizesDownload() == true ||
                root.attr("data-video-id") == route.id && root.authorizesDownload()
            for (file in vimeo.files) {
                // An action for one rendition can confirm its dimensions without enabling the rest.
                if (permission || file.url in formats) add(file)
            }
        }
        return JSONArray(formats.values)
    }
}
