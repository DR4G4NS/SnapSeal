package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.nodes.Document

internal fun EmbedArticle.regionalIdentity() = "native-manual-" + manifestId(domain, key, "video")

internal fun EmbedArticle.iqWidget() = domain == "iq.com" && URI(url).host.equals("em.iq.com", true)

private val widgetId = Regex("""[1-9][0-9]{1,19}""")
private val widgetLanguage = Regex("""lang=[a-zA-Z]{2}(?:[-_][a-zA-Z]{2})?""")

/** The public widget supplies an independent literal describing one
 * episode. Validate the URL key and both copies of the numeric identity
 * without decoding, reconstructing or requesting any other player. */
internal fun EmbedArticle.iqWidgetState(doc: Document): RegionalState? {
    val container = doc.select("div#root").singleOrNull()?.takeUnless { it.unrelatedVideo() } ?: return null
    container.checkPressControls()
    val payload = doc.publisherData("const spaData")?.singleOrNull() ?: return null
    val item = payload.optJSONObject("resInfo") ?: return null
    val numeric = item.socialValue("qipuId")
    if (item.socialValue("qipuIdStr") != key || !widgetId.matches(numeric) ||
        payload.socialValue("decodeId") != numeric) return null
    payload.checkRegionalAccess()
    item.checkRegionalAccess()
    item.optJSONObject("vipInfo")?.checkRegionalAccess()
    if (item.text("vipType").trim().lowercase() !in setOf("", "0", "false") ||
        item.text("isExclusive").trim().lowercase() !in setOf("", "0", "false") ||
        item.has("shareAllowed") && !item.optBoolean("shareAllowed")) throw ProtectedMedia()
    val suffix = runCatching { URI(item.socialValue("playLocSuffix")) }.getOrNull() ?: return null
    val part = suffix.path?.substringAfterLast('/') ?: return null
    if (suffix.isAbsolute || suffix.rawAuthority != null || suffix.rawFragment != null ||
        suffix.rawQuery != null && !widgetLanguage.matches(suffix.rawQuery) ||
        part != key && !part.endsWith("-$key")) return null
    val title = socialText(item.socialValue("name")).take(200)
    val seconds = item.socialSeconds("len")
    if (title.isEmpty() || seconds <= 0 || item.socialValue("publishTime").isBlank()) return null
    // The observed widget uses HTTP for some artwork. Never fetch or
    // rewrite those URLs. Its independently checked identity is sufficient.
    val poster = listOf("posterWebpPic", "posterPic", "pic").firstNotNullOfOrNull {
        regionPoster(item.socialValue(it))
    }.orEmpty()
    return RegionalState(RegionalCard(title, poster, seconds, item.authorizesDownload()))
}

internal fun EmbeddedPage.confirmedRegionalPlayer() = page.domain in regionalVideoSites &&
    officialPlayer == page.url && players.isEmpty() && title.isNotBlank() && direct == null &&
    embedArticle(page.url) == page && manualId == page.regionalIdentity() &&
    (page.iqWidget() && poster.isEmpty() || page.regionPoster(poster) != null)

internal fun EmbedArticle.checkedRegionalFile(data: JSONObject): JSONObject? {
    if (domain !in regionalVideoSites || embedArticle(url) != this ||
        data.text("webpage_url") != url || data.text("extractor") != "NativeEmbed" ||
        data.manualEmbedId() != regionalIdentity() || data.text("title").isBlank() ||
        data.has("entries") || data.optBoolean("is_live")) return null
    data.checkRegionalAccess()
    val formats = data.optJSONArray("formats") ?: return null
    if (formats.length() !in 1..16) return null
    for (index in 0 until formats.length()) {
        val item = formats.optJSONObject(index) ?: return null
        item.checkRegionalAccess()
        val checked = publisherFormat(DeclaredFile(item.socialValue("url")), ownHost = true) ?: return null
        if (listOf("format_id", "url", "ext", "protocol").any { item.text(it) != checked.text(it) }) return null
    }
    return data
}

internal suspend fun regionalPlayer(
    frame: EmbedTarget, read: suspend (String) -> EmbeddedPage? = { NativeEmbed.article(it) }
): JSONObject? {
    if (frame.service != EmbedService.REGIONAL || frame != embedTarget(frame.url)) return null
    val doc = read(frame.url) ?: return null
    if (doc.page != embedArticle(frame.url) || doc.players.isNotEmpty()) return null
    doc.direct?.let { return doc.page.checkedRegionalFile(it) }
    if (doc.confirmedRegionalPlayer()) throw PublicPlayers(listOf(frame.url))
    return null
}
