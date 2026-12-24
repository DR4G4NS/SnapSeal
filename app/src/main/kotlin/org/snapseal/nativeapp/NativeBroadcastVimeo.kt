package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.nodes.Document

private val playerAssignment = Regex("""^(?:window\.|(?:var|const|let)\s+)?playerConfig\s*=\s*""")
private val scriptTypes = setOf("", "application/json", "application/javascript", "text/javascript")

/** A public Vimeo listing can identify itself independently of an unusable
 * player. Require both canonical declarations and the video's public URL.
 * Never visit or offer the rejected frame, or expose formats from this page. */
internal fun BroadcastRoute.publicVimeoPageOnly(item: DeclaredVideo, canonical: List<String>, og: List<String>): Boolean {
    if (kind != BroadcastKind.VIMEO || embedded || canonical.isEmpty() || og.isEmpty()) return false
    fun publicPage(raw: String): Boolean {
        val address = runCatching { URI(page).resolve(raw.trim()).toString() }.getOrNull() ?: return false
        val link = broadcastRoute(address) ?: return false
        return !link.embedded && same(link)
    }
    if (!canonical.all(::publicPage) || !og.all(::publicPage) ||
        item.video.socialValue("url").let { it.isBlank() || !publicPage(it) }) return false
    val frame = runCatching { URI(item.video.socialValue("embedUrl")) }.getOrNull() ?: return false
    if (frame.scheme != "https" || frame.host != "player.vimeo.com" || frame.userInfo != null ||
        frame.port !in setOf(-1, 443) || frame.rawFragment != null || frame.rawPath != "/video/$id" ||
        frame.rawQuery.isNullOrBlank()) return false
    return item.identity(id, ::references, pageOnly = true) == true
}

/** Only a complete inline object for this video. No config URL, reconstructed
 * address or secondary network request is used. Progressive files describe
 * renditions. Download permission is checked separately on the public page. */
internal data class VimeoDeclaration(val video: JSONObject, val files: List<DeclaredFile>)

internal fun BroadcastRoute.vimeoDeclarations(doc: Document): List<VimeoDeclaration> {
    if (kind != BroadcastKind.VIMEO) return emptyList()
    val results = mutableListOf<VimeoDeclaration>()
    for (script in doc.select("script:not([src])")) {
        val type = script.attr("type").substringBefore(';').trim().lowercase()
        if (type !in scriptTypes || script.unrelatedVideo()) continue
        val literal = script.data().trim()
        if (literal.length !in 2..512_000) continue
        val body = if (type == "application/json") literal else {
            val match = playerAssignment.find(literal) ?: continue
            literal.substring(match.range.last + 1).trim().removeSuffix(";").trimEnd()
        }
        if (body.firstOrNull() != '{' || musicStructureEnd(body, 0) != body.length) continue
        val root = socialJson(body) as? JSONObject ?: continue
        val video = root.optJSONObject("video") ?: continue
        val request = root.optJSONObject("request") ?: continue
        if (video.socialValue("id") != id || DeclaredVideo(video).identity(id, ::references) == false) continue
        for (record in listOf(root, video, request)) record.requireBroadcastAccess()
        val files = request.optJSONObject("files")
        files?.requireBroadcastAccess()
        val rows = files?.optJSONArray("progressive")
        if ((rows?.length() ?: 0) > 32) throw NativeLimit()
        val variants = rows.items().mapNotNull { row ->
            row.requireBroadcastAccess()
            if (row.optBoolean("is_source") || row.optBoolean("isSource")) return@mapNotNull null
            val link = asset(row.text("url")) ?: return@mapNotNull null
            DeclaredFile(link, row.socialValue("mime", "type"), row.socialValue("quality"),
                row.socialInt("height"), row.socialInt("width"), row.optLong("filesize"))
        }
        results.add(VimeoDeclaration(video, variants))
        if (results.size > 8) throw NativeLimit()
    }
    return results
}
