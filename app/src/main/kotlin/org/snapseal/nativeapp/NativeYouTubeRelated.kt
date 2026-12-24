package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject

private const val RELATED_LIMIT = 120
private const val ROW_LIMIT = 400
private val relatedTargets = setOf("related-items", "watch-next-feed", "related-videos")

/** Only the watch page already in hand. An opaque cursor is not a link to a
 * public page. Never traverse comments, menu endpoints, chips or playlists. */
private fun relatedCards(contents: JSONObject): Sequence<JSONObject> = sequence {
    val desktop = contents.ytAt("twoColumnWatchNextResults", "secondaryResults", "secondaryResults")
    val mobile = contents.optJSONObject("singleColumnWatchNextResults")
    val rows = if (desktop != null) {
        desktop.optJSONArray("results") ?: JSONArray().put(desktop)
    } else {
        mobile?.ytAt("results", "results")?.optJSONArray("contents")
            ?: mobile?.optJSONObject("results")?.optJSONArray("contents")
            ?: mobile?.optJSONArray("contents")
            ?: return@sequence
    }
    for (row in rows.ytRows(ROW_LIMIT)) {
        val section = row.optJSONObject("itemSectionRenderer")
        if (section != null) {
            val id = section.text("sectionIdentifier")
            val target = section.text("targetId")
            if (desktop == null && id != "related-items") continue
            if (id.isNotBlank() && id !in relatedTargets || target.isNotBlank() && target !in relatedTargets) continue
            yieldAll(section.optJSONArray("contents").ytRows(ROW_LIMIT))
        } else if (desktop != null) {
            val autoplay = row.optJSONObject("compactAutoplayRenderer")?.optJSONArray("contents")
            if (autoplay != null) yieldAll(autoplay.ytRows(12)) else yield(row)
        }
    }
}

private fun NativeChannelCards.relatedCard(raw: JSONObject): Clip? {
    val row = raw.ytAt("richItemRenderer", "content") ?: raw
    val item = row.optJSONObject("compactVideoRenderer") ?: row.optJSONObject("videoWithContextRenderer")
        ?: row.optJSONObject("videoRenderer") ?: row.optJSONObject("gridVideoRenderer")
    if (item == null) {
        val lockup = row.optJSONObject("lockupViewModel") ?: return null
        val parsed = parse(row) ?: return null
        if (parsed.author.isNotBlank()) return parsed
        // Some watch cards have no author link, only a text byline before the stats.
        val metadata = lockup.ytAt("metadata", "lockupMetadataViewModel", "metadata", "contentMetadataViewModel")
            ?.optJSONArray("metadataRows") ?: return parsed
        if (metadata.length() < 2) return parsed
        val byline = metadata.optJSONObject(0)?.optJSONArray("metadataParts")?.optJSONObject(0)
        return parsed.copy(author = byline.feedText("text").trim().take(256))
    }
    val target = item.ytAt("navigationEndpoint", "watchEndpoint")?.text("videoId")
    if (target != null && target != item.text("videoId")) return null
    val parsed = parse(JSONObject().put("videoRenderer", item)) ?: return null
    val avatar = item.ytAt("channelThumbnailSupportedRenderers", "channelThumbnailWithLinkRenderer", "thumbnail")
        ?: item.optJSONObject("channelThumbnail")
    return if (avatar != null) parsed.copy(avatar = avatar.feedPhoto()) else parsed
}

internal fun youtubeRelated(data: JSONObject?, currentId: String, restricted: Boolean): JSONArray {
    val output = JSONArray()
    val contents = data?.optJSONObject("contents") ?: return output
    val reader = NativeChannelCards(NativeChannelRoute("", "videos"), CollectionPage("", "", "", "", emptyList()),
        restricted)
    val seen = hashSetOf(currentId)
    for (card in relatedCards(contents).take(ROW_LIMIT)) {
        val clip = reader.relatedCard(card) ?: continue
        val id = clip.url.substringAfter("?v=", "")
        if (id.isBlank() || !seen.add(id)) continue
        val result = JSONObject().put("id", id).put("url", clip.url)
            .put("title", clip.title).put("channel", clip.author)
        if (clip.cover.isNotBlank()) result.put("thumbnail", clip.cover)
        if (clip.channelUrl.isNotBlank()) result.put("channel_url", clip.channelUrl)
        if (clip.avatar.isNotBlank()) result.put("channel_thumbnail", clip.avatar)
        if (clip.views > 0L) result.put("view_count", clip.views)
        if (clip.published.isNotBlank()) result.put("upload_date", clip.published)
        if (clip.live) result.put("is_live", true)
        else if (clip.seconds > 0) result.put("duration", clip.seconds)
        output.put(result)
        if (output.length() >= RELATED_LIMIT) break
    }
    return output
}
