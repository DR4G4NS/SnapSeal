package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private fun EmbedArticle.officialCard(video: JSONObject?): RegionalCard? {
    if (video == null || video.socialValue("uploadDate").isBlank()) return null
    val name = socialText(video.socialValue("name")).take(200).ifBlank { return null }
    val raw = video.optJSONArray("thumbnailUrl")?.optString(0) ?: video.socialValue("thumbnailUrl")
    val poster = regionPoster(raw) ?: return null
    return RegionalCard(name, poster, video.socialSeconds("duration"), video.authorizesDownload())
}

private fun Element.regionalFile(): DeclaredFile? {
    val source = listOf("src", "data-src", "data-source", "data-video-src")
        .map { attr(it).trim() }.filter { it.isNotEmpty() && it != "about:blank" }.distinct()
        .singleOrNull() ?: return null
    return DeclaredFile(source, attr("type"), height = sourceHeight(), width = attr("width").toIntOrNull() ?: 0)
}

/** Inspect the exact selected edition, never substitute another region.
 * A card may authorize opening the original page without exposing a file. */
internal fun EmbedArticle.internationalPlayer(doc: Document, identified: Boolean): EmbeddedPage? {
    if (domain !in regionalVideoSites || !identified && !iqWidget()) return null
    val base = URI(url)
    fun matches(raw: String): Boolean {
        val address = runCatching { base.resolve(raw.trim()).toString() }.getOrNull() ?: return false
        return accepts(address)
    }
    val access = PageAccess(base)
    access.check(doc)
    val state = regionalState(doc) ?: return null
    if (iqWidget() && state.card == null) return null
    val declarations = doc.declaredVideos()
    var chosen: DeclaredVideo? = null
    for (entry in declarations) {
        if (entry.identity(key, ::matches, pageOnly = true) == false) return null
        val embed = entry.video.socialValue("embedUrl")
        // Some metadata names a separate widget. It is never followed.
        // A different public watch page is a conflict, even on another edition.
        if (embed.isNotBlank() && (embedArticle(embed)?.domain in regionalVideoSites ||
                browserHost(embed).equals("em.iq.com", true)) && !matches(embed))
            return null
        entry.check()
        entry.video.checkRegionalAccess()
        if (chosen != null && !sameMusicDeclaration(chosen.video, entry.video)) return null
        chosen = entry
    }
    val video = chosen?.video
    val card = officialCard(video) ?: state.card
    val title = socialText(video.socialValue("name").ifBlank { state.card?.title.orEmpty() }
        .ifBlank { doc.title() }).take(200).ifBlank { return null }
    val photos = card?.poster.orEmpty()
    val files = linkedMapOf<String, JSONObject>()
    fun add(source: DeclaredFile) {
        val format = publisherFormat(source, ownHost = true) ?: return
        files.putIfAbsent(format.text("url"), format)
        if (files.size > 16) throw NativeLimit()
    }

    val players = doc.select("video").filter { publisherOwns(it) && access.belongs(it) }
    if (players.size > 1) return null
    val element = players.singleOrNull()
    val live = video?.currentBroadcast() == true || element?.closest("[data-live=true],[data-live=1]") != null
    if (element != null && !live) {
        element.checkPressControls()
        val sources = element.select("video,source").filter { publisherOwns(it) && access.belongs(it) }
        if (sources.size > 32) throw NativeLimit()
        for (source in sources) {
            source.checkPressControls()
            source.regionalFile()?.let(::add)
        }
    }
    if (!live) publisherDownloads(doc).forEach(::add)
    if (video != null && !live) {
        for (item in video.downloadActions(key, ::matches)) add(item)
        if (video.authorizesDownload() || state.card?.download == true)
            for (item in video.declaredEncodings(key, ::matches)) add(item)
    }
    if (files.isEmpty()) {
        if (card == null) return null
        return EmbeddedPage(this, title, emptyList(), null, poster = photos, officialPlayer = url,
            manualId = regionalIdentity())
    }
    val duration = video.socialSeconds("duration").takeIf { it > 0 } ?: state.card?.seconds ?: 0
    val data = JSONObject().put("extractor", "NativeEmbed").put("webpage_url", url)
        .put("title", title).put("thumbnail", photos).put("duration", duration)
        .put("formats", JSONArray(files.values))
        .apply { identifyManualPlayer(regionalIdentity()) }
    return EmbeddedPage(this, title, emptyList(), data, poster = photos)
}
