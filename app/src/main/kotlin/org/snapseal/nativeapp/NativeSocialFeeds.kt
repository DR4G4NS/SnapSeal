package org.snapseal.nativeapp

import org.json.JSONObject

private fun SocialPage.tiktokAddress(info: JSONObject): String? {
    socialGuard(info)
    val urls = info.optJSONArray("UrlList") ?: info.optJSONArray("urlList") ?: return null
    // Mirrors describe one representation. Select one explicitly declared public address.
    return (0 until minOf(8, urls.length())).firstNotNullOfOrNull { post.asset(urls.optString(it)) }
}

private fun JSONObject.tiktokDetail() = optJSONObject("__DEFAULT_SCOPE__")?.optJSONObject("webapp.video-detail")

internal fun SocialPage.tiktok(): JSONObject? {
    val roots = records("webapp.video-detail", "ItemModule", "itemStruct").filterIsInstance<JSONObject>().toList()
    // Check the publication status even when the page put a playable preview before the notice.
    for (root in roots) {
        val detail = root.tiktokDetail() ?: continue
        socialGuard(detail)
        if (detail.optInt("statusCode") != 0) {
            val reason = detail.socialValue("statusMsg", "statusMessage")
            if (Regex("""(?i)login|sign.?in|private|restricted|unavailable in your""").containsMatchIn(reason))
                throw ProtectedMedia()
            allowStandaloneVideo = false
        }
    }
    if (!allowStandaloneVideo) return null
    for (root in roots) {
        val row = root.tiktokDetail()?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
            ?: root.optJSONObject("ItemModule")?.optJSONObject(post.id)
            ?: root.optJSONObject("itemStruct") ?: continue
        if (row.socialValue("id", "aweme_id") != post.id) continue
        socialGuard(row)
        socialGuard(row.optJSONObject("item_control"))
        val images = row.optJSONObject("imagePost")
        if (images != null) {
            allowStandaloneVideo = false
            socialGuard(images)
            imageSet(images.optJSONArray("images"), row.socialValue("desc", "title"),
                row.optJSONObject("author").socialValue("uniqueId", "nickname")) { item ->
                val image = item.optJSONObject("imageURL") ?: item.optJSONObject("imageUrl")
                socialGuard(image)
                image?.optJSONArray("urlList") ?: image?.optJSONArray("UrlList")
            }
            return null
        }
        if (post.photo) return null
        val video = row.optJSONObject("video") ?: continue
        socialGuard(video)
        val result = SocialVideo(this)
        result.title = row.socialValue("desc", "title")
        result.author = row.optJSONObject("author").socialValue("uniqueId", "nickname")
        result.image = video.socialValue("cover", "originCover")
        result.seconds = video.socialSeconds("duration")
        for (variant in video.optJSONArray("bitrateInfo").items().take(24)) {
            socialGuard(variant)
            val info = variant.optJSONObject("PlayAddr") ?: variant.optJSONObject("playAddr") ?: continue
            val url = tiktokAddress(info) ?: continue
            val quality = variant.socialInt("QualityType", "qualityType")
            val kbps = variant.socialInt("Bitrate", "bitrate") / 1000
            result.add("q$quality-$kbps", url, info.socialInt("Width", "width"), info.socialInt("Height", "height"),
                kbps, info.optLong("DataSize", info.optLong("dataSize")), variant.socialValue("CodecType", "codecType"))
        }
        fun source(key: String) = video.optJSONObject(key)?.let { tiktokAddress(it) } ?: video.socialValue(key)
        result.add("play", source("playAddr"), video.socialInt("width"), video.socialInt("height"),
            video.socialInt("bitrate") / 1000, video.optLong("size"), video.socialValue("codecType"))
        result.add("download", source("downloadAddr"))
        result.json()?.let { return it }
    }
    return null
}

internal fun guardTweet(tweet: JSONObject) {
    val row = tweet.optJSONObject("legacy") ?: tweet
    val account = tweet.optJSONObject("core")?.optJSONObject("user_results")?.optJSONObject("result")
    socialGuard(row)
    socialGuard(account)
    socialGuard(account?.optJSONObject("legacy"))
    socialGuard(tweet.optJSONObject("card"))
    socialGuard(tweet.optJSONObject("card")?.optJSONObject("legacy"))
    socialGuard(row.optJSONObject("card"))
    if (tweet.socialValue("__typename") in setOf("TweetTombstone", "TweetUnavailable") ||
        tweet.optJSONObject("limitedActionResults")?.optBoolean("downloadRestricted") == true ||
        tweet.optJSONObject("interstitial") != null || row.optBoolean("withheld") ||
        row.optBoolean("possibly_sensitive") || row.optBoolean("protected")) throw ProtectedMedia()
}

private fun SocialPage.twitterCard(tweet: JSONObject, row: JSONObject, author: JSONObject?): JSONObject? {
    val card = tweet.optJSONObject("card") ?: row.optJSONObject("card") ?: return null
    val holder = card.optJSONObject("legacy") ?: card
    socialGuard(holder)
    val pairs = holder.optJSONArray("binding_values").items().take(80)
    val fields = holder.optJSONObject("binding_values")
    fun binding(key: String): String {
        val record = fields?.optJSONObject(key)
            ?: pairs.firstOrNull { it.socialValue("key") == key }?.optJSONObject("value")
        socialGuard(record)
        return record.socialValue("string_value").ifEmpty { fields.socialValue(key) }
    }
    val result = SocialVideo(this)
    result.title = binding("title").ifBlank { row.socialValue("full_text", "text") }
    result.author = author.socialValue("screen_name", "name")
    result.seconds = binding("content_duration_seconds").toDoubleOrNull()?.toInt() ?: 0
    val player = binding("player_stream_url")
    val hls = binding("player_hls_url")
    if (player.substringBefore('?').endsWith(".mp4", true))
        result.add("card", player, type = "video/mp4")
    if (hls.substringBefore('?').endsWith(".m3u8", true))
        result.add("card", hls, type = "hls")
    return result.json()
}

internal fun SocialPage.twitter(): JSONObject? {
    val tweet = selected.firstOrNull { value ->
        val row = value.optJSONObject("legacy") ?: value
        row.optJSONObject("extended_entities")?.has("media") == true ||
            row.optJSONObject("entities")?.has("media") == true || row.has("mediaDetails") || value.has("mediaDetails")
    } ?: selected.firstOrNull { it.has("card") || it.optJSONObject("legacy")?.has("card") == true } ?: return null
    val row = tweet.optJSONObject("legacy") ?: tweet
    val account = tweet.optJSONObject("core")?.optJSONObject("user_results")?.optJSONObject("result")
    val user = account?.optJSONObject("legacy") ?: tweet.optJSONObject("user")
    socialGuard(tweet)
    socialGuard(row)
    socialGuard(user)
    val attachments = row.optJSONObject("extended_entities")?.optJSONArray("media")
        ?: row.optJSONArray("mediaDetails") ?: tweet.optJSONArray("mediaDetails")
        ?: row.optJSONObject("entities")?.optJSONArray("media")
    if (attachments == null || attachments.length() == 0) {
        return if (post.slot == 0) twitterCard(tweet, row, user) else null
    }
    fun entry(index: Int): SocialVideo? {
        val media = attachments.optJSONObject(index) ?: return null
        if (post.slot > 0 && post.slot != index + 1) return null
        if (media.socialValue("type") == "photo" && (post.slot == 0 || post.photo)) {
            socialGuard(media)
            picture(index + 1, media.socialValue("media_url_https", "mediaUrlHttps"),
                row.socialValue("full_text", "text"), user.socialValue("screen_name", "name"))
            return null
        }
        if (post.photo || media.socialValue("type") !in setOf("video", "animated_gif")) return null
        socialGuard(media)
        val info = media.optJSONObject("video_info") ?: media.optJSONObject("videoInfo") ?: return null
        socialGuard(info)
        val result = SocialVideo(this)
        result.title = row.socialValue("full_text", "text")
        result.author = user.socialValue("screen_name", "name")
        result.image = media.socialValue("media_url_https", "mediaUrlHttps")
        result.seconds = info.socialSeconds("duration", "duration_millis")
        for (variant in info.optJSONArray("variants").items().take(24)) {
            socialGuard(variant)
            val type = variant.socialValue("content_type", "contentType").substringBefore(';').trim()
            if (type != "video/mp4" && !type.contains("mpegurl", true)) continue
            val url = variant.socialValue("url")
            val dimensions = Regex("""/(\d{2,5})x(\d{2,5})/""").find(url)?.groupValues
            val kbps = variant.socialInt("bitrate") / 1000
            result.add("variant-$kbps", url, dimensions?.get(1)?.toIntOrNull() ?: 0,
                dimensions?.get(2)?.toIntOrNull() ?: 0, kbps, type = type)
        }
        return result
    }
    return if (attachments.length() > 1 || post.slot > 0) album(attachments.length(), ::entry) else entry(0)?.json()
}

internal fun SocialPage.pinterest(): JSONObject? {
    val published = publishedPin()
    if (!allowStandaloneVideo) return null
    val initial = records("video_list", "story_pin_data", "carousel_data", "images").firstNotNullOfOrNull { raw ->
        if (raw !is JSONObject) return@firstNotNullOfOrNull null
        val state = raw.optJSONObject("initialReduxState") ?: raw
        state.optJSONObject("pins")?.optJSONObject(post.id)?.takeIf { it.socialValue("id") == post.id }
            ?: socialFind(state.optJSONObject("resources")?.optJSONObject("PinResource")) {
                it.socialValue("id") == post.id && (it.has("videos") || it.has("story_pin_data") ||
                    it.has("images") || it.has("carousel_data"))
            }
    }
    checkPinAccess(initial)
    checkPinAccess(initial?.optJSONObject("pinner"))
    val initialVideo = initial?.optJSONObject("videos")
    checkPinAccess(initialVideo)
    val pin = initial?.takeIf { published == null || (initialVideo?.optJSONObject("video_list")?.length() ?: 0) > 0 ||
        it.optJSONObject("story_pin_data") != null || it.optJSONObject("carousel_data") != null }
        ?: published ?: return null
    val owner = pin.optJSONObject("pinner")
    fun video(row: JSONObject): SocialVideo? {
        socialGuard(row)
        val details = row.optJSONObject("videos") ?: row.optJSONObject("video") ?: return null
        socialGuard(details)
        val sources = details.optJSONObject(if (row === published) "videoList" else "video_list") ?: return null
        socialGuard(sources)
        val result = SocialVideo(this)
        result.title = row.socialValue("title", "grid_title", "seo_title", "gridTitle", "seoTitle")
            .ifBlank { pin.socialValue("title", "grid_title", "seo_title", "gridTitle", "seoTitle") }
        result.description = pin.socialValue("description")
        result.author = owner.socialValue("full_name", "fullName", "username")
        result.image = row.optJSONObject("images")?.optJSONObject("orig").socialValue("url")
            .ifBlank { row.optJSONObject("images_orig").socialValue("url") }
        for (key in sources.keys().asSequence().take(30).sorted()) {
            val item = sources.optJSONObject(key) ?: continue
            socialGuard(item)
            val quality = pinterestQuality(key, row === published) ?: continue
            if (result.seconds == 0) result.seconds = item.socialSeconds("duration_seconds", "duration")
            if (result.image.isBlank()) result.image = item.socialValue("thumbnail")
            result.add(quality, item.socialValue("url"), item.socialInt("width"), item.socialInt("height"))
        }
        return result
    }
    val pages = pin.optJSONObject("story_pin_data")?.optJSONArray("pages")
    if (pages != null && pages.length() > 0) {
        val story = album(pages.length()) { index ->
            pages.optJSONObject(index)?.optJSONArray("blocks").items().firstNotNullOfOrNull(::video)
        }
        if (story != null) return story
    }
    fun original(row: JSONObject, position: Int) {
        if (pictures == null || row.optJSONObject("videos") != null || row.optJSONObject("video") != null ||
            row.optBoolean("is_video") || row.socialValue("type").contains("video", true)) return
        socialGuard(row)
        val sizes = row.optJSONObject("images") ?: return
        socialGuard(sizes)
        val full = sizes.optJSONObject("orig") ?: return
        socialGuard(full)
        picture(position, full.socialValue("url"),
            row.socialValue("title", "grid_title", "seo_title").ifBlank {
                pin.socialValue("title", "grid_title", "seo_title")
            }, owner.socialValue("full_name", "username"))
    }
    val carousel = pin.optJSONObject("carousel_data")
    socialGuard(carousel)
    val slots = carousel?.optJSONArray("carousel_slots")
    if (slots != null && slots.length() > 0) return album(slots.length()) { i ->
        slots.optJSONObject(i)?.let { row -> original(row, i + 1); video(row) }
    }
    if (pages == null) original(pin, 1)
    return video(pin)?.json()
}
