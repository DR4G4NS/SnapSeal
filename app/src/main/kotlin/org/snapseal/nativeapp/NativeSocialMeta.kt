package org.snapseal.nativeapp

import org.json.JSONObject

private fun JSONObject.instagramTitle() = optJSONObject("caption").socialValue("text")
    .ifBlank { socialValue("caption", "title") }
    .ifBlank { optJSONObject("edge_media_to_caption")?.optJSONArray("edges")?.optJSONObject(0)
        ?.optJSONObject("node").socialValue("text") }

private fun JSONObject.instagramManifest() = socialValue("video_dash_manifest")
    .ifBlank { optJSONObject("dash_info").socialValue("video_dash_manifest") }

private fun JSONObject.instagramEdges() = optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")

internal fun SocialPage.instagram(): JSONObject? {
    // Initial records can carry only an empty list or a poster. Keep carousel
    // positions when the same post also has a separate first-frame preview.
    val collection = selected.firstOrNull {
        (it.optJSONArray("carousel_media")?.length() ?: 0) > 0 || (it.instagramEdges()?.length() ?: 0) > 0
    }
    val record = collection ?: selected.firstOrNull {
        (it.optJSONArray("video_versions")?.length() ?: 0) > 0 || it.socialValue("video_url").isNotEmpty() ||
            it.instagramManifest().isNotEmpty()
    } ?: if (pictures == null) null else selected.firstOrNull {
        (it.optJSONObject("image_versions2")?.optJSONArray("candidates")?.length() ?: 0) > 0 ||
            it.socialValue("display_url").isNotEmpty() || (it.optJSONArray("display_resources")?.length() ?: 0) > 0
    }
    if (collection != null || selected.any { it.socialInt("media_type") == 1 || !it.optBoolean("is_video", true) })
        allowStandaloneVideo = false
    if (record == null) return null
    socialGuard(record)
    val owner = record.optJSONObject("user") ?: record.optJSONObject("owner")
    socialGuard(owner)
    val caption = record.instagramTitle()
    fun video(row: JSONObject, position: Int): SocialVideo? {
        socialGuard(row)
        socialGuard(row.optJSONObject("dash_info"))
        if (pictures != null) row.postImage(post::asset)?.let { url ->
            picture(position, url, row.instagramTitle().ifBlank { caption }, owner.socialValue("username", "full_name"))
            return null
        }
        if (row.socialInt("media_type") == 1 || !row.optBoolean("is_video", true)) return null
        val result = SocialVideo(this)
        // has_audio describes this clip. A carousel can mix silent and
        // audible children. Playback mute preferences do not change the file.
        result.silent = row.opt("has_audio") == false
        result.title = row.instagramTitle().ifBlank { caption }
        result.author = owner.socialValue("username", "full_name")
        result.seconds = row.socialSeconds("video_duration")
        result.image = row.optJSONObject("image_versions2")?.optJSONArray("candidates")?.optJSONObject(0)
            .socialValue("url").ifEmpty { row.socialValue("display_url", "thumbnail_src") }
        val width = row.socialInt("original_width", "width").takeIf { it > 0 }
            ?: row.optJSONObject("dimensions").socialInt("width")
        val height = row.socialInt("original_height", "height").takeIf { it > 0 }
            ?: row.optJSONObject("dimensions").socialInt("height")
        for (variant in row.optJSONArray("video_versions").items().take(20)) {
            socialGuard(variant)
            val label = variant.socialInt("type")
            result.add("version-$label", variant.socialValue("url"),
                variant.socialInt("width").takeIf { it > 0 } ?: width,
                variant.socialInt("height").takeIf { it > 0 } ?: height)
        }
        result.add("source", row.socialValue("video_url"), width, height)
        result.dash(row.instagramManifest(), position)
        return result
    }
    val carousel = record.optJSONArray("carousel_media")
    if (carousel != null && carousel.length() > 0)
        return album(carousel.length()) { carousel.optJSONObject(it)?.let { row -> video(row, it + 1) } }
    val edges = record.instagramEdges()
    if (edges != null && edges.length() > 0)
        return album(edges.length()) { edges.optJSONObject(it)?.optJSONObject("node")?.let { row -> video(row, it + 1) } }
    return video(record, 1)?.json()
}

internal fun SocialPage.facebook(): JSONObject? {
    if (selected.any { it.optBoolean("is_live_streaming") }) {
        allowStandaloneVideo = false
        return null
    }
    val fields = listOf("videoDeliveryLegacyFields", "browser_native_hd_url", "browser_native_sd_url",
        "playable_url_quality_hd", "playable_url", "hd_src", "sd_src", "progressive_urls",
        "dash_manifest", "dashManifest", "dash_manifest_xml_string")
    for (media in selected) {
        if (fields.none { media.has(it) && !media.isNull(it) }) continue
        facebookVideo(media)?.let { return it }
    }
    return null
}

private fun SocialPage.facebookVideo(media: JSONObject): JSONObject? {
    socialGuard(media)
    socialGuard(media.optJSONObject("owner"))
    val legacy = media.optJSONObject("videoDeliveryLegacyFields")
    socialGuard(legacy)
    val result = SocialVideo(this)
    result.title = media.optJSONObject("title").socialValue("text").ifBlank { media.socialValue("title") }
    result.author = media.optJSONObject("owner").socialValue("name")
    result.image = media.optJSONObject("preferred_thumbnail")?.optJSONObject("image").socialValue("uri")
    result.seconds = media.socialSeconds("playable_duration", "playable_duration_in_ms")
    result.dash(media.socialValue("dash_manifest", "dashManifest", "dash_manifest_xml_string").ifBlank {
        legacy.socialValue("dash_manifest", "dashManifest", "dash_manifest_xml_string")
    })
    for (source in listOfNotNull(media, legacy)) {
        for (variant in source.optJSONArray("progressive_urls").items().take(20)) {
            socialGuard(variant)
            result.add("progressive", variant.socialValue("progressive_url", "url"), variant.socialInt("width"),
                variant.socialInt("height"), variant.socialInt("bitrate") / 1000)
        }
    }
    // HD and SD are delivery labels. Original upload dimensions do not prove a delivered resolution.
    for (source in listOfNotNull(legacy, media)) {
        result.add("hd", source.socialValue("browser_native_hd_url", "playable_url_quality_hd", "hd_src"),
            source.socialInt("hd_width"), source.socialInt("hd_height"))
        result.add("sd", source.socialValue("browser_native_sd_url", "playable_url", "sd_src"),
            source.socialInt("sd_width"), source.socialInt("sd_height"))
    }
    return result.json()
}
